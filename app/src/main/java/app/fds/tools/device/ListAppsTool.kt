package app.fds.tools.device

import android.content.Context
import android.content.Intent
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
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
 * device.list_apps: lists the apps that have a launcher icon (name + package name), optionally filtered by a keyword.
 * Read-only. It returns nothing beyond what the user sees on their home screen.
 */
class ListAppsTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "device.list_apps",
        version = 1,
        name = "查看已安装应用",
        description = "列出手机上有桌面图标的应用（应用名和包名）。可用 query 按名字或包名关键词筛选。打开应用前先用它查准确的包名，不要猜。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 60)
                })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 5_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String {
        val q = queryOf(arguments)
        return if (q.isEmpty()) "查看已安装应用" else "查找应用：$q"
    }

    @Suppress("DEPRECATION")
    override fun execute(arguments: JsonObject): JsonObject {
        val terms = expandTerms(queryOf(arguments))
        val pm = appContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != appContext.packageName }
            .filter { !app.fds.tools.screen.ScreenPrivacy.isProtected(it.first) }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        val matched = if (terms.isEmpty()) apps else apps.filter { a ->
            terms.any { a.second.lowercase().contains(it) || a.first.lowercase().contains(it) }
        }
        // Nothing matched: show everything so the AI can pick by meaning instead of guessing.
        val noMatch = terms.isNotEmpty() && matched.isEmpty()
        val pool = if (noMatch) apps else matched
        val shown = pool.take(MAX_APPS)
        return buildJsonObject {
            if (noMatch) put("no_match_showing_all_apps", true)
            put("total", pool.size)
            put("shown", shown.size)
            put("apps", buildJsonArray {
                for ((pkg, label) in shown) {
                    add(buildJsonObject {
                        put("label", label)
                        put("package", pkg)
                    })
                }
            })
        }
    }

    private fun queryOf(arguments: JsonObject): String =
        ((arguments["query"] as? JsonPrimitive)?.contentOrNull ?: "").trim()

    /** Several words may be given (space or comma separated); common Chinese/English synonyms are added. */
    private fun expandTerms(query: String): List<String> {
        val words = query.lowercase().split(Regex("[\\s,，、|]+")).filter { it.isNotEmpty() }
        val out = LinkedHashSet<String>(words)
        for (w in words) {
            for (group in SYNONYMS) {
                if (group.any { it.contains(w) || w.contains(it) }) out.addAll(group)
            }
        }
        return out.toList()
    }

    private companion object {
        const val MAX_APPS = 80
        val SYNONYMS = listOf(
            listOf("时钟", "闹钟", "世界时间", "时间", "clock", "deskclock"),
            listOf("相机", "拍照", "camera"),
            listOf("设置", "settings"),
            listOf("日历", "calendar"),
            listOf("计算器", "calculator"),
            listOf("录音", "录音机", "recorder"),
            listOf("相册", "图库", "照片", "gallery", "photos"),
            listOf("浏览器", "browser", "chrome"),
            listOf("应用市场", "应用商店", "商店", "market", "store"),
            listOf("短信", "信息", "messages", "mms"),
            listOf("电话", "拨号", "phone", "dialer"),
            listOf("文件", "文件管理", "files"),
            listOf("天气", "weather"),
            listOf("音乐", "music")
        )
    }
}
