package app.fds.relay

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * Claude 连接（中转站）里不碰安卓的部分，方便在电脑上测试。
 * Claude 那边的工具名 → FDS 自己的工具 id 和参数。
 */
object RelayLogic {
    data class Mapped(val toolId: String, val args: JsonObject)

    /**
     * 1.9.59：FDS = 给 AI 用的安卓工具箱 + 说明书。接进来的别家 AI 第一眼看到的是这份说明：
     * 怎么调、先查做法、路径规则、核心工具写全，技能包按组列名字；已合并的旧工具不列（叫旧名仍能用）。
     */
    fun toolGuide(all: List<app.fds.core.tool.ToolDescriptor>): String {
        val G = app.fds.core.ai.ToolGroups
        fun params(d: app.fds.core.tool.ToolDescriptor) = (d.inputSchema["properties"] as? JsonObject)?.keys?.joinToString(",").orEmpty()
        fun line(d: app.fds.core.tool.ToolDescriptor, full: Boolean): String {
            val desc = if (full) d.description.take(900) else d.description.substringBefore('。').take(60)
            val p = params(d)
            return d.id + (if (d.readOnly) " [只读]" else "") + " — " + d.name + "：" + desc + (if (p.isNotEmpty()) " 参数($p)" else "")
        }
        val visible = all.filter { it.id != "debug.echo" && G.groupOf(it.id)?.id != G.LEGACY }
        val sb = StringBuilder()
        sb.append("FDS：给 AI 用的安卓手机工具箱。用 fds_call 调用：{\"tool\": id, \"args\": {...}}。[只读] 的直接做，其它第一次会在手机上问用户。\n")
        sb.append("\n【怎么用】\n")
        sb.append("1. 动手前先 methods {task:要做的事} 拿这类事的做法（步骤、怎么确认做对、常见坑）。\n")
        sb.append("2. 文件只用 file.read/write/edit/list/op。路径：工作区直接写 files/a.csv；手机存储写 手机:Download/a.txt；收集箱写 收集箱:名字；我的文件写 我的文件:名字。\n")
        sb.append("3. 处理数据、算数、批量改文件：先 file.op import 进工作区，用 code.exec 跑 Python，做好再 file.op export 存回手机。\n")
        sb.append("4. 改文件前先读原文；说「做好了」前亲眼验证。付款、输密码、替用户发消息一律不做。\n")
        sb.append("\n【核心工具】\n")
        val other = setOf("life.note", "media.control", "debug.needs_approval", "image.gen", "vision.detect")
        visible.filter { G.groupOf(it.id) == null && it.id !in other }.forEach { sb.append(line(it, true)).append('\n') }
        sb.append("\n【技能包】需要时直接调；参数不清楚先调一次看报错里的说明\n")
        for (g in G.ALL) {
            val ds = visible.filter { G.groupOf(it.id)?.id == g.id }
            if (ds.isEmpty()) continue
            sb.append("◆ ").append(g.title).append('\n')
            ds.forEach { sb.append("  ").append(line(it, false)).append('\n') }
        }
        visible.filter { it.id in other }.takeIf { it.isNotEmpty() }?.let { os ->
            sb.append("◆ 其它（生图、识别物体、媒体控制、陪伴日记）\n")
            os.forEach { sb.append("  ").append(line(it, false)).append('\n') }
        }
        sb.append("\n旧工具名（fs.*、code.read/write/edit、ws.*、inbox.*、memory.save 等）仍然能用，但请用上面的统一工具。\n")
        return sb.toString()
    }

    /** 返回 null 表示参数不对，错误原因放在 error 里。 */
    class Result(val mapped: Mapped?, val error: String?)

