package app.fds.relay

import app.fds.RemoteCaller

import app.fds.core.ai.Unified as RelayUnified
import app.fds.core.tool.ToolException as RelayToolException

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import app.fds.FdsApp
import app.fds.SocialGuard
import app.fds.Tiers
import app.fds.tools.dev.GitHub as TaskGitHub
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * AI 连接：手机一直连着中转站，任何支持 MCP 自定义连接器的 AI（Claude 等）都能通过它用 FDS 的工具。
 * AI 发来一个操作 → 先在手机上弹窗问你 → 你点允许才走 FDS 原来的工具（黑名单、银行页拦截等照常生效）→ 结果发回去。
 * 读屏/点击/打开应用 + 通用入口 fds_tools / fds_call（FDS 的全部工具）。只读的不弹窗，其他问一次可选“这次连接里不再问”。
 */
class RelayService : Service() {
    enum class ResetResult { ROTATED, DISCONNECTED, FAILED }

    companion object {
        const val KEY_URL = "relay_url"
        const val KEY_ON = "relay_on"
        private const val CHANNEL = "fds_relay"
        private const val NOTE_ID = 4721

        /** 给界面看的状态。 */
        @Volatile var status: String = "没开"
        @Volatile var lastAction: String = ""

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, RelayService::class.java))
        }

        @Volatile private var running: RelayService? = null
        internal fun revokeDevTask() {
            running?.let { service ->
                service.grantEpoch.incrementAndGet()
                service.session?.task = null
            }
        }
        internal fun taskRepo(): String? {
            val service = running ?: return null
            return service.session?.task?.takeIf {
                it.live(android.os.SystemClock.elapsedRealtime(), service.grantEpoch.get())
            }?.repo
        }

        fun stop(c: Context) {
            running?.disconnect()
            c.stopService(Intent(c, RelayService::class.java))
        }

        /** Call from the local UI on the main thread. Always leave the switch OFF.
         * ROTATED: re-read KEY_URL. DISCONNECTED: provision a new server credential.
         * FAILED: do not report success or reconnect. No secret in the result. */
        fun resetSecret(context: Context): ResetResult {
            check(Looper.myLooper() == Looper.getMainLooper())
            val c = context.applicationContext
            running?.disconnect()
            status = "没开"
            lastAction = ""
            runCatching { c.stopService(Intent(c, RelayService::class.java)) }
            runCatching { (c.getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTE_ID + 1) }
            return try {
                val prefs = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
                val old = prefs.getString(KEY_URL, null).orEmpty().trim()
                val fresh = LegacyRelaySession.replacement(old) { RelayLogic.newSecret() }
                val cleared = !RelayLogic.isV2(old) || runCatching {
                    app.fds.core.ai.KeyVault(c).forgetRelayDevice(RelayLogic.deviceTokenSlot(old))
                }.getOrDefault(false)
                val saved = prefs.edit().putBoolean(KEY_ON, false).remove(RelayLogic.KEY_ALWAYS)
                    .putString(KEY_URL, fresh).commit()
                when {
                    !saved || !cleared -> ResetResult.FAILED
                    fresh == null -> ResetResult.DISCONNECTED
                    else -> ResetResult.ROTATED
                }
            } catch (_: Exception) { ResetResult.FAILED }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var session: LegacyRelaySession? = null
    private val grantEpoch = java.util.concurrent.atomic.AtomicLong()
    private val tierListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "full_control" || key == "files_mode" || key.startsWith("allow_"))
            grantEpoch.incrementAndGet()
    }

    override fun onCreate() {
        super.onCreate()
        getSharedPreferences("fds_prefs", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(tierListener)
    }
    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var stopped = false
    private var failures = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI 连接", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTE_ID, note("正在连接中转站…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!getSharedPreferences("fds_prefs", MODE_PRIVATE).getBoolean(KEY_ON, false)) {
            disconnect()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        running = this
        stopped = false
        if (socket == null) connect()
        return START_STICKY
    }

    @Synchronized private fun disconnect() {
        stopped = true
        session?.revoke()
        session = null
        main.removeCallbacksAndMessages(null)
        socket?.cancel()
        socket = null
        status = "没开"
    }

    override fun onDestroy() {
        getSharedPreferences("fds_prefs", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(tierListener)
        disconnect()
        if (running === this) running = null
        super.onDestroy()
    }

    private fun note(text: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val pi = if (launch != null) PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE) else null
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AI 连接")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    // 1.9.203：外部 AI 开始动你的手机时弹一条通知（安静 10 分钟后的第一个请求），不是你让的就去「外部 AI 连接」换地址。
    @Volatile private var lastRemoteAt = 0L
    private fun announceRemote(summary: String) {
        val now = System.currentTimeMillis()
        val quiet = now - lastRemoteAt > 10 * 60_000L
        lastRemoteAt = now
        if (!quiet) return
        try {
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("外部 AI 正在使用你的手机")
                .setStyle(Notification.BigTextStyle().bigText("第一步：" + summary.take(80) +
                    "\n不是你让它做的？去「我的 → 外部 AI 连接」点「换一个」，旧地址立刻作废。"))
                .setContentText("第一步：" + summary.take(60))
                .setAutoCancel(true)
                .build()
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID + 1, n)
        } catch (e: Exception) { }
    }

    private fun setStatus(s: String) {
        status = s
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, note(s))
        } catch (e: Exception) { }
    }

    private fun log(s: String) {
        try { (application as FdsApp).log.add("【AI 连接】" + s) } catch (e: Exception) { }
    }

    @Synchronized private fun connect() {
        if (stopped || socket != null || !getSharedPreferences("fds_prefs", MODE_PRIVATE).getBoolean(KEY_ON, false)) return
        val url = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString(KEY_URL, "")?.trim().orEmpty()
        val bad = RelayLogic.checkUrl(url)
        if (bad != null) {
            setStatus("地址不对：$bad")
            return
        }
        setStatus("正在连接中转站…")
        val req = try {
            val builder = Request.Builder().url(url)
            if (RelayLogic.isV2(url)) {
                val token = app.fds.core.ai.KeyVault(this).load(RelayLogic.deviceTokenSlot(url)).orEmpty()
                if (!RelayLogic.validDeviceToken(token)) {
                    setStatus("缺少 V2 设备凭证，请在高级设置中配置")
                    return
                }
                builder.header("Authorization", "Bearer $token")
            }
            builder.build()
        } catch (e: Exception) {
            setStatus("连接配置无效")
            return
        }
        val lease = LegacyRelaySession()
        session = lease
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                lease.publish {
                    failures = 0
                    setStatus("已连上，等 AI 发指令")
                    log("已连上中转站")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!lease.live()) return
                val m = try { Json.parseToJsonElement(text) as? JsonObject } catch (e: Exception) { null } ?: return
                if ((m["type"] as? JsonPrimitive)?.contentOrNull != "call") return
                val id = (m["id"] as? JsonPrimitive)?.contentOrNull ?: return
                val tool = (m["tool"] as? JsonPrimitive)?.contentOrNull ?: ""
                val args = m["args"] as? JsonObject ?: buildJsonObject { }
                // Advisory only. No arguments, grant decisions or credentials leave the device.
                fun progress(phase: String) {
                    lease.publish {
                        webSocket.send(buildJsonObject {
                            put("type", "progress"); put("id", id); put("phase", phase)
                        }.toString())
                    }
                }
                progress("queued")
                // 一次只做一个操作，按顺序来
                try {
                    lease.enqueue {
                        var img: Pair<String, String>? = null
                        val (ok, out) = try {
                            RemoteCaller.run {
                                if (tool == "view_image") {
                                    val path = (args["path"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                    val prompt = "外部 AI 请求读取并发送图片：" + path.take(240)
                                    lease.publish { announceRemote(prompt) }
                                    progress("approval")
                                    if (!lease.live() || (application as FdsApp).approver.askRelay(prompt, false) != 1 ||
                                        !lease.live()) false to "未允许发送图片"
                                    else {
                                        progress("running")
                                        viewImage(args).let { (o, t, i) -> img = i; o to t }
                                    }
                                } else handle(tool, args, lease, ::progress)
                            }
                        } catch (e: Exception) {
                            false to ("FDS 出错了：" + (e.message ?: e.javaClass.simpleName).take(120))
                        }
                        val payload = buildJsonObject {
                            put("type", "result"); put("id", id); put("ok", ok); put("text", RelayLogic.clip(out, 20000))
                            img?.let { put("image", it.first); put("mime", it.second) }
                        }.toString()
                        lease.publish { webSocket.send(payload) }
                    }
                } catch (e: Exception) { }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                lease.revoke()
                retry(webSocket, "连接已关闭")
                webSocket.cancel()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(webSocket, "断开了")

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val why = when (response?.code) {
                    401 -> "设备凭证无效或已撤销"
                    404 -> "密钥不对（中转站说找不到）"
                    null -> "连不上（网络或地址问题）"
                    else -> "中转站回了 " + response.code
                }
                retry(webSocket, why)
            }
        })
    }

    @Synchronized private fun retry(ws: WebSocket, why: String) {
        if (socket !== ws) return
        session?.revoke()
        session = null
        socket = null
        if (stopped) return
        val wait = RelayLogic.backoffSeconds(failures++)
        setStatus(why + "，" + wait + " 秒后重连")
        main.postDelayed({ if (!stopped && socket == null) connect() }, wait * 1000)
    }

    /**
     * 1.9.23：把一张图传给 Claude 看（只读）。小图像素放大，大图缩小；透明底铺深灰，贴图边缘看得清。
     * 银行支付类路径不碰；只读工作区和 FDS 允许访问的手机存储。
     */
    private fun viewImage(args: JsonObject): Triple<Boolean, String, Pair<String, String>?> {
        val path = (args["path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (path.isEmpty()) return Triple(false, "要给 path", null)
        val maxSide = ((args["max_side"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 1024).coerceIn(128, 1600)
        val f = try {
            if (path.startsWith("files/")) app.fds.tools.device.CodeWorkspace.resolve(this, path)
            else app.fds.tools.files.FsGuard.resolve(this, path)
        } catch (e: Exception) { return Triple(false, "这个位置不能读：" + (e.message ?: "").take(80), null) }
        if (!f.isFile) return Triple(false, "没有这张图：$path", null)
        val src = android.graphics.BitmapFactory.decodeFile(f.path) ?: return Triple(false, "打不开，可能不是图片", null)
        val k = maxSide.toFloat() / maxOf(src.width, src.height)
        val w = (src.width * k).toInt().coerceAtLeast(1); val h = (src.height * k).toInt().coerceAtLeast(1)
        val scaled = android.graphics.Bitmap.createScaledBitmap(src, w, h, k < 1f) // 放大时不平滑，像素清楚
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).apply { drawColor(0xFF2B2F37.toInt()); drawBitmap(scaled, 0f, 0f, null) }
        val bos = java.io.ByteArrayOutputStream()
        out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, bos)
        var bytes = bos.toByteArray(); var mime = "image/png"
        // 中转站单条消息上限约 1MB（base64 后会变大三分之一）
        for (q in intArrayOf(88, 75, 60)) {
            if (bytes.size <= 600_000) break
            bos.reset(); out.compress(android.graphics.Bitmap.CompressFormat.JPEG, q, bos); bytes = bos.toByteArray(); mime = "image/jpeg"
        }
        if (bytes.size > 700_000) return Triple(false, "图太大传不过来，把 max_side 调小再试", null)
        log("给 Claude 看图：" + f.name)
        return Triple(true, "图：" + f.name + "（原图 " + src.width + "×" + src.height + "，发送 " + w + "×" + h + "）",
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP) to mime)
    }

    /** 把 FDS 的工具清单给 Claude 看（id、名字、一句话说明、参数）。 */
    private fun toolList(core: app.fds.FdsCore): String = RelayLogic.toolGuide(core.registry.descriptors()) +
        if (getSharedPreferences("fds_prefs", MODE_PRIVATE).getBoolean(DevTask.ENABLE, false)) DevTask.GUIDE else ""

    @Suppress("unused")
    private fun toolListOld(core: app.fds.FdsCore): String {
        val sb = StringBuilder("FDS 的全部工具。用 fds_call 调用：{\"tool\": id, \"args\": {...}}。标 [只读] 的不弹窗直接做；其他第一次会在手机上问用户。\n")
        for (d in core.registry.descriptors()) {
            val first = d.description.substringBefore('。').take(80)
            val params = (d.inputSchema["properties"] as? JsonObject)?.keys?.joinToString(",").orEmpty()
            sb.append(d.id).append(if (d.readOnly) " [只读]" else "").append(" — ").append(d.name)
                .append("：").append(first)
            if (params.isNotEmpty()) sb.append(" 参数(").append(params).append(")")
            sb.append('\n')
        }
        return sb.toString()
    }

    /** 按你在 FDS 里的开关加载能力；读屏、点击、打字对 Claude 连接默认开（每个动作你都能在弹窗里拒绝）。 */
    private fun loadSwitches(core: app.fds.FdsCore) {
        val p = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        core.screenReadAllowed = true
        core.touchAllowed = true
        core.typingAllowed = true
        core.settingsAllowed = p.getBoolean("allow_settings", false)
        core.clipboardAllowed = p.getBoolean("allow_clipboard", false)
        core.notificationsAllowed = p.getBoolean("allow_notif", false)
        core.screenImageAllowed = p.getBoolean("allow_ocr", false)
        core.shizukuAllowed = p.getBoolean("allow_shizuku", false)
        try { app.fds.tools.screen.ScreenPrivacy.load(p) } catch (e: Exception) { }
    }

    /** 弹窗关掉后，等前台回到原来的应用再动手（不然读到的是 FDS 自己的弹窗）。 */
    private fun waitPopupGone() {
        val self = packageName
        val end = System.currentTimeMillis() + 2500
        Thread.sleep(250)
        while (System.currentTimeMillis() < end) {
            val pkg = try {
                app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
            } catch (e: Exception) { null }
            if (pkg != null && pkg != self) return
            Thread.sleep(150)
        }
    }

    /** 真正干活：（需要时）问你 → 走 FDS 原来的工具。返回 (成功没, 给 Claude 的文字)。 */
    private fun handle(tool: String, args: JsonObject, lease: LegacyRelaySession, progress: (String) -> Unit): Pair<Boolean, String> {
        if (!lease.live()) return false to "连接已失效"
        val app = application as FdsApp
        val core = app.core
        if (tool == "fds_tools") return true to toolList(core)
        val r = RelayLogic.map(tool, args) { RelayLogic.pickPackage(launcherApps(), it) }
        val raw = r.mapped ?: return false to (r.error ?: "参数不对")
        val prefs = getSharedPreferences("fds_prefs", MODE_PRIVATE)
        val epoch = grantEpoch.get()
        fun full() = Tiers.current(prefs) == Tiers.ALL
        fun enabled() = full() && prefs.getBoolean(DevTask.ENABLE, false) && grantEpoch.get() == epoch && lease.live()
        fun now() = android.os.SystemClock.elapsedRealtime()
        fun checkout(repo: String) = TaskGitHub.loadMeta(this, repo)?.let {
            it.repo == repo && it.branch == "main"
        } == true
        val ticket = (raw.args["_task"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (raw.toolId == "task.end") {
            val current = lease.task ?: return false to "没有进行中的开发任务"
            if (ticket != current.id) return false to "任务编号不符"
            lease.task = null
            return true to "任务授权已结束"
        }
        if (raw.toolId == "task.begin") {
            if (!enabled()) return false to "请在完全控制下启用开发任务一次授权"
            val plan = DevTask.parse(raw.args, epoch) ?: return false to "参数不对：repo 写完整 owner/repo；push 写 true 或 false（不加引号）；workflows 写数组，最多 3 个 .yml 文件名；title 可省略，最多 48 字，只用文字、数字和空格 - _ . /；不要带其他字段"
            if (!checkout(plan.repo)) return false to "请先准备该仓库的 main 工作区"
            if (lease.task?.live(now(), epoch) == true) return false to "请先结束当前开发任务"
            progress("approval")
            if (app.approver.askRelay(plan.summary, false) != 1) return false to "任务未获批准，请停止"
            waitPopupGone()
            if (!enabled() || !checkout(plan.repo)) return false to "授权环境已变化"
            plan.begin(now())
            if (!lease.publish { lease.task = plan }) return false to "连接已失效"
            setStatus("开发任务 · " + plan.repo)
            return true to buildJsonObject { put("_task", plan.id); put("repo", plan.repo) }.toString()
        }
        val task = if ("_task" in raw.args) {
            val current = lease.task
            if (current == null || ticket != current.id || !enabled() || !current.live(now(), epoch))
                return false to "任务已失效或编号不符"
            current
        } else null
        val m0 = if (task == null) raw else RelayLogic.Mapped(raw.toolId, JsonObject(raw.args - "_task"))
        // 1.9.59：统一工具（file.* / memory）在连接里也能用，改写成原来的工具再走审批
        var m1 = m0
        if (m0.toolId in RelayUnified.IDS) {
            try {
                RelayUnified.route(m0.toolId, m0.args)?.let { m1 = RelayLogic.Mapped(it.first, it.second) }
            } catch (e: RelayToolException) {
                return false to ("参数不对：" + e.message)
            }
        }
        val mapped = RelayLogic.fitTimeout(m1)
        val fdsTool = core.registry.get(mapped.toolId)
            ?: return false to "没有这个工具：${mapped.toolId}（用 fds_tools 查有哪些）"
        loadSwitches(core)
        val d = fdsTool.descriptor
        val summary = try { fdsTool.describeAction(mapped.args) } catch (e: Exception) { mapped.toolId }
        if (!lease.publish {
            lastAction = "AI 想：$summary"
            announceRemote(summary)
        }) return false to "连接已失效"
        log("请求 ${mapped.toolId} → $summary")
        if (app.approver.socialBlocked(mapped.toolId, summary)) {
            log("拦下（用户的社交账号）：$summary")
            return false to SocialGuard.WHY
        }
        if (task != null && (!checkout(task.repo) ||
            (d.risk != RiskLevel.LOW && d.risk != RiskLevel.MEDIUM) ||
            !task.reserve(mapped.toolId, mapped.args, now(), epoch, d.risk == RiskLevel.LOW, d.approval == ApprovalMode.ALWAYS)))
            return false to "不在本任务授权范围，或次数已用完"
        val scope = RelayLogic.sessionScope(mapped, full(), d.risk == RiskLevel.LOW, d.approval == ApprovalMode.ALWAYS)
            ?: RelayLogic.screenScope(mapped.toolId, full(), d.readOnly, d.risk == RiskLevel.MEDIUM, d.approval == ApprovalMode.NEVER)
        val grantKey = RelayLogic.grantKey(epoch, mapped.toolId, scope)
        fun active() = if (task != null) enabled() && lease.task === task && task.live(now(), epoch)
            else lease.live() && (scope == null || (full() && epoch == grantEpoch.get()))
        val mode = if (scope != null) RelayLogic.Ask.SESSION else RelayLogic.askMode(
            mapped.toolId, d.readOnly, d.risk == RiskLevel.LOW,
            d.approval == ApprovalMode.ALWAYS, false
        )
        val needAsk = task == null && lease.needsApproval(mode, grantKey)
        if (needAsk) {
            if (!lease.live()) return false to "连接已失效"
            setStatus("等你确认：$summary")
            progress("approval")
            val range = when {
                scope != null -> "范围：$scope\n本次连接允许：${RelayLogic.grantGroup(mapped.toolId)}。断开或更改权限后失效。\n"
                mode == RelayLogic.Ask.EACH -> "仅限这次操作，每次都需确认。\n"
                else -> "仅限本次连接使用此工具。\n"
            }
            val c = app.approver.askRelay("外部 AI · ${mapped.toolId}\n$range$summary", mode == RelayLogic.Ask.SESSION)
            if (!lease.live()) return false to "连接已失效"
            if (c == 0) {
                setStatus("已连上（上一步被你拒绝）")
                log("你拒绝了：$summary")
                return false to "用户在手机上拒绝了这个操作（或 60 秒没回应）。请停下来问用户，不要换个方法重试。"
            }
            if (c == 2 && mode == RelayLogic.Ask.SESSION) lease.remember(grantKey) {}
            waitPopupGone()
        }
        if (!lease.live()) return false to "连接已失效"
        val requestId = UUID.randomUUID().toString()
        progress("running")
        if (!active()) return false to "授权已失效"
        val first = core.coordinator.submitLegacyRelay(ToolCall(requestId, mapped.toolId, mapped.args), ::active)
        val res = if (first is ToolResult.PendingApproval) {
            if (active()) core.coordinator.approve(requestId) else core.coordinator.deny(requestId)
        } else first
        if (!lease.live()) return false to "连接已失效"
        setStatus("已连上，等 AI 发指令")
        return when (res) {
            is ToolResult.Success -> {
                log("完成：$summary")
                true to res.data.toString()
            }
            is ToolResult.Failure -> {
                log("没成功：$summary（" + res.code + "）")
                val hint = if (res.code == ErrorCodes.CAPABILITY_UNAVAILABLE)
                    "。请让用户在 FDS 里打开对应的开关（如系统设置、剪贴板、通知、截图识字、Shizuku），或确认无障碍服务开着。" else ""
                false to ("没成功（" + res.code + "）：" + res.message + hint)
            }
            is ToolResult.Denied -> false to "用户拒绝了。"
            is ToolResult.PendingApproval -> false to "还在等确认。"
        }
    }

    /** 手机上能打开的应用：(显示名, 包名)。 */
    private fun launcherApps(): List<Pair<String, String>> {
        val pm = packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return try {
            pm.queryIntentActivities(i, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
        } catch (e: Exception) { emptyList() }
    }
}
