package app.fds

import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.tools.screen.FdsAccessibilityService

/** 启动应用：有“应用分身”时可以指定原版或分身；弹出“打开哪个”窗口时把窗口文字交给 AI，由 AI 自己选。 */
object AppLaunch {
    private fun instances(c: Context, pkg: String): List<android.content.pm.LauncherActivityInfo> = try {
        val la = c.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
        la.profiles.flatMap { u -> la.getActivityList(pkg, u) }
    } catch (e: Exception) {
        emptyList()
    }

    /** 这个应用有没有分身。 */
    fun hasTwin(c: Context, pkg: String): Boolean = instances(c, pkg).size > 1

    /** 直接指定“原版”或“分身”启动，系统就不会再弹“打开哪个”。 */
    fun launch(c: Context, pkg: String, twin: Boolean): Boolean {
        val list = instances(c, pkg)
        if (list.size > 1) {
            try {
                val pick = if (twin) list.last() else list.first()
                (c.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps)
                    .startMainActivity(pick.componentName, pick.user, null, null)
                return true
            } catch (e: Exception) {
            }
        }
        val intent = c.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { c.startActivity(intent); true } catch (e: Exception) { false }
    }

    private fun collectTexts(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (n == null || depth > 20 || out.size > 80) return
        if (!(n.text ?: n.contentDescription).isNullOrBlank()) out.add(n)
        for (i in 0 until n.childCount) collectTexts(n.getChild(i), out, depth + 1)
    }

    /** 当前窗口里看得见的文字（最多 20 条），给 AI 看。 */
    fun windowTexts(service: FdsAccessibilityService): String {
        val root = service.rootInActiveWindow ?: return ""
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectTexts(root, nodes)
        return nodes.filter { it.isVisibleToUser && !it.isPassword }
            .map { (it.text ?: it.contentDescription).toString().trim() }
            .filter { it.isNotEmpty() }.take(20).joinToString(" | ")
    }

    /** 启动后等一会儿（约 2.5 秒）。应用到了前台返回 null；没到前台就返回窗口文字，由 AI 看着屏幕自己选。 */
    fun awaitApp(c: Context, pkg: String): String? {
        val service = FdsAccessibilityService.instance ?: return null
        for (t in 0 until 6) {
            Thread.sleep(400)
            if (service.rootInActiveWindow?.packageName?.toString() == pkg) return null
        }
        val texts = windowTexts(service)
        return if (texts.isEmpty()) null else texts
    }
}
