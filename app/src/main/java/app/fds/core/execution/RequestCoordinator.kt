package app.fds.core.execution

import app.fds.core.policy.PolicyDecision
import app.fds.core.policy.PolicyEngine
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.Capability
import app.fds.update.confirmationGate
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolException
import app.fds.core.tool.ToolRegistry
import app.fds.core.tool.ToolResult
import app.fds.core.tool.SchemaValidator

/** Minimal audit record. By design it has no field for arguments or results. */
data class AuditEvent(
    val timestampMs: Long,
    val requestId: String,
    val toolId: String,
    val outcome: String
)

interface AuditSink {
    fun record(event: AuditEvent)
}

class InMemoryAuditSink : AuditSink {
    private val items = ArrayDeque<AuditEvent>()

    @Synchronized
    override fun record(event: AuditEvent) {
        items.addLast(event)
        while (items.size > 1000) items.removeFirst()
    }

    @Synchronized
    fun events(): List<AuditEvent> = items.toList()
}

/**
 * Request lifecycle: validate -> policy -> (approval) -> execute -> result + audit.
 * Every call passes through here; tools are never invoked any other way.
 *
 * Notes:
 * - A requestId is idempotent: resubmitting it returns the first outcome and never runs
 *   the tool again, and cannot change the arguments of a call that is waiting for approval.
 * - Approval is bound to the stored call. approve() takes only a requestId, so a request
 *   cannot carry its own "approved" flag.
 * - Each tool runs on a worker thread with a timeout (twice its declared time, at least 30 s), so a stuck tool cannot hang the task.
 * - Results are kept in memory without a size limit (to be bounded later).
 */
