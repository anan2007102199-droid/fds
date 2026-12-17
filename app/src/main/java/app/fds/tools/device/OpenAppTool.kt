package app.fds.tools.device

import android.content.Context
import android.content.Intent
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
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

/**
 * device.open_app: asks Android to launch an installed app by package name.
 *
 * Important: a successful result means "the launch request was sent", not "the app is
 * on screen". Android can silently block launches from the background.
 */
class OpenAppTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "device.open_app",
        version = 1,
        name = "打开应用",
        description = "按包名启动手机上已安装的应用。有“应用分身”的应用默认打开原版；用户说要开分身时传 twin=true。如果结果里 needs_choice 为 true，说明弹出了选择窗口：看 window_texts，用点击工具自己选（选“仅此一次”），拿不准用 ask_user 问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("package", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 255)
                })
                put("twin", buildJsonObject { put("type", "boolean") })
            })
            put("required", buildJsonArray { add("package") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 9_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "打开应用：" + packageOf(arguments)

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = packageOf(arguments)
        if (!isValidPackageName(pkg)) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "invalid package name")
        }
        if (pkg == appContext.packageName) {
            // 1.9.110：以前直接报错，AI 只好回桌面一屏屏找 FDS；现在直接切回 FDS，并告诉它用 fds.open 直达某一页
            app.fds.FdsNav.open(appContext, "act")
            return buildJsonObject {
                put("launch_requested", true)
                put("package", pkg)
                put("hint", "已切回 FDS。要到 FDS 的某一页（能力测试、钱包、自检…）用 fds.open 一步直达，不用点底栏。")
            }
        }
        if (!app.fds.tools.screen.ScreenPrivacy.requestIfNeeded(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "the user does not allow the AI to use this app (whitelist by default). Do not try to work around it; tell the user: 这个应用不在白名单里，要让 AI 用它，请在 FDS「我的 → 右上角齿轮「设置」→ 应用黑白名单」里把它加进白名单。")
        }
        if (appContext.packageManager.getLaunchIntentForPackage(pkg) == null) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "app is not installed or cannot be launched")
        }
        val twin = (arguments["twin"] as? JsonPrimitive)?.contentOrNull == "true"
        if (!app.fds.AppLaunch.launch(appContext, pkg, twin)) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the launch request")
        }
        app.fds.SocialAccounts.noteLaunch(pkg, twin)
        val choice = try { app.fds.AppLaunch.awaitApp(appContext, pkg) } catch (e: Exception) { null }
        val service = app.fds.tools.screen.FdsAccessibilityService.instance
        return buildJsonObject {
            if (choice != null) {
                put("needs_choice", true)
                put("window_texts", choice)
            }
            put("launch_requested", true)
            put("package", pkg)
            if (app.fds.AppLaunch.hasTwin(appContext, pkg)) put("instance", if (twin) "分身" else "原版")
            if (app.fds.SocialGuard.isSocial(pkg)) {
                val prefs = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
                put("account", when (app.fds.SocialAccounts.effective(prefs, pkg)) {
                    app.fds.SocialAccounts.AI -> "这里登录的是你自己的账号：可以自己发，每天有上限"
                    app.fds.SocialAccounts.ME -> "这里登录的是用户的账号：发送类按钮由用户自己按"
                    else -> "还没标记这里是谁的账号，先当成用户的；合适时用 user.ask 问用户一次，再用 social.mark 记下"
                })
            }
            // 读屏服务开着：看一眼是不是真的打开了，首屏有哪些字（AI 不用再专门读一遍）
            if (service != null && choice == null) app.fds.tools.screen.ScreenChange.glance(service, pkg, this)
            else put("verified", false)
            // 1.9.110：开屏广告、更新提示这类弹窗当场关掉（只点白名单按钮，协议/权限/付款类不碰）
            if (service != null && choice == null) app.fds.tools.screen.PopupGuard.dismiss(service)?.let {
                put("popup_closed", "先替你关掉了弹窗（点了「" + it + "」），屏幕可能变了，要点东西前先 screen.read")
            }
        }
    }

    private fun packageOf(arguments: JsonObject): String =
        (arguments["package"] as? JsonPrimitive)?.contentOrNull ?: ""
}
