package app.fds.relay

import kotlinx.serialization.json.*
import java.util.UUID

/** Explicit task ticket for the current websocket. Never persisted, never inferred from elapsed time. */
internal class DevTask private constructor(
    val title: String, val repo: String, val push: Boolean, val workflows: Set<String>, val epoch: Long
) {
    val id = UUID.randomUUID().toString()
    private var started: Long? = null
    private var pushed = false
    private val dispatched = mutableSetOf<String>()
    private var calls = 0

    val summary get() = buildString {
        append("授权一个开发任务？\n仓库：$repo · main\n可读取并传回仓库文件、写入和修改源码及工作流、查看差异和构建。\n")
        if (push) append("可推送一次全部改动（含已有改动和删除），可能公开代码并触发 CI。\n")
        if (workflows.isNotEmpty()) append("可在 main 分别运行一次（可能发布或产生费用）：\n" + workflows.joinToString("\n") + "\n")
        if (title.isNotBlank()) append("AI 声明的目标：$title\n")
        append("最多 30 分钟、100 次调用。结束、断线或在控制权限中关闭后失效。")
    }
    fun begin(now: Long) { check(started == null); started = now }
    fun live(now: Long, revision: Long): Boolean {
        val t = started ?: return false
        return epoch == revision && now - t in 0L until 1_800_000L
    }

    // Only the lease's serial request worker can reserve actions. Failed attempts consume their slot.
    fun reserve(tool: String, args: JsonObject, now: Long, revision: Long, low: Boolean, always: Boolean): Boolean {
        if (!live(now, revision) || calls >= 100) return false
        val allowed = when (tool) {
            "code.read", "code.write", "code.edit" -> low && !always &&
                RelayLogic.sessionScope(RelayLogic.Mapped(tool,args), true, low, always) == "repos/" + repo.substringAfter('/') + "/"
            "gh.runs", "gh.diff" -> low && !always && args.string("repo") == repo
            "gh.push" -> push && !pushed && always && args.string("repo") == repo &&
                args.keys.all { it in setOf("repo","message") }
            "gh.dispatch" -> always && args.string("repo") == repo && args.string("ref") == "main" &&
                args.keys == setOf("repo","workflow","ref") && args.string("workflow") in workflows &&
                args.string("workflow") !in dispatched
            else -> false
        }
        if (!allowed) return false
        if (tool == "gh.push") pushed = true
        if (tool == "gh.dispatch") dispatched.add(args.string("workflow")!!)
        calls++
        return true
    }

    companion object {
        const val ENABLE = "allow_dev_task_v1"
        const val GUIDE = "\n完全控制下可选一次开发任务授权：fds_call 工具 task.begin，args={title:简短目标,repo:完整owner/repo,push:布尔值,workflows:工作流文件名数组}。用户同意后，每次在 args 带 _task=返回的任务编号。仅此仓库 main，支持 file.read/write/edit、gh.diff/runs、可选一次 gh.push、每个列出的 gh.dispatch 一次（ref=main，无 inputs）。测试通过后才运行发布。完成或取消立即 task.end，args={_task:任务编号}。未启用时使用原流程，拒绝后停止。"
        private fun JsonObject.string(k: String) = (get(k) as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun parse(args: JsonObject, epoch: Long): DevTask? {
            if (args.keys - "title" != setOf("repo", "push", "workflows")) return null
            val title = if ("title" in args) args.string("title") ?: return null else ""
            if (title.length > 48 || title.any { !it.isLetterOrDigit() && it !in " -_./" }) return null
            val repo = args.string("repo") ?: return null
            if (repo.endsWith(".git") || !repo.matches(Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,99}"))) return null
            val push = (args["push"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
            val files = args["workflows"] as? JsonArray ?: return null
            if (files.size > 3) return null
            val names = files.map {
                val name = (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null
                if (!name.matches(Regex("[A-Za-z0-9_-]{1,64}[.]ya?ml"))) return null
                name
            }.toSet()
            if (names.size != files.size) return null
            return DevTask(title, repo, push, names, epoch)
        }
    }
}