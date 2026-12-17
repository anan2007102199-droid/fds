package app.fds

/**
 * 1.9.192：这次工具调用是不是外部 AI（经中转/MCP）发来的。
 * 以前按「手机里的 AI 在不在跑」来猜：你和手机里的 AI 聊天时，外部 AI 用的工具会被记成手机里的 AI 做的。
 * 现在由中转入口在提交时标记（同一线程），不再猜。
 */
object RemoteCaller {
    private val flag = ThreadLocal<Boolean>()
    val active: Boolean get() = flag.get() == true
    /** 1.9.203：把提交线程上的标记带到工作线程（协调器的线程池）。 */
    fun <T> carry(remote: Boolean, block: () -> T): T {
        val old = flag.get()
        if (remote) flag.set(true) else flag.remove()
        try { return block() } finally {
            if (old == null) flag.remove() else flag.set(old)
        }
    }

    fun <T> run(block: () -> T): T = carry(true, block)
}
