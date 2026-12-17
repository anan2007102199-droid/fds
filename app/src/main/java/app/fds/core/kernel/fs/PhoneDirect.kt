package app.fds.core.kernel.fs

import android.content.Context
import app.fds.core.execution.RequestCoordinator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import app.fds.UndoLog
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.Outcome
import app.fds.core.kernel.grant.TaskHandle
import app.fds.tools.device.PythonUndo
import app.fds.tools.files.FsGuard
import app.fds.tools.files.FsWriteRules
import app.fds.update.SensitiveConfirm
import app.fds.update.UpgradeGate
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** 宿主界面的单文件入口。预览和历史在 IO 线程调用，不注册为 AI 工具。 */
object PhoneDirect {
    data class Change(val path: String, val beforeBytes: Long, val afterBytes: Long,
                      val beforeSha256: String, val afterSha256: String)
    data class Record(val id: String, val time: Long, val title: String, val paths: List<String>,
                      val undone: Boolean, val pending: Boolean)
    class Plan internal constructor(internal val tx: PhoneSwap, internal val task: TaskHandle?,
                                    internal val epoch: Long, beforeBytes: Long) {
        val fingerprint = tx.fingerprint
        val changes = listOf(Change(tx.path, beforeBytes, tx.size, tx.before, tx.after))
        internal val used = AtomicBoolean()
        internal val created = android.os.SystemClock.elapsedRealtime()
    }

    private fun relative(ctx: Context, f: File): String {
        val path = f.relativeTo(FsGuard.root().canonicalFile).invariantSeparatorsPath
        check(FsGuard.resolve(ctx, path) == f)
        return path
    }

    data class Source(val path: String, val text: String, val sha256: String)

    fun readSource(ctx: Context, path: String): Source {
        val f = FsGuard.resolve(ctx, path)
        require(!FsWriteRules.isBinary(f.name))
        val data = PhoneSwap.read(f)
        return Source(relative(ctx, f), data.decodeToString(throwOnInvalidSequence = true), PhoneSwap.hash(data))
    }

    /** 编辑器优先使用这个重载，避免把打开文件之后发生的外部编辑当成已预览。 */
    fun preview(ctx: Context, source: Source, newText: String): Plan =
        preview(ctx, source.path, newText).also {
            check(it.changes.single().beforeSha256 == source.sha256) { "打开后文件已变化，请重新读取" }
        }

    fun preview(ctx: Context, path: String, newText: String): Plan {
        require(newText.length <= PhoneSwap.LIMIT)
        val task = Grants.current
        val epoch = Grants.epoch()
        val f = FsGuard.resolve(ctx, path)
        require(!FsWriteRules.isBinary(f.name)) { "不支持覆盖二进制文件" }
        val rel = relative(ctx, f)
        val original = PhoneSwap.read(f)
        val owner = task?.taskId ?: UUID.randomUUID().toString()
        val id = "phone:" + owner + ":" + PhoneSwap.hash(rel.toByteArray())
        val tx = PhoneSwap(id, rel, PhoneSwap.hash(original), false,
            newText.encodeToByteArray(throwOnInvalidSequence = true))
        return Plan(tx, task, epoch, original.size.toLong())
    }

    fun estimateBackupBytes(plan: Plan): Long = if (plan.tx.restore) 0L else plan.changes.single().beforeBytes

    fun history(ctx: Context): List<Record> = PythonUndo.store(ctx).tasks().mapNotNull { task ->
        if (!task.id.startsWith("phone:")) return@mapNotNull null
        val c = task.changes.singleOrNull() ?: return@mapNotNull null
        val path = runCatching { relative(ctx, File(c.path)) }.getOrNull() ?: return@mapNotNull null
        Record(task.id, task.time, task.title, listOf(path), task.undone, c.post == "phone:pending")
    }.sortedByDescending { it.time }

    fun previewUndo(ctx: Context, id: String): Plan {
        require(id.startsWith("phone:"))
        val task = Grants.current
        val epoch = Grants.epoch()
        val store = PythonUndo.store(ctx)
        val c = store.tasks().single { it.id == id && !it.undone }.changes.single()
        val f = File(c.path)
        val rel = relative(ctx, f)
        val original = PhoneSwap.read(f)
        val before = PhoneSwap.hash(original)
        check(c.post == "file:$before") { "文件已变化或结果未核实，无法自动撤回" }
        val h = checkNotNull(c.hash)
        require(h.matches(Regex("[0-9a-f]{64}")))
        val obj = store.objectFile(h)
        check(!java.nio.file.Files.isSymbolicLink(obj.toPath()))
        val saved = PhoneSwap.read(obj.canonicalFile)
        check(PhoneSwap.hash(saved) == h) { "原件核验失败" }
        return Plan(PhoneSwap(id, rel, before, true, saved), task, epoch, original.size.toLong())
    }

    internal fun editText(text: String, find: String, replacement: String): String {
        require(find.isNotEmpty())
        val at = text.indexOf(find)
        require(at >= 0 && text.indexOf(find, at + 1) < 0) { "原文须恰好出现一次" }
        return text.replaceRange(at, at + find.length, replacement)
    }