    fun map(tool: String, args: JsonObject, findPackage: (String) -> String?): Result {
        return when (tool) {
            "screen_read" -> Result(Mapped("screen.read", buildJsonObject { }), null)
            "screen_tap" -> {
                val text = (args["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val x = (args["x"] as? JsonPrimitive)?.doubleOrNull
                val y = (args["y"] as? JsonPrimitive)?.doubleOrNull
                when {
                    text.isNotEmpty() -> Result(Mapped("screen.tap", buildJsonObject { put("text", text.take(100)) }), null)
                    x != null && y != null && x >= 0 && y >= 0 ->
                        Result(Mapped("screen.tap_point", buildJsonObject { put("x", x.toInt()); put("y", y.toInt()) }), null)
                    else -> Result(null, "要给 text（屏幕上的文字），或者同时给 x 和 y")
                }
            }
            "open_app" -> {
                val name = (args["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) return Result(null, "要给 name（应用名）")
                val pkg = findPackage(name) ?: return Result(null, "手机上找不到叫“$name”的应用")
                Result(Mapped("device.open_app", buildJsonObject { put("package", pkg) }), null)
            }
            // 通用入口：Claude 可以用 FDS 的任何工具（先用 fds_tools 查有哪些）
            "fds_call" -> {
                val id = (args["tool"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (id.isEmpty()) return Result(null, "要给 tool（FDS 工具 id，用 fds_tools 查）")
                val a = args["args"] as? JsonObject ?: buildJsonObject { }
                Result(Mapped(id, a), null)
            }
            else -> Result(null, "没有这个工具：$tool")
        }
    }

    /**
     * 应用名 → 包名。apps 是 (显示名, 包名)。
     * 顺序：包名完全一样 → 名字完全一样 → 名字包含它（取名字最短的那个）。
     */
    fun pickPackage(apps: List<Pair<String, String>>, name: String): String? {
        val n = name.trim()
        if (n.isEmpty()) return null
        apps.firstOrNull { it.second == n }?.let { return it.second }
        apps.firstOrNull { it.first.equals(n, ignoreCase = true) }?.let { return it.second }
        return apps.filter { it.first.contains(n, ignoreCase = true) }.minByOrNull { it.first.length }?.second
    }

    /** 这些工具每次都问（创始人定的：跑代码、读文档、改图、问别的 AI、root、删文件、下载）。 */
    val ALWAYS_ASK = setOf(
        "code.run", "code.exec", "code.phone", "doc.read", "image.edit", "ai_app.ask",
        "root.shell", "root.debloat", "fs.delete", "web.download", "store.search", "inbox.clear"
    )

    /**
     * 怎么问你：AUTO = 不弹窗（只读、低风险）；SESSION = 问一次，可选“这次连接里不再问”；EACH = 每次都问。
     */
    // Session grants always require a phone choice. Never use raw relay aliases as keys.
    internal fun sessionScope(m: Mapped, full: Boolean, low: Boolean, always: Boolean): String? {
        if (!full || !low || always) return null
        fun arg(k: String) = (m.args[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return when (m.toolId) {
            "gh.runs", "gh.diff" -> arg("repo")?.takeIf {
                it.matches(Regex("[A-Za-z0-9_-]+/[A-Za-z0-9_-][A-Za-z0-9_.-]*"))
            }
            "code.read", "code.write", "code.edit" -> {
                val parts = arg("path")?.split('/') ?: return null
                if (parts.size < 3 || parts.first() != "repos" ||
                    parts.any { it.isBlank() || it == "." || it == ".." ||
                        it.contains('\\') || it.contains(':') || it.any { c -> c.isISOControl() } } ||
                    !parts[1].matches(Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*"))) return null
                "repos/" + parts[1] + "/"
            }
            "screen.back", "screen.scroll" -> "屏幕导航"
            else -> null
        }
    }

    // Both screen readers are MEDIUM. A grant is per reader, never shared with taps or screenshots.
    internal fun screenScope(id: String, full: Boolean, readOnly: Boolean, medium: Boolean, never: Boolean): String? {
        if (!full || !readOnly || !medium || !never) return null
        return when (id) {
            "screen.read" -> "读取当前屏幕文字（切换应用后仍有效）"
            "screen.elements" -> "读取当前屏幕控件（切换应用后仍有效）"
            else -> null
        }
    }

    enum class Ask { AUTO, SESSION, EACH }

    // Only group an already eligible session scope. Keep reads separate from edits.
    internal fun grantGroup(tool: String): String = when (tool) {
        "code.write", "code.edit" -> "写入和修改文件"
        "gh.diff", "gh.runs" -> "查看改动和构建进度"
        "screen.back", "screen.scroll" -> "返回和滚动"
        "code.read" -> "读取文件"
        else -> tool
    }

    internal fun grantKey(epoch: Long, tool: String, scope: String?) =
        if (scope == null) tool else "$epoch:${grantGroup(tool)}:$scope"

    /** 你选了“总是允许这一类”的工具（存在手机上，重连、重启都还在；在“AI 连接”里可以收回）。 */
    const val KEY_ALWAYS = "relay_always"

    // No persistent authorizations. Unknown tools and aliases default to one approval per call.
    private val connectionReads = setOf("screen.read", "screen.elements")
    fun askMode(toolId: String, readOnly: Boolean, lowRisk: Boolean, needsApproval: Boolean, risky: Boolean): Ask = when {
        risky || needsApproval || !readOnly || !lowRisk -> Ask.EACH
        toolId in connectionReads -> Ask.SESSION
        else -> Ask.EACH
    }

    /** 中转站一次最多等手机 110 秒：会等很久的工具（如 gh.runs 的 wait_seconds）压到 80 秒内，多看几次就行。 */
    fun fitTimeout(m: Mapped): Mapped {
        if (m.toolId != "gh.runs") return m
        val w = (m.args["wait_seconds"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return m
        if (w <= 80) return m
        return Mapped(m.toolId, JsonObject(m.args + ("wait_seconds" to JsonPrimitive(80))))
    }

    /** 断线后等几秒再连：2、4、8……最多 60 秒。 */
    fun backoffSeconds(failures: Int): Long {
        val f = failures.coerceIn(0, 5)
        return minOf(60L, 2L shl f)
    }

    /** 只接受 wss:// 开头、路径是 /phone/密钥 的地址。返回 null 表示地址可以用。 */
    fun checkUrl(url: String): String? {
        val u = url.trim()
        if (u.contains("/phone-v2/")) {
            val parsed = try { java.net.URI(u) } catch (e: Exception) { return "V2 地址格式不对" }
            if (parsed.scheme != "wss" || parsed.host.isNullOrEmpty() || parsed.userInfo != null ||
                parsed.rawQuery != null || parsed.rawFragment != null ||
                !Regex("/phone-v2/[A-Za-z0-9_-]{16,64}").matches(parsed.rawPath.orEmpty()))
                return "V2 地址必须是 wss://域名/phone-v2/设备标识"
            return null
        }
        if (!u.startsWith("wss://")) return "地址要以 wss:// 开头"
        val path = u.removePrefix("wss://").substringAfter('/', "")
        if (!path.startsWith("phone/") || path.removePrefix("phone/").length < 16) return "地址最后要是 /phone/你的密钥（密钥至少 16 位）"
        return null
    }

    /** 公用入口（FDS 自己的中转站）。每台手机用自己随机生成的密钥，互相看不到。 */
    const val DEFAULT_HOST = "fds-relay.anan2007102199.workers.dev"

    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

    /** 生成 40 位随机密钥（只用字母数字，好复制）。 */
    fun newSecret(rnd: java.util.Random = java.security.SecureRandom()): String =
        String(CharArray(40) { ALPHABET[rnd.nextInt(ALPHABET.length)] })

    fun entryUrl(secret: String, host: String = DEFAULT_HOST) = "wss://$host/phone/$secret"

    fun isV2(url: String): Boolean = checkUrl(url) == null && url.contains("/phone-v2/")
    fun validDeviceToken(token: String): Boolean = Regex("[A-Za-z0-9_-]{43,128}").matches(token)
    // Bind stored credentials to the exact endpoint, never reuse on a different host.
    fun deviceTokenSlot(url: String): String = "relay_device_" +
        java.security.MessageDigest.getInstance("SHA-256").digest(url.trim().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** 手机地址 wss://域名/phone/密钥 → 给 AI 的地址 https://域名/mcp/密钥。地址不对返回 null。 */
    fun mcpUrl(phoneUrl: String): String? {
        if (checkUrl(phoneUrl) != null) return null
        if (isV2(phoneUrl)) return phoneUrl.trim().replaceFirst("wss://", "https://")
            .replaceFirst("/phone-v2/", "/mcp-v2/")
        val u = phoneUrl.trim().removePrefix("wss://")
        val host = u.substringBefore('/')
        val secret = u.substringAfter("phone/").trimEnd('/')
        if (host.isEmpty() || secret.isEmpty()) return null
        return "https://$host/mcp/$secret"
    }

    /** 给 AI 的结果不要太长。 */
    fun clip(s: String, max: Int = 8000): String = if (s.length <= max) s else s.take(max) + "…（后面省略了 " + (s.length - max) + " 字）"
}
