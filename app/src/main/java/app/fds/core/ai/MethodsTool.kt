package app.fds.core.ai

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 1.9.59：把方法库也做成工具。不管是 FDS 自己的 AI，还是通过连接接进来的别家 AI，
 * 动手前都可以拿到这类事的做法（FDS = 工具 + 教 AI 怎么用）。
 */
class MethodsTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "methods", version = 1, name = "查做法",
        description = "动手前先查这类事在 FDS 里怎么做：task 写要做的事，返回最相关的方法卡（步骤、怎么确认做对、常见坑，包括以前踩过的坑）。不写 task 列出全部方法卡。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("task", buildJsonObject { put("type", "string"); put("maxLength", 2000) }) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "查做法"

    override fun execute(arguments: JsonObject): JsonObject {
        val task = (arguments["task"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val prefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (task.isBlank()) return buildJsonObject {
            put("cards", buildJsonArray { Methods.BUILTIN.forEach { add(JsonPrimitive(it.title)) } })
            put("how", "带上 task 再调一次，拿到具体做法")
        }
        val (cards, text) = Methods.forTask(task, prefs)
        return buildJsonObject {
            if (cards.isEmpty()) put("note", "没有对应的方法卡：按常识做，改文件前先读、说做好前先验证")
            else put("methods", text.trim())
        }
    }
}
