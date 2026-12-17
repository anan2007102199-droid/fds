package app.fds

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.tools.screen.FdsAccessibilityService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit

/**
 * Asks the user "allow this action?" with a small dialog drawn OVER whatever app is open,
 * so the user can see and answer it even while the AI is working in another app.
 * Fail-closed: no overlay permission, no answer within a minute, or any error means "no".
 */
class OverlayApproval(context: Context) : Approver {
    private val appContext = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())

    override fun reset() = Unit

    override fun ask(toolId: String, summary: String): Boolean {
        if (socialBlocked(toolId, summary)) return false
        if (app.fds.core.policy.ToolConsent.fullControlMaySkip(toolId) && !app.fds.RemoteCaller.active) {
            val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            if (p.getBoolean("full_control", false) && app.fds.Tiers.current(p) == app.fds.Tiers.ALL) return true
        }
        return askEach("工具 " + toolId + "\n" + summary)
    }

    /** Claude 连接用：每一次都问，只有“允许 / 拒绝”，不给“本次不再问”和“总是允许”。 */
    fun askEach(summary: String): Boolean = askChoice(summary, false, alwaysOk = false) == CHOICE_ONCE

    fun askRelay(summary: String, offerGrant: Boolean): Int =
        when (askChoice(summary, offerGrant, relay = true, alwaysOk = false)) {
            CHOICE_ONCE -> 1
            CHOICE_TASK -> if (offerGrant) 2 else 0
            else -> 0
        }

    /** 在用户自己的社交账号里点“发送”这类按钮：直接拦。Claude 连接也用它。 */
    fun socialBlocked(toolId: String, summary: String): Boolean {
        val pkg = currentPackage()
        if (!SocialGuard.isSocial(pkg)) return false
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        return SocialGuard.blocks(toolId, summary, pkg, OwnAccounts.isOwn(p, pkg), SocialGuard.typedHere(pkg))
    }

    private fun currentPackage(): String? =
        FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
            ?.takeIf { it.isNotEmpty() }

    /** Blocks until the user answers. Must be called from a background thread. */
    private fun askChoice(summary: String, offerGrant: Boolean, relay: Boolean = false, alwaysOk: Boolean = true): Int {
        if (!Settings.canDrawOverlays(appContext)) return CHOICE_DENY
        if (Looper.myLooper() == Looper.getMainLooper()) return CHOICE_DENY
        val decision = CompletableFuture<Int>()
        val grantText = if (relay) GRANT_RELAY else if (alwaysOk) GRANT_TASK else GRANT_TASK_WS
        val alwaysText = if (!alwaysOk) "" else if (relay) ALWAYS_RELAY else ALWAYS_TAPS
        if (PromptBridge.overlaysHidden()) {
            val req = PromptBridge.Req("AI 请求执行动作", summary, emptyList(), offerGrant, decision, null, grantText, alwaysText)
            return PromptBridge.show(appContext, req, decision, 60, CHOICE_DENY)
        }
        val holder = AtomicReference<View?>(null)
        AssistantSignals.waiting?.invoke(true)
        ui.post {
            try {
                holder.set(show(summary, decision, offerGrant, grantText, alwaysText))
            } catch (e: Exception) {
                decision.complete(CHOICE_DENY)
            }
        }
        return try {
            val req = PromptBridge.Req("AI 请求执行动作", summary, emptyList(), offerGrant, decision, null, grantText, alwaysText)
            PromptBridge.awaitOverlay(appContext, decision, 60, CHOICE_DENY, { holder.get() }, req) {
                ui.post { holder.getAndSet(null)?.let { v -> try { wm().removeView(v) } catch (e: Exception) { } } }
            }
        } catch (e: Exception) {
            CHOICE_DENY
        } finally {
            AssistantSignals.waiting?.invoke(false)
            ui.post {
                val v = holder.get()
                if (v != null) {
                    try {
                        wm().removeView(v)
                    } catch (e: Exception) {
                        // already gone
                    }
                }
            }
        }
    }

    private fun wm(): WindowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private fun dp(v: Int): Int = (v * appContext.resources.displayMetrics.density).toInt()

    private fun show(summary: String, decision: CompletableFuture<Int>, offerGrant: Boolean, grantText: String, alwaysText: String): View {
        val title = TextView(appContext)
        title.text = "AI 请求执行动作"
        title.setTextColor(ViewLook.text())
        title.textSize = 16f

        val body = TextView(appContext)
        body.text = summary
        body.setTextColor(ViewLook.text())
        body.textSize = 15f
        body.setPadding(0, dp(8), 0, dp(8))

        val deny = ViewLook.button(appContext)
        deny.text = "拒绝"
        deny.setOnClickListener { decision.complete(CHOICE_DENY) }
        val allow = ViewLook.button(appContext, true)
        allow.text = if (offerGrant) grantText else "允许"
        allow.setOnClickListener { decision.complete(if (offerGrant) CHOICE_TASK else CHOICE_ONCE) }

        val row = LinearLayout(appContext)
        if (offerGrant) {
            row.orientation = LinearLayout.VERTICAL
            row.addView(allow)
            if (alwaysText.isNotEmpty()) {
                val always = ViewLook.button(appContext)
                always.text = alwaysText
                always.setOnClickListener { decision.complete(CHOICE_ALWAYS) }
                row.addView(always)
            }
            val once = ViewLook.button(appContext)
            once.text = "只允许这一次"
            once.setOnClickListener { decision.complete(CHOICE_ONCE) }
            if (alwaysText.isEmpty()) row.addView(once)
            row.addView(deny)
        } else {
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.END
            row.addView(deny)
            row.addView(allow)
        }

        val box = LinearLayout(appContext)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(16), dp(20), dp(8))
        box.background = GradientDrawable().apply {
            setColor(ViewLook.panel()); setStroke(2, ViewLook.stroke())
            cornerRadius = dp(16).toFloat()
        }
        box.addView(title)
        box.addView(MaxHeightScrollView(appContext, (appContext.resources.displayMetrics.heightPixels * 0.4).toInt()).also { it.addView(body) })
        box.addView(row)

        // Not focusable: the app underneath stays the "active window" for screen reading.
        val lp = WindowManager.LayoutParams(
            (appContext.resources.displayMetrics.widthPixels * 0.88).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.CENTER
        wm().addView(box, lp)
        return box
    }
}

private const val CHOICE_DENY = 0
private const val CHOICE_ONCE = 1
private const val CHOICE_TASK = 2
private const val CHOICE_ALWAYS = 3

const val GRANT_TASK = "允许（本次任务里不再问）"
const val GRANT_TASK_WS = "允许（本次任务里这一类不再问）"

const val ALWAYS_TAPS = ""
const val GRANT_RELAY = "允许（这次连接里同一工具不再问）"
const val ALWAYS_RELAY = ""
