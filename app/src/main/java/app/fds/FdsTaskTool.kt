package app.fds

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * 1.9.129：把一件事交给 FDS 里的 AI 去做，和用户在行动页输入一样（同样的批准、拦截、备份），但不用点屏幕。
 * 给远程伙伴跑验收任务用：立刻返回任务号，之后用 fds.task_result 取结果和度量。
 * AI 正在做事时不接（也就是手机里的 AI 不能用它给自己派活）。
 */
object FdsTasks {
    val jobs = ConcurrentHashMap<String, JsonObject>()
}

class FdsTaskTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "fds.task", version = 1, name = "给 FDS 派一件事",
        description = "把一件事交给 FDS 里的 AI 去做，和用户在行动页输入一样，不用点屏幕。立刻返回 job，用 fds.task_result 取结果。AI 正在忙时会拒绝。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("task", buildJsonObject { put("type", "string"); put("maxLength", 4000) }) })
            put("required", buildJsonArray { add("task") })
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "给 FDS 派一件事：" + ((arguments["task"] as? JsonPrimitive)?.contentOrNull ?: "").take(100)

    override fun execute(arguments: JsonObject): JsonObject {
        val task = (arguments["task"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (task.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "task 不能为空")
        val app = appContext as? FdsApp ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "FDS 还没准备好")
        if (app.runner.running) throw ToolException(ErrorCodes.EXECUTION_FAILED, "AI 正在做另一件事，等它做完再派")
        val id = "t" + (System.currentTimeMillis() % 10_000_000)
        val t0 = System.currentTimeMillis()
        val events = java.util.Collections.synchronizedList(ArrayList<String>())
        FdsTasks.jobs[id] = buildJsonObject { put("status", "running"); put("task", task.take(200)) }
        val ok = app.runner.start(task, { line -> if (events.size < 400) events.add(line.take(300)) }) { answer ->
            FdsTasks.jobs[id] = buildJsonObject {
                put("status", "done")
                put("seconds", (System.currentTimeMillis() - t0) / 1000)
                put("answer", answer.take(4000))
                // 开头和结尾都要：走了哪条路在开头，结果在结尾
                put("events", buildJsonArray { synchronized(events) { (if (events.size <= 100) events else events.take(40) + listOf("……（省略 " + (events.size - 100) + " 条）……") + events.takeLast(60)).forEach { add(it) } } })
            }
        }
        if (!ok) { FdsTasks.jobs.remove(id); throw ToolException(ErrorCodes.EXECUTION_FAILED, "没能开始（AI 正忙或没配好）") }
        return buildJsonObject { put("job", id); put("status", "running"); put("next", "用 fds.task_result {job:\"$id\"} 取结果") }
    }
}

class FdsTaskResultTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "fds.task_result", version = 1, name = "取派出去的事的结果",
        description = "取 fds.task 派出去的事做得怎么样：结果、用时、过程。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("job", buildJsonObject { put("type", "string"); put("maxLength", 20) }) })
            put("required", buildJsonArray { add("job") })
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "看派出去的事的结果"

    override fun execute(arguments: JsonObject): JsonObject {
        val id = (arguments["job"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return FdsTasks.jobs[id] ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个任务号")
    }
}
