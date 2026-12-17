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

    /** Set when the user allowed taps for the rest of this task (any app that is not protected). */
    @Volatile
    private var taskGranted = false

    /** 1.8.18：这次任务里你选了“不再问”的工作区工具（只在 FDS 自己的工作区里动，碰不到手机文件）。任务结束就失效。 */
    private val grantedTools = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override fun reset() {
        taskGranted = false
        grantedTools.clear()
    }

    /** 「完全控制」档：日常动作不再弹窗。这几类、含风险词的、需要你自己输入的，仍然问。 */
    private fun fullControlSkips(toolId: String, summary: String): Boolean {
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!p.getBoolean("full_control", false) || app.fds.Tiers.current(p) != app.fds.Tiers.ALL) return false
        if (toolId == "root.shell" || toolId == "root.debloat" || toolId == "fs.delete" || toolId == "web.download" || toolId == "store.search") return false
        // 1.9.85：把你的文件传到网上（上传给网上工具、发给别的 AI 看图）仍然问：这是恶意指令最想让 AI 做的事
        if (toolId == "web.call" && summary.contains("上传")) return false
        return !isRisky(summary)
    }

    /** 1.9.87：完全控制有没有打开（连接里用它决定走不走置信度闸门） */
    fun fullControlOn(): Boolean = try {
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        p.getBoolean("full_control", false) && app.fds.Tiers.current(p) == app.fds.Tiers.ALL
    } catch (e: Throwable) { false }

    /** 1.9.85：给「Claude 连接」用——开了完全控制，连接里的日常动作也不再一个个弹窗。 */
    fun fullControlAllows(toolId: String, summary: String): Boolean = try { fullControlSkips(toolId, summary) } catch (e: Throwable) { false }

    override fun ask(toolId: String, summary: String): Boolean {
        val isTap = toolId == "screen.tap" || toolId == "screen.tap_point" || toolId == "screen.tap_keys" || toolId == "screen.long_press" || toolId == "screen.swipe"
        val outing: Set<String>? = null
        // 用户自己的社交账号：发送、点赞、关注……一律由用户自己按（任何“允许”都绕不过）
        if (socialBlocked(toolId, summary)) return false
        // AI 自己的账号：在这些应用里它以自己的身份活动，不用你按；互动（点赞、评论、发送……）每天有上限，每一次都记下来。
        // 出门玩时还要在你允许它去的应用里。含“支付、删除”这类字样的照常问你。
        if (isTap && !riskyWords(summary)) {
            val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            val pkg = currentPackage()
            if (pkg != null && app.fds.OwnAccounts.isOwn(p, pkg) && (outing == null || pkg in outing)) {
                return if (app.fds.SocialWords.social(summary)) app.fds.OwnAccounts.use(p, pkg, summary) else true
            }
        }
        if (fullControlSkips(toolId, summary)) return true
        if (outing != null) {
            // AI 出门时：只在你选的应用里自动点/滑；打开应用、读屏照常；其余一律不做，也不弹窗打扰。
            if (toolId == "device.open_app" || toolId == "screen.back" || toolId == "screen.scroll") return true
            // 只看不互动：点“发送/点赞/关注/投币……”这类按钮一律不做
            if (isTap && app.fds.SocialWords.social(summary)) return false
            return isTap && !isRisky(summary) && currentPackage()?.let { it in outing } == true
        }
        // 你点过“允许”之后：点、长按、滑动都不再问（包括 AI 只能按位置点的地方，比如计算器按键）；
        // 带“付款、删除”这类字样的照常问；银行支付类应用本来就碰不了。
        if (isTap && !riskyWords(summary)) {
            val trust = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
                .getBoolean("trust_taps", false)
            if (trust || taskGranted) return true
        }
        val wsGrant = toolId in WS_GRANTABLE
        if (wsGrant && toolId in grantedTools && !isRisky(summary)) return true
        // 1.9.28：专注台里跑代码只问一次——同意过一次，之后专注台的每一轮（主力、检查员…）都不再问，直到清空台面或重启 FDS。
        // 只管在隔离环境里跑、碰不到手机文件的那几种；删文件照样每次问。
        val benchOnce = BenchGrant.active && toolId in BenchGrant.ONCE
        if (benchOnce && toolId in BenchGrant.granted) return true
        val choice = askChoice(summary, isTap || wsGrant, alwaysOk = !wsGrant)
        if (isTap && choice != CHOICE_DENY) taskGranted = true
        if (wsGrant && (choice == CHOICE_TASK || choice == CHOICE_ALWAYS)) grantedTools.add(toolId)
        if (benchOnce && choice != CHOICE_DENY) BenchGrant.granted.add(toolId)
        if (choice == CHOICE_ALWAYS && isTap) {
            appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
                .edit().putBoolean("trust_taps", true).apply()
        }
        return choice != CHOICE_DENY
    }

    /** Claude 连接用：每一次都问，只有“允许 / 拒绝”，不给“本次不再问”和“总是允许”。 */
    fun askEach(summary: String): Boolean = askChoice(summary, false) != CHOICE_DENY

    /** Claude 连接用：0 拒绝，1 只这一次，2 这次连接里同类不再问，3 以后同类都不问（存下来）。 */
    fun askRelay(summary: String, offerGrant: Boolean): Int = when (askChoice(summary, offerGrant, relay = true)) {
        CHOICE_DENY -> 0
        CHOICE_ONCE -> 1
        CHOICE_TASK -> 2
        else -> 3
    }

    fun risky(summary: String): Boolean = isRisky(summary)

    /** 在用户自己的社交账号里点“发送”这类按钮：直接拦。Claude 连接也用它。 */
    fun socialBlocked(toolId: String, summary: String): Boolean {
        val pkg = currentPackage()
        if (!SocialGuard.isSocial(pkg)) return false
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        return SocialGuard.blocks(toolId, summary, pkg, OwnAccounts.isOwn(p, pkg), SocialGuard.typedHere(pkg))
    }

    /** Taps on these (payment, deletion...) or on an unlabelled spot are always asked, even after "always allow". */
    private fun isRisky(summary: String): Boolean {
        val s = summary.lowercase()
        return s.contains("屏幕位置") || RISKY_WORDS.any { s.contains(it) }
    }

    private fun riskyWords(summary: String): Boolean {
        val s = summary.lowercase()
        return RISKY_WORDS.any { s.contains(it) }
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

/** 1.9.28：专注台里「只问一次」的工具。 */
object BenchGrant {
    /** 当前任务是不是专注台的（AgentRunner 开始任务时设）。 */
    @Volatile var active = false
    val ONCE = setOf("code.exec", "code.run", "doc.read", "image.edit")
    val granted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
}

/** 可以勾“本次任务不再问”的：只在 FDS 工作区里动的。删文件、Root、下载、手机脚本、问别的 AI 仍然每次问。 */
// 1.9.203 护栏整理（用户定的第 3 类）：这些每个任务只问一次，点「这次都允许」后本任务不再问。
// 删文件（code.rm）、写回手机、Root、装新版等第 1、2 类仍然每次问；带「付款、删除」字样的也每次问。
val WS_GRANTABLE = setOf("code.run", "code.exec", "code.phone", "doc.read", "image.edit", "image.gen", "vision.look", "vision.detect",
    "web.call", "web.download", "web.ask_ai", "ai_app.ask", "store.search", "calendar.query", "contacts.find", "clipboard.read")
const val ALWAYS_TAPS = "总是允许点击和滑动（带付款、删除字样的仍会问）"
const val GRANT_RELAY = "允许（这次连接里不再问）"
const val ALWAYS_RELAY = "总是允许这一类（以后连上也不问，可在 AI 连接里收回）"

private val RISKY_WORDS = listOf(
    "支付", "付款", "转账", "红包", "收款", "汇款", "提现", "购买", "下单", "充值", "删除", "清除", "清空", "卸载",
    "格式化", "恢复出厂", "注销", "退出登录", "授权登录",
    "pay", "transfer", "purchase", "buy now", "delete", "uninstall", "factory reset", "erase"
)
