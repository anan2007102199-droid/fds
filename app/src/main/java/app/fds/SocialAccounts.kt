package app.fds

import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 社交软件里登录的是谁的账号：用户的（me）还是 AI 自己的（ai）。原版和分身分开记。
 * 分身和原版在系统里是同一个包名，靠三件事分辨：
 *  1. Shizuku 可用时直接问系统前台是哪个用户（u0 = 原版，其它 = 分身），最准；
 *  2. AI 用 device.open_app 打开时记下开的是哪个；
 *  3. 都不知道（用户自己切过去的）：原版和分身归同一个人就照常，不一样就当成用户的。
 */
object SocialAccounts {
    const val KEY = "social_roles"
    const val ME = "me"
    const val AI = "ai"
    const val MAIN = 0
    const val TWIN = 1
    const val UNKNOWN = -1

    fun key(pkg: String, twin: Boolean) = if (twin) "$pkg#twin" else pkg

    fun roles(p: SharedPreferences): Map<String, String> = try {
        (Json.parseToJsonElement(p.getString(KEY, "{}") ?: "{}") as JsonObject)
            .mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: "" }.filterValues { it == ME || it == AI }
    } catch (e: Exception) { emptyMap() }

    @Synchronized
    fun setRole(p: SharedPreferences, pkg: String, twin: Boolean, role: String) {
        val m = roles(p).toMutableMap()
        m[key(pkg, twin)] = if (role == AI) AI else ME
        p.edit().putString(KEY, JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()).apply()
    }

    /** 纯逻辑：这一刻算谁的账号。null = 还没标记。legacyAi = 旧版“AI 自己的账号”里勾过（或整台手机是 AI 的）。 */
    fun decide(roles: Map<String, String>, legacyAi: Boolean, pkg: String, state: Int): String? {
        val a = roles[key(pkg, false)] ?: if (legacyAi) AI else null
        // 分身没单独标过，就跟原版一样
        val b = roles[key(pkg, true)] ?: a
        return when (state) {
            MAIN -> a
            TWIN -> b
            else -> if (a == b) a else ME
        }
    }

    fun effective(p: SharedPreferences, pkg: String): String? {
        val r = roles(p)
        val legacy = OwnAccounts.whole(p) || pkg in OwnAccounts.apps(p)
        val main = decide(r, legacy, pkg, MAIN)
        // 原版和分身归同一个人就不用分辨（不跑 Shizuku）
        if (main == decide(r, legacy, pkg, TWIN)) return main
        return decide(r, legacy, pkg, state(pkg))
    }

    fun label(state: Int) = when (state) { MAIN -> "原版"; TWIN -> "分身"; else -> "" }

    // ---------- 现在前台的是原版还是分身 ----------

    @Volatile private var launch: Triple<String, Boolean, Long>? = null
    @Volatile private var lastReal = ""
    private val session = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** AI 用 device.open_app 打开应用时调用。 */
    fun noteLaunch(pkg: String, twin: Boolean) {
        launch = Triple(pkg, twin, System.currentTimeMillis())
        session[pkg] = if (twin) TWIN else MAIN
        lastReal = pkg
    }

    private fun passing(pkg: String, self: String) =
        pkg == self || pkg == "com.android.systemui" || pkg.contains("inputmethod") || pkg.contains(".input") || pkg.contains("keyboard")

    /** 读屏服务看到前台换了应用。不是刚由 AI 打开的，就不知道是原版还是分身了。 */
    fun onWindow(self: String, pkg: String, now: Long = System.currentTimeMillis()) {
        if (pkg.isEmpty() || passing(pkg, self) || pkg == lastReal) return
        lastReal = pkg
        val l = launch
        session[pkg] = if (l != null && l.first == pkg && now - l.third < 10_000L) (if (l.second) TWIN else MAIN) else UNKNOWN
    }

    @Volatile private var shz: Triple<String, Int, Long>? = null

    /** 纯逻辑：从 dumpsys 的一行里读出前台应用属于哪个用户。 */
    fun parseTop(line: String, pkg: String): Int {
        val m = Regex(" u(\\d+) ([A-Za-z0-9_.]+)/").find(line) ?: return UNKNOWN
        if (m.groupValues[2] != pkg) return UNKNOWN
        return if (m.groupValues[1] == "0") MAIN else TWIN
    }

    private fun viaShizuku(pkg: String): Int {
        val ready = try {
            val c = app.fds.tools.screen.FdsAccessibilityService.instance
            c != null && app.fds.tools.shizuku.ShizukuShell.state(c) == app.fds.tools.shizuku.ShizukuState.READY
        } catch (e: Throwable) { false }
        if (!ready) return UNKNOWN
        val now = System.currentTimeMillis()
        shz?.let { if (it.first == pkg && now - it.third < 2000L) return it.second }
        val s = try {
            val (_, out) = app.fds.tools.shizuku.ShizukuShell.run("dumpsys activity activities | grep -m 1 -E 'topResumedActivity|mResumedActivity'")
            parseTop(out, pkg)
        } catch (e: Throwable) { UNKNOWN }
        shz = Triple(pkg, s, now)
        return s
    }

    fun state(pkg: String): Int {
        val s = viaShizuku(pkg)
        if (s != UNKNOWN) return s
        return session[pkg] ?: UNKNOWN
    }
}
