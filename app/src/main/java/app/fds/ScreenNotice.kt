package app.fds

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * 1.9.133：AI 读屏幕（文字、元素、截图）时在屏幕上提示一下。不提示就像被偷看。
 * 所有调用方（手机里的 AI、远程伙伴）都经过同一个入口，所以谁看都会提示。同一种提示 15 秒内只出一次。
 */
object ScreenNotice {
    private val LOOK = setOf("screen.read", "screen.elements", "screen.wait_for", "screen.wait_text", "notifications.read", "clipboard.read")
    private const val GAP_MS = 15_000L
    @Volatile private var lastText = 0L
    @Volatile private var lastImage = 0L

    /** 1.9.147：提示里写清谁、用了哪个工具（FdsCore 里设置）。 */
    @Volatile var label: (String) -> String = { it }
    @Volatile var who: () -> String = { "AI" }

    fun text(who: String, id: String, label: String): String = "FDS：" + who + " " + when {
        id == "screen.read_image" -> "正在截图看屏幕"
        id == "screen.wait_for" || id == "screen.wait_text" -> "正在等屏幕上出现文字"
        id == "screen.elements" -> "正在读屏幕上的按钮"
        id == "notifications.read" -> "正在读通知"
        id == "clipboard.read" -> "正在读剪贴板"
        else -> "正在读屏幕文字"
    } + "\n" + label

    fun onTool(c: Context, id: String) {
        val now = System.currentTimeMillis()
        val msg = try { text(who(), id, label(id)) } catch (e: Throwable) { "FDS：AI 正在读屏幕" }
        when {
            id == "screen.read_image" -> { if (now - lastImage < GAP_MS) return; lastImage = now; show(c, msg) }
            id in LOOK -> { if (now - lastText < GAP_MS) return; lastText = now; show(c, msg) }
        }
    }

    private fun show(c: Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            try { Toast.makeText(c.applicationContext, text, Toast.LENGTH_SHORT).show() } catch (e: Throwable) { }
        }
    }
}