class RequestCoordinator(
    private val registry: ToolRegistry,
    private val policy: PolicyEngine,
    private val audit: AuditSink,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxArgumentChars: Int = 65536,
    /** 1.9.125：硬禁令（工具 id、参数、工具）→ 拒绝理由。提交时、批准后、执行前一刻各查一次，批准不能放宽。 */
    private val hard: ((String, kotlinx.serialization.json.JsonObject, Tool) -> String?)? = null,
    /** 1.9.125：执行前的强制条件（备份等）→ 拒绝理由。以前是 beforeRun，出错被吞掉、工具照样执行。 */
    private val guard: ((String, kotlinx.serialization.json.JsonObject) -> String?)? = null
) {
    // 1.9.26：锁只保护这几个表的读写，工具真正执行在锁外（以前一个工具慢，审批/拒绝/别的调用都被挡住）。
    private val lock = Any()
    private val results = object : LinkedHashMap<String, ToolResult>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ToolResult>?) = size > 500
    }
    // Capture once, before policy checks. A reviewer's thread is not the submitting agent.
    // Origin records provenance only. Authorization still has to be live on every resume.
    /** Phone-minted, immutable provenance for a single verified external request.
     * No bearer, no reference to a local agent's task, no authorization by metadata alone. */
    internal class RequestContext(
        val connectionId: String, val clientId: String, val resource: String,
        val generation: Long, val requestId: String, val toolId: String, val argumentHash: String
    ) {
        val taskId = java.util.UUID.randomUUID().toString()
        val scope = "fds:invoke"
    }

    private class Origin(private val context: RequestContext? = external.get()) {
        val remote = app.fds.RemoteCaller.active
        private val agent = if (remote) app.fds.Workspaces.REMOTE else app.fds.Workspaces.currentId()

        fun <T> bind(block: () -> T): T = app.fds.RemoteCaller.carry(remote) {
            val previous = external.get()
            if (context == null) external.remove() else external.set(context)
            try { app.fds.Workspaces.withAgent(agent, block) }
            finally { if (previous == null) external.remove() else external.set(previous) }
        }
    }

    private data class PendingCall(
        val origin: Origin,
        val call: ToolCall,
        val epoch: Long,
        val inputGeneration: Any?,
        val authorization: (() -> Boolean)?,
        val screenAllowed: ((String) -> Boolean)?
    )
    private val pendingCalls = LinkedHashMap<String, PendingCall>()
    private val scopedRandom = java.security.SecureRandom()
    private fun scopedId(id: String) = id.startsWith("local-proof:")
    private fun authorized(check: (() -> Boolean)?): Boolean =
        try { check?.invoke() ?: true } catch (_: Exception) { false }
    private fun authorizationDenied(id: String) =
        ToolResult.Failure(id, ErrorCodes.TARGET_NOT_ALLOWED, "local authorization unavailable or revoked")
    private val inFlight = HashSet<String>()
    private val running = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<*>>()
    // 1.9.32：结果缓存淘汰后，还记得哪些 id 做过（只存 id，很小），旧 id 再交上来不会重跑
    private val seen = HashSet<String>()
    private val seenOrder = ArrayDeque<String>()
    // 1.9.32：每按一次停止就加一；任务登记时记下当时的值，放进 running 后再对一次，对不上就立刻取消（堵住“提交了还没登记”的空档）
    @Volatile private var cancelEpoch = 0L

    /** 用户按停止：正在跑的工具全部中断，等待中的审批全部作废。 */
    fun cancelAll() {
        synchronized(lock) {
            cancelEpoch++
            for (id in pendingCalls.keys) results[id] = expired(id, "用户按了停止，这个审批已作废")
            pendingCalls.clear()
        }
        for ((_, f) in running) try { f.cancel(true) } catch (e: Throwable) { }
    }

    private fun expired(id: String, why: String): ToolResult =
        ToolResult.Failure(id, ErrorCodes.INVALID_REQUEST, why)

    fun submit(call: ToolCall): ToolResult {
        if (external.get() != null || call.requestId.startsWith("relay-v3:") || scopedId(call.requestId)) return authorizationDenied(call.requestId)
        return submitInternal(call, null, null)
    }

    // A lifetime check only. Legacy Relay is neither a local proof nor a v3 identity.
    private class RelayAdmission(val live: () -> Boolean) : () -> Boolean {
        override fun invoke() = live()
    }

    internal fun submitLegacyRelay(call: ToolCall, live: () -> Boolean): ToolResult {
        if (!app.fds.RemoteCaller.active || external.get() != null ||
            call.requestId.startsWith("relay-v3:") || scopedId(call.requestId))
            return authorizationDenied(call.requestId)
        return submitInternal(call, RelayAdmission(live), null)
    }

    /** Local proof adapter only; never expose this ID or callback to an Agent or Relay. */
    internal fun submitScoped(toolId: String, arguments: kotlinx.serialization.json.JsonObject,
                              screenAllowed: ((String) -> Boolean)? = null,
                              authorization: () -> Boolean): ToolResult {
        if (external.get() != null) return authorizationDenied("nested")
        val id = "local-proof:" + ByteArray(32).also { scopedRandom.nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return submitInternal(ToolCall(id, toolId, arguments), authorization, screenAllowed)
    }

    internal fun cancellationCheck(): () -> Boolean {
        val stop = stopEpoch
        val local = cancelEpoch
        return { stopEpoch == stop && cancelEpoch == local }
    }

    // Separate from the local proof route. Never accept a peer-supplied coordinator id.
    internal fun submitExternal(context: RequestContext, arguments: kotlinx.serialization.json.JsonObject,
                                live: () -> Boolean): ToolResult {
        val id = "relay-v3:" + context.taskId
        if (external.get() != null || context.toolId != "calc.eval" ||
            context.connectionId.isBlank() || context.clientId.isBlank() || context.generation <= 0 ||
            context.requestId.isBlank() || context.resource.isBlank() || !authorized(live))
            return authorizationDenied(id)
        val expr = arguments["expr"] as? kotlinx.serialization.json.JsonPrimitive
        if (arguments.size != 1 || expr == null || !expr.isString || expr.content.length !in 1..200)
            return authorizationDenied(id)
        val snapshot = kotlinx.serialization.json.JsonObject(mapOf("expr" to expr))
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(snapshot.toString().toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (hash != context.argumentHash) return authorizationDenied(id)
        val descriptor = registry.get(context.toolId)?.descriptor ?: return authorizationDenied(id)
        if (!descriptor.readOnly || descriptor.risk != app.fds.core.tool.RiskLevel.LOW ||
            descriptor.requiredCapabilities != setOf(Capability.LAUNCH_APPS)) return authorizationDenied(id)
        return app.fds.RemoteCaller.run {
            val origin = Origin(context)
            origin.bind {
                submitBound(origin, ToolCall(id, context.toolId, snapshot), live, null)
            }
        }
    }

    private fun controlsScreen(tool: Tool): Boolean {
        val d = tool.descriptor
        return d.id.startsWith("screen.") || d.id.startsWith("shizuku.") ||
            d.requiredCapabilities.any { it == Capability.ACCESSIBILITY_INPUT ||
                it == Capability.ACCESSIBILITY_TOUCH || it == Capability.ACCESSIBILITY_SERVICE ||
                it == Capability.SCREEN_IMAGE || it == Capability.SHIZUKU }
    }

    private fun inputDenied(call: ToolCall): ToolResult =
        finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED,
            "本人确认期间已暂停自动操作，之前的屏幕请求已失效"))

    private fun submitInternal(call: ToolCall, authorization: (() -> Boolean)?, screenAllowed: ((String) -> Boolean)?): ToolResult {
        val origin = Origin()
        return origin.bind { submitBound(origin, call, authorization, screenAllowed) }
    }

    private fun submitBound(origin: Origin, call: ToolCall, authorization: (() -> Boolean)?,
                            screenAllowed: ((String) -> Boolean)?): ToolResult {
        if (!authorized(authorization)) return authorizationDenied(call.requestId)
        val generation = confirmationGate.snapshot()
        // 1.9.125：进门就记下停止代数；之后任何时候用户按了停止，这个请求都不会再开始执行
        val epoch = cancelEpoch
        if (!isValidId(call.requestId) || !isValidId(call.toolId)) {
            return ToolResult.Failure(call.requestId, ErrorCodes.INVALID_REQUEST, "invalid request or tool id")
        }
        // 1.9.28：入口就把 requestId 原子地「占住」，两个线程同时交同一个 id（参数不同）时，只有一个能往下走；
        // 之后每条出口都经过 finish() 释放。
        synchronized(lock) {
            results[call.requestId]?.let {
                if (external.get() != null) return authorizationDenied(call.requestId)
                return it
            }
            if (call.requestId in seen) return ToolResult.Failure(call.requestId, ErrorCodes.INVALID_REQUEST, "request already handled")
            if (!inFlight.add(call.requestId)) return ToolResult.Failure(call.requestId, ErrorCodes.INVALID_REQUEST, "request already in progress")
        }

        val tool = registry.get(call.toolId)
            ?: return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.UNKNOWN_TOOL, "unknown tool"))

        val inputGeneration = if (controlsScreen(tool)) {
            if (generation == null || !confirmationGate.current(generation)) return inputDenied(call)
            generation
        } else null

        if (call.arguments.toString().length > maxArgumentChars) {
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.INVALID_ARGUMENTS, "arguments too large"))
        }
        val errors = SchemaValidator.validate(tool.descriptor.inputSchema, call.arguments)
        if (errors.isNotEmpty()) {
            return finish(
                call,
                ToolResult.Failure(call.requestId, ErrorCodes.INVALID_ARGUMENTS, errors.joinToString("; "))
            )
        }

        hardDeny(call, tool)?.let { return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, it)) }
        return when (val decision = policy.evaluate(tool.descriptor)) {
            is PolicyDecision.Deny ->
                finish(call, ToolResult.Failure(call.requestId, decision.code, decision.message))
            is PolicyDecision.RequireApproval -> {
                if (external.get() != null) return finish(call, authorizationDenied(call.requestId))
                synchronized(lock) { pendingCalls[call.requestId] = PendingCall(origin, call, epoch, inputGeneration, authorization, screenAllowed) }
                finish(call, ToolResult.PendingApproval(call.requestId, tool.describeAction(call.arguments)))
            }
            PolicyDecision.Allow -> run(origin, call, tool, epoch, inputGeneration, authorization, screenAllowed)
        }
    }

    private fun hardDeny(call: ToolCall, tool: Tool): String? =
        try { hard?.invoke(call.toolId, call.arguments, tool) } catch (e: Throwable) { "硬禁令检查出错，为了安全先不执行" }

    /** Called by the approval UI after the user taps Allow. */
    fun approve(requestId: String): ToolResult {
        if (external.get() != null || requestId.startsWith("relay-v3:") || scopedId(requestId)) return authorizationDenied(requestId)
        return approveInternal(requestId)
    }

    /** Called only by trusted local approval UI, not a remote request. */
    internal fun approveScoped(requestId: String): ToolResult {
        if (external.get() != null || !scopedId(requestId)) return authorizationDenied(requestId)
        return approveInternal(requestId)
    }

    private fun approveInternal(requestId: String): ToolResult {
        val pending = synchronized(lock) { pendingCalls.remove(requestId)?.also { inFlight.add(requestId) } }
            ?: return if (scopedId(requestId)) authorizationDenied(requestId) else existingOrUnknown(requestId)
        if (app.fds.RemoteCaller.active && !pending.origin.remote)
            return finish(pending.call, authorizationDenied(requestId))
        return pending.origin.bind { approveBound(pending) }
    }

    private fun approveBound(pending: PendingCall): ToolResult {
        val call = pending.call
        val requestId = call.requestId
        if (!authorized(pending.authorization)) return finish(call, authorizationDenied(requestId))
        val tool = registry.get(call.toolId)
            ?: return finish(call, ToolResult.Failure(requestId, ErrorCodes.UNKNOWN_TOOL, "unknown tool"))
        // 1.9.125：批准之后重新验证——参数、策略（工具可能已不可用）、硬禁令（前台应用可能已经变了）。批准不能放宽硬禁令
        val errors = SchemaValidator.validate(tool.descriptor.inputSchema, call.arguments)
        if (errors.isNotEmpty()) return finish(call, ToolResult.Failure(requestId, ErrorCodes.INVALID_ARGUMENTS, errors.joinToString("; ")))
        val again = policy.evaluate(tool.descriptor)
        if (again is PolicyDecision.Deny) return finish(call, ToolResult.Failure(requestId, again.code, again.message))
        return run(pending.origin, call, tool, pending.epoch, pending.inputGeneration, pending.authorization, pending.screenAllowed)
    }

    companion object {
        private val external = ThreadLocal<RequestContext>()
        internal fun externalContext(): RequestContext? = external.get()

        // Model file commits must stay on the admitted worker, even after an async prompt.
        private val fileAdmission = ThreadLocal<() -> Boolean>()
        internal fun fileCallLive(): Boolean =
            !Thread.currentThread().isInterrupted && fileAdmission.get()?.invoke() == true

        const val MAX_THREADS = 24

        /** 每个工具真正开始执行前调用（FDS 用它在 AI 动手机时亮起屏幕边缘的光）。 */
        @Volatile
        var onRun: ((String) -> Unit)? = null

        /** 1.9.66：工具真正执行前调用（FDS 用它在 AI 动文件前先备份，给「撤回」用）。 */
        @Volatile
        var beforeRun: ((String, kotlinx.serialization.json.JsonObject) -> Unit)? = null

        /** 1.9.100：工具执行完调用（成功与否）。FDS 用它在「动屏幕」失败时马上收起提示。 */
        @Volatile
        var afterRun: ((String, Boolean) -> Unit)? = null

        /** 1.9.190：终端透明化——工具开始时给出「怎么用」（工具自己的 describeAction，和审批窗口同一句），结束时给出失败原因。 */
        @Volatile
        var onDetail: ((String, String) -> Unit)? = null
        @Volatile
        var onOutcome: ((String, ToolResult) -> Unit)? = null

        private val all = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<RequestCoordinator, Boolean>()))

        /** 用户按停止：所有协调器里正在跑的工具都中断。 */
        /** 1.9.142：全局停止代数。按一次停止加一；授权核对它，停止后旧许可全部失效。 */
        @Volatile
        var stopEpoch = 0L
            private set

        /** 所有协调器里正在执行的工具数（升级前等静止用）。 */
        fun activeCount(): Int = synchronized(all) { all.toList() }.sumOf { it.running.size }

        fun cancelEverything() {
            synchronized(all) { stopEpoch++ }
            val list = synchronized(all) { all.toList() }
            for (c in list) try { c.cancelAll() } catch (e: Throwable) { }
        }
    }

    init { all.add(this) }

    /** Called by the approval UI after the user taps Deny. */
    fun deny(requestId: String): ToolResult {
        if (external.get() != null || requestId.startsWith("relay-v3:") || scopedId(requestId)) return authorizationDenied(requestId)
        return denyInternal(requestId)
    }

    internal fun denyScoped(requestId: String): ToolResult {
        if (external.get() != null || !scopedId(requestId)) return authorizationDenied(requestId)
        return denyInternal(requestId)
    }

    private fun denyInternal(requestId: String): ToolResult {
        val pending = synchronized(lock) { pendingCalls.remove(requestId)?.also { inFlight.add(requestId) } }
            ?: return if (scopedId(requestId)) authorizationDenied(requestId) else existingOrUnknown(requestId)
        return pending.origin.bind { finish(pending.call, ToolResult.Denied(requestId)) }
    }

    private fun run(origin: Origin, call: ToolCall, tool: Tool, epoch: Long, inputGeneration: Any?, authorization: (() -> Boolean)?, screenAllowed: ((String) -> Boolean)?): ToolResult {
        if (!authorized(authorization)) return finish(call, authorizationDenied(call.requestId))
        if (inputGeneration != null && !confirmationGate.current(inputGeneration)) return inputDenied(call)
        // 到这里 requestId 已经被 submit/approve 占住了
        // 1.9.125：执行前一刻：停止了就不开始；硬禁令再查一次；备份失败就不改
        if (cancelEpoch != epoch) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "用户按了停止"))
        if (app.fds.update.UpgradeGate.closed) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "正在安装更新，暂时不执行任何操作"))
        hardDeny(call, tool)?.let { return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, it)) }
        try { onRun?.invoke(call.toolId) } catch (e: Throwable) { }
        try { onDetail?.invoke(call.toolId, tool.describeAction(call.arguments)) } catch (e: Throwable) { }
        val veto = try { guard?.invoke(call.toolId, call.arguments) } catch (e: Throwable) { "执行前的准备（备份）出错了，为了能撤回这次先不执行" }
        if (veto != null) {
            try { afterRun?.invoke(call.toolId, false) } catch (e: Throwable) { }
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, veto))
        }
        try { beforeRun?.invoke(call.toolId, call.arguments) } catch (e: Throwable) { }
        val limitMs = maxOf(tool.descriptor.timeoutMs * 2, 30_000L)
        if (cancelEpoch != epoch) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "用户按了停止"))
        // 升级入场计数：先登记再执行，直到工具线程真正退出才释放（取消 Future 不算退出）。
        // claim 保证只有一方释放：工作线程拿到就由它在 finally 里释放；从没开始就由这里释放。
        if (!app.fds.update.UpgradeGate.tryEnter()) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "正在安装更新，暂时不执行任何操作"))
        val claim = java.util.concurrent.atomic.AtomicBoolean(false)
        // 1.9.193：是哪个智能体发的调用，带到执行线程上（决定用哪个工作区）
        val future = try { pool.submit<kotlinx.serialization.json.JsonObject> { origin.bind {
            if (!claim.compareAndSet(false, true)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已取消")
            try {
                // Recheck on the actual worker after any queueing/preparation.
                if (cancelEpoch != epoch || !authorized(authorization))
                    throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "local authorization unavailable or revoked")
                // Atomic with reserve(). Only the real worker can release this ticket.
                // Gesture callbacks retain their own, independent ticket after dispatch.
                val ticket = inputGeneration?.let {
                    confirmationGate.beginCurrent(it) ?: throw ToolException(
                        ErrorCodes.TARGET_NOT_ALLOWED, "本人确认已使这次屏幕操作失效")
                }
                try {
                    if (call.toolId == "fs.write" || call.toolId == "fs.edit") {
                        fileAdmission.set { cancelEpoch == epoch && !app.fds.update.UpgradeGate.closed && authorized(authorization) }
                    }
                    if (authorization == null || authorization is RelayAdmission) tool.execute(call.arguments)
                    else ScopedResourceContext.withScope(screenAllowed) {
                        val data = tool.execute(call.arguments)
                        if (cancelEpoch != epoch || !authorized(authorization))
                            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "local authorization unavailable or revoked")
                        data
                    }
                } finally {
                    fileAdmission.remove()
                    if (ticket != null) confirmationGate.endInput(ticket)
                }
            } finally { app.fds.update.UpgradeGate.exit() }
        } } } catch (e: java.util.concurrent.RejectedExecutionException) {
            if (claim.compareAndSet(false, true)) app.fds.update.UpgradeGate.exit()
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "同时在跑的工具太多，稍后再试"))
        }
        running[call.requestId] = future
        if (cancelEpoch != epoch) future.cancel(true)
        val result: ToolResult = try {
            ToolResult.Success(call.requestId, future.get(limitMs, java.util.concurrent.TimeUnit.MILLISECONDS))
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "tool timed out")
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is ToolException) ToolResult.Failure(call.requestId, cause.code, cause.message)
            // The exception text is not forwarded: it might contain argument contents.
            else ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "tool execution failed")
        } catch (e: InterruptedException) {
            future.cancel(true)
            ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "tool execution interrupted")
        } catch (e: java.util.concurrent.CancellationException) {
            ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "用户按了停止")
        } finally {
            running.remove(call.requestId)
            if (claim.compareAndSet(false, true)) app.fds.update.UpgradeGate.exit()   // 从未开始执行的由这里释放
        }
        try { afterRun?.invoke(call.toolId, result is ToolResult.Success) } catch (e: Throwable) { }
        try { onOutcome?.invoke(call.toolId, result) } catch (e: Throwable) { }
        return finish(call, result)
    }

    // 1.9.125：线程数有上限（以前不限）。等审批的请求不占线程（审批在执行之前），所以不会被审批堵死
    private val pool = java.util.concurrent.ThreadPoolExecutor(
        2, MAX_THREADS, 60L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()
    ) { r -> Thread(r, "fds-tool").also { it.isDaemon = true } }

    private fun finish(call: ToolCall, result: ToolResult): ToolResult {
        synchronized(lock) {
            results[call.requestId] = result
            inFlight.remove(call.requestId)
            if (result !is ToolResult.PendingApproval && seen.add(call.requestId)) {
                seenOrder.addLast(call.requestId)
                while (seenOrder.size > 20000) seen.remove(seenOrder.removeFirst())
            }
            // 等审批的不无限堆积：超过 50 个就把最早的作废，并且结果里也标成已过期（不再假装还能批）
            while (pendingCalls.size > 50) {
                val old = pendingCalls.keys.first()
                pendingCalls.remove(old)
                results[old] = expired(old, "等待审批的请求太多，这个已过期")
            }
        }
        audit.record(AuditEvent(clock(), call.requestId, call.toolId, outcomeOf(result)))
        return result
    }

    private fun existingOrUnknown(requestId: String): ToolResult =
        synchronized(lock) { results[requestId] }
            ?: ToolResult.Failure(requestId, ErrorCodes.INVALID_REQUEST, "no such request")

    private fun outcomeOf(result: ToolResult): String = when (result) {
        is ToolResult.Success -> "success"
        is ToolResult.Failure -> "failure:" + result.code
        is ToolResult.PendingApproval -> "pending_approval"
        is ToolResult.Denied -> "denied"
    }

    private fun isValidId(id: String): Boolean = id.isNotBlank() && id.length <= 128
}
