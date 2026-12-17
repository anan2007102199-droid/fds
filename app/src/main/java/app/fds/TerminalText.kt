package app.fds

import app.fds.core.tool.ToolResult

/** 1.9.190：终端里给人看的「怎么用」和「结果」。纯函数，有测试。 */
object TerminalText {
    private const val MAX = 200
    // 保险：万一描述里带了像密钥的串，终端里遮掉
    private val SECRET = Regex("(sk-[A-Za-z0-9_-]{8,}|hf_[A-Za-z0-9]{8,}|gh[pousr]_[A-Za-z0-9]{8,}|AIza[0-9A-Za-z_-]{20,})")

    fun mask(s: String): String = SECRET.replace(s) { it.value.take(4) + "…已遮挡" }

    fun how(describe: String): String {
        val one = mask(describe.replace('\n', ' ').trim())
        return if (one.length > MAX) one.take(MAX) + "…" else one.ifEmpty { "（无参数）" }
    }

    fun outcome(r: ToolResult): String = when (r) {
        is ToolResult.Success -> "成功"
        is ToolResult.Failure -> "没成功：" + how(r.message)
        is ToolResult.PendingApproval -> "等你批准"
        is ToolResult.Denied -> "你拒绝了"
    }
}
