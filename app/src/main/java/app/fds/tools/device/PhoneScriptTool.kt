package app.fds.tools.device

import android.content.Context
import app.fds.core.ai.ScriptCapable
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 手机脚本：AI 写一小段 Python，一次交给 FDS 执行很多步屏幕操作（打开应用、点文字、等文字出现、读屏幕）。
 * 脚本里每个 fds.* 调用都走 FDS 原有的屏幕工具，权限、确认、敏感页拦截一律照旧；
 * 这个工具本身每次运行前都要用户确认，并且由任务循环（AgentLoop）直接运行，不经过协调器的锁。
 */
class PhoneScriptTool(private val context: Context) : Tool, ScriptCapable {
    override val descriptor = ToolDescriptor(
        id = "code.phone", version = 1, name = "手机脚本",
        description = "写一小段 Python，一次执行多步手机操作，省得每点一下都来回问一次。适合：连续点击、翻页、等页面加载、读屏幕判断后再点。" +
            "脚本里先 import fds，可用：fds.open_app(包名)、fds.read()（返回 texts/tappable 等）、fds.elements()、fds.tap(text=文字 或 element=编号, index=第几个)、" +
            "fds.type_text(文字)、fds.scroll('down'或'up')、fds.back()、fds.wait_for(appears=文字, gone=文字, timeout=秒)、fds.sleep(秒)、fds.say(给用户看的进度)。" +
            "文件：fds.find(query, ext)、fds.import_file(手机路径)、fds.export_file('files/结果.xlsx', 手机路径)，脚本里可以直接用 openpyxl、pypdf、PIL。也可以 fds.call('screen.xxx', 参数=值) 调用别的 screen.* 工具。出错会抛 fds.FdsError，停在那一行并告诉你原因；用 try/except 可以自己处理。" +
            "更多：fds.swipe(x1,y1,x2,y2)、fds.long_press(text=…)、fds.ocr() 识别屏幕文字（游戏和图片界面用）、fds.tap_point(n=…)、fds.clipboard_get()/clipboard_set(文字)、fds.notifications()、fds.web_search(词)、fds.web_fetch(网址)、fds.ask(问题, 选项列表) 弹窗问用户。" +
            "写好的好脚本可以 code.write 存进工作区，下次用 code.phone 的 path 直接运行，不用重写。不要写死等待：用 wait_for 等页面出现。一个脚本最多执行 150 次操作、总共 4 分钟。" +
            "不能输入密码、不能付款发送：这些规则对脚本一样有效，遇到要用户亲自点的步骤，脚本先 fds.say 说明再结束。" +
            "每次运行前都会请用户确认，purpose 要用一句人话说清楚这段脚本要做什么。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("purpose", buildJsonObject { put("type", "string"); put("maxLength", 80) })
                put("code", buildJsonObject { put("type", "string"); put("maxLength", MAX_CODE) })
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 80) })
            })
            put("required", buildJsonArray { add("purpose") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH, requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS, timeoutMs = 130_000, readOnly = false
    )

    /** 脚本内容：直接给的 code；没有就读工作区里 path 指的脚本文件。 */
    override fun resolveCode(arguments: JsonObject): String {
        val code = (arguments["code"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (code.isNotBlank()) return code
        val path = (arguments["path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (path.isEmpty()) return ""
        return try {
            val f = CodeWorkspace.resolve(context, path)
            if (f.isFile && f.length() <= MAX_CODE) f.readText() else ""
        } catch (e: Exception) { "" }
    }

    override fun describeAction(arguments: JsonObject): String {
        val purpose = (arguments["purpose"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val code = resolveCode(arguments).trim()
        return "运行手机脚本：" + purpose + "。脚本里的每一步操作仍按原来的规则执行，你随时可以点“停止任务”。\n脚本内容：\n" + code.take(1200) +
            (if (code.length > 1200) "\n……（还有 " + (code.length - 1200) + " 字）" else "")
    }

    /** 不能经协调器运行（会和脚本里的工具调用互相等锁）；只由任务循环通过 ScriptCapable 运行。 */
    override fun execute(arguments: JsonObject): JsonObject =
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "手机脚本只能在任务里运行")

    override fun runScript(arguments: JsonObject, callTool: (String, JsonObject) -> String, isCancelled: () -> Boolean): JsonObject {
        val code = resolveCode(arguments)
        val f = File(CodeWorkspace.root(context), "_phone_script.py")
        f.writeText(code)
        var calls = 0
        val startMs = System.currentTimeMillis()
        val j = PySandbox.run(context, CodeWorkspace.root(context).path, "_phone_script.py", TOTAL_MS, { tool, argText ->
            if (tool == "__say") {
                callTool("__say", try { kotlinx.serialization.json.Json.parseToJsonElement(argText) as? JsonObject ?: JsonObject(emptyMap()) } catch (e: Exception) { JsonObject(emptyMap()) })
            } else if (!allowed(tool)) {
                buildJsonObject { put("ok", false); put("message", "脚本里不能用这个工具：" + tool + "（能用的：屏幕操作、打开应用、找文件、文件进出工作区）") }.toString()
            } else if (++calls > MAX_CALLS) {
                buildJsonObject { put("ok", false); put("message", "这个脚本已经执行了 " + MAX_CALLS + " 次操作，达到上限，先停下来") }.toString()
            } else {
                val parsed = try { kotlinx.serialization.json.Json.parseToJsonElement(argText) as? JsonObject } catch (e: Exception) { null }
                if (parsed == null) buildJsonObject { put("ok", false); put("message", "参数格式不对") }.toString() else callTool(tool, parsed)
            }
        }, isCancelled)
        return buildJsonObject {
            put("ok", j.optBoolean("ok"))
            put("steps", calls)
            put("seconds", (System.currentTimeMillis() - startMs) / 1000)
            for (k in listOf("output", "error", "where", "source_line")) {
                val v = j.optString(k, "")
                if (v.isNotEmpty()) put(k, v.take(3000))
            }
        }
    }

    companion object {
        /** 脚本里能调用的工具：屏幕、打开应用、找文件、文件进出工作区。想放开更多，在这里加（每个工具原有的用户确认仍然有效）。 */
        private val EXTRA_ALLOWED = setOf(
            "device.open_app", "device.list_apps", "fs.search", "fs.list", "ws.import", "ws.export",
            "clipboard.read", "clipboard.write", "notifications.read", "web.fetch", "web.search", "user.ask"
        )

        fun allowed(tool: String): Boolean = tool.startsWith("screen.") || tool in EXTRA_ALLOWED

        const val MAX_CODE = 6000
        const val MAX_CALLS = 150
        const val TOTAL_MS = 240_000L
    }
}