    // Only the authenticated action can signal approval. A late callback has no write capability.
    internal class Decision {
        private val result = java.util.concurrent.atomic.AtomicReference<Boolean?>()
        private val ready = CountDownLatch(1)
        fun finish(ok: Boolean) {
            if (result.compareAndSet(null, ok)) ready.countDown()
        }
        fun await(ms: Long): Boolean = try {
            ready.await(ms, TimeUnit.MILLISECONDS) && result.get() == true
        } finally { finish(false) }
    }

    internal fun modelReplace(ctx: Context, path: String, change: (String) -> String): String {
        val task = Grants.current
        val epoch = Grants.epoch()
        check(RequestCoordinator.fileCallLive())
        val source = readSource(ctx, path)
        val text = change(source.text)
        val plan = preview(ctx, source, text)
        check(plan.task === task && plan.epoch == epoch && RequestCoordinator.fileCallLive())
        check(plan.used.compareAndSet(false, true))
        val answer = Decision()
        val diff = difference(source.text, text)
        SensitiveConfirm.request(ctx.applicationContext, "AI 请求覆盖手机原文件",
            description(plan) + "\n" + diff,
            { answer.finish(true); "身份已确认" }, { answer.finish(false) })
        check(answer.await(100_000)) { "本人未确认或等待超时" }
        return commit(ctx, plan, RequestCoordinator.Companion::fileCallLive)
    }

    internal fun difference(old: String, new: String): String {
        val start = old.commonPrefixWith(new).length
        val suffix = old.substring(start).commonSuffixWith(new.substring(start)).length
        fun part(s: String, limit: Int): String {
            val end = s.length - suffix
            val segment = s.substring(start, end)
            val shown = segment.take(limit).map {
                if (Character.getType(it) == Character.FORMAT.toInt() ||
                    (it.isISOControl() && it != '\n' && it != '\t')) '�' else it
            }.joinToString("")
            val quoted = kotlinx.serialization.json.JsonPrimitive(shown).toString()
            return if (segment.length > limit) "$quoted…（仅显示前 $limit 字符）" else quoted
        }
        require(new.length - suffix - start <= 50_000)
        return "从第 ${start + 1} 个字符起，变更范围内原文（转义显示）\n${part(old, 1200)}\n改为\n${part(new, 50_000)}"
    }

    /** 只能提交已展示的同一 Plan，拒绝或过期后重新预览。 */
    fun requestCommit(ctx: Context, plan: Plan, onResult: (String) -> Unit) {
        check(plan.used.compareAndSet(false, true)) { "请重新预览" }
        val title = if (plan.tx.restore) "撤回手机文件覆盖" else "覆盖手机原文件"
        val body = description(plan)
        val app = ctx.applicationContext
        SensitiveConfirm.request(ctx, title, body, { commit(app, plan) }, onResult)
    }

    private fun description(plan: Plan): String {
        val tx = plan.tx
        val change = plan.changes.single()
        return "手机:/「" + tx.path + "」\n" + change.beforeBytes + " → " + tx.size +
            " 字节\n原内容摘要 " + tx.before.take(16) + "\n目标摘要 " + tx.after.take(16) +
            if (tx.restore) "\n恢复首次备份的原件，本次撤回不能重做。" else "\n预计备份最多 " + estimateBackupBytes(plan) + " 字节"
    }

    private fun commit(ctx: Context, plan: Plan, admitted: () -> Boolean = { true }): String {
        val tx = plan.tx
        fun live() = admitted() && Grants.current === plan.task && Grants.epoch() == plan.epoch &&
            android.os.SystemClock.elapsedRealtime() - plan.created in 0L..300_000L
        check(live()) { "任务已变化，请重新预览" }
        val key = "file.write:" + tx.path.substringBefore('/')
        check(UpgradeGate.tryEnter()) { "正在安装更新" }
        try {
            // 无任务时仅接受本机用户本人刚刚认证的 UI 操作；有任务时额外要求有效的单次许可。
            val permit = plan.task?.let {
                checkNotNull(Grants.store.authorizeCommit(it, plan.epoch, plan.fingerprint, setOf(key))) { "没有提交权限" }
            }
            if (permit != null) check(Grants.store.start(permit)) { "提交许可已失效" }
            var outcome = Outcome.UNKNOWN
            try {
                if (!tx.restore) UndoLog.cannotBackup(ctx, estimateBackupBytes(plan))?.let { error(it) }
                val root = FsGuard.root().canonicalFile
                FsTx.replacePhone(tx, plan.fingerprint, root, FsProgram.txDir(ctx), PythonUndo.store(ctx)) {
                    check(live() && (permit == null || Grants.store.check(permit, key))) { "授权已失效" }
                    FsGuard.resolve(ctx, tx.path)
                }
                outcome = Outcome.DONE
            } finally {
                if (permit != null) Grants.store.close(permit, outcome)
            }
            UndoLog.enforceV2(ctx)
            return if (tx.restore) "已恢复原件" else "已覆盖并核验"
        } finally { UpgradeGate.exit() }
    }
}
