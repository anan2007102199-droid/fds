package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * 检查更新：去一个公开的 GitHub 仓库看最新的 Release。Release 的标签写成 v0.49.2 这样，
 * 里面放一个 .apk 文件。比本机版本新就提示更新，下载后直接弹系统安装界面。
 * 仓库名默认用 [DEFAULT_REPO]，也可以在 prefs 的 "update_repo" 里改（格式 用户名/仓库名）。
 */
object Updater {
    const val DEFAULT_REPO = "sicufds/fds-releases"

    /** 国内直连 GitHub 常常超时：直连失败后依次试这些镜像前缀（也可在 prefs 的 "update_mirrors" 里自己填，逗号分隔）。 */
    val DEFAULT_MIRRORS = listOf("https://ghfast.top/", "https://gh-proxy.com/")

    fun mirrors(c: Context): List<String> {
        val custom = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("update_mirrors", null)
            ?.split(',')?.map { it.trim() }?.filter { it.startsWith("https://") }
        return (if (custom.isNullOrEmpty()) DEFAULT_MIRRORS else custom).map { if (it.endsWith("/")) it else "$it/" }
    }

    /** 先直连，再依次走镜像。 */
    fun candidates(c: Context, url: String): List<String> = listOf(url) + mirrors(c).map { it + url }

    class Info(val version: String, val notes: String, val url: String)

    fun repo(c: Context): String =
        c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("update_repo", null)?.trim()?.ifEmpty { null } ?: DEFAULT_REPO

    fun localVersion(c: Context): String =
        try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "0" } catch (e: Exception) { "0" }

    private fun parts(v: String): List<Int> = Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    fun isNewer(remote: String, local: String): Boolean {
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** 有新版返回 Info，已是最新返回 null；网络或仓库有问题抛异常，message 是给用户看的。 */
    fun check(c: Context): Info? {
        // 桥接版/正式版：FDS 自身只能走签名配对更新（update/PairUpdater），旧入口关闭
        if (BuildConfig.FDS_WORKER_PRODUCTION) return null
        val api = "https://api.github.com/repos/" + repo(c) + "/releases/latest"
        var last: Exception? = null
        for (u in candidates(c, api)) {
            try {
                return checkOne(c, u)
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw IllegalStateException("连不上更新服务器（国内网络可能连不上 GitHub，已试过镜像）。可以稍后重试，或换 Wi-Fi/开代理。" + (last?.message?.let { "（$it）" } ?: ""))
    }

    private fun checkOne(c: Context, link: String): Info? {
        val conn = URL(link).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8_000; conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "FDS-Android")
            val code = conn.responseCode
            if (code == 404) throw IllegalStateException("没找到公开的发布仓库（" + repo(c) + "）或里面还没有发布。")
            if (code != 200) throw java.io.IOException("HTTP $code")
            val o = JSONObject(conn.inputStream.bufferedReader().readText())
            val tag = o.optString("tag_name")
            val assets = o.optJSONArray("assets")
            var url = ""
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); break }
            }
            UpdateStorage.validateVersion(tag.trimStart('v', 'V'))
            if (tag.isEmpty() || url.isEmpty()) throw IllegalStateException("最新发布里没有 apk 文件。")
            return if (isNewer(tag, localVersion(c))) Info(tag.trimStart('v', 'V'), o.optString("body"), url) else null
        } finally { conn.disconnect() }
    }

    class Progress(val version: String, val state: Int, val done: Long, val total: Long, val message: String = "") {
        val percent: Int get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
    }

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun apkFile(c: Context, version: String): File =
        File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: c.cacheDir, "FDS-${UpdateStorage.validateVersion(version)}.apk")

    /** 交给后台下载服务：通知栏有进度，断网自动续传，切页面或离开 App 都不受影响。 */
    fun startDownload(c: Context, info: Info) {
        if (BuildConfig.FDS_WORKER_PRODUCTION) return
        prefs(c).edit().putString("update_dl_ver", info.version).putString("update_dl_url", info.url)
            .putBoolean("update_dl_failed", false).apply()
        UpdateService.start(c)
    }

    /** 当前这次更新下载的进度；没有下载过（或已经装上了）返回 null。state：1 下载中，2 已下载好，3 失败。 */
    fun progress(c: Context): Progress? {
        if (BuildConfig.FDS_WORKER_PRODUCTION) { clearDownload(c); return null }   // 清掉旧的待安装状态
        val ver = prefs(c).getString("update_dl_ver", null) ?: return null
        if (runCatching { UpdateStorage.validateVersion(ver) }.isFailure || !isNewer(ver, localVersion(c))) { clearDownload(c); return null }
        val f = apkFile(c, ver)
        if (f.exists()) return Progress(ver, 2, f.length(), f.length())
        if (prefs(c).getBoolean("update_dl_failed", false)) return Progress(ver, 3, 0, 0, UpdateService.message)
        // 进程被系统杀掉过：下载服务没在跑，就从断点接着下
        if (!UpdateService.running) UpdateService.start(c)
        return Progress(ver, 1, UpdateService.done, UpdateService.total, UpdateService.message)
    }

    fun clearDownload(c: Context) {
        val ver = prefs(c).getString("update_dl_ver", null)
        if (ver != null) runCatching { File(apkFile(c, ver).path + ".part").delete() }
        prefs(c).edit().remove("update_dl_ver").remove("update_dl_url").remove("update_dl_failed").apply()
    }

    /** 带用户去系统里打开“允许 FDS 安装应用”。 */
    fun requestInstallPermission(c: Context) {
        c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private const val INSTALL_CHANNEL = "fds_install"

    private fun installNotice(c: Context, i: Intent, name: String) {
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel(INSTALL_CHANNEL, "新版本安装", android.app.NotificationManager.IMPORTANCE_HIGH))
        val tap = android.app.PendingIntent.getActivity(c, 7, i, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(4343, android.app.Notification.Builder(c, INSTALL_CHANNEL)
            .setContentTitle("FDS 新版本已就绪")
            .setContentText("点这里安装（" + name + "）")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build())
    }

    /** 弹系统安装界面。第一次需要先在系统里允许 FDS 安装应用，这时会先跳到设置页，返回 false。 */
    fun install(c: Context, f: File): Boolean {
        if (!f.exists()) return false
        // 桥接版/正式版：禁止经这个通用入口安装或替换两个 FDS 包（按安装包里的真实包名判断，读不出就拒绝）
        var target = f
        if (BuildConfig.FDS_WORKER_PRODUCTION) {
            // 先冻结到 app 私有副本，再对副本做包名检查并只交出副本：检查后原文件被换也影响不到
            val frozen = File(File(File(c.cacheDir, "updates"), "frozen").also { it.deleteRecursively(); it.mkdirs() }, "pkg.apk")
            try {
                UpdateStorage.checkSize(0, f.length())
                f.inputStream().use { input -> frozen.outputStream().use { UpdateStorage.copy(input, it, 0) } }
            } catch (e: Exception) { frozen.delete(); return false }
            val pkg = try { c.packageManager.getPackageArchiveInfo(frozen.path, 0)?.packageName } catch (e: Exception) { null }
            if (pkg == null || pkg == app.fds.update.PairRelease.HOST || pkg == app.fds.update.PairRelease.WORKER ||
                pkg.startsWith("app.fds.android")) { frozen.delete(); return false }
            target = frozen
        }
        if (!c.packageManager.canRequestPackageInstalls()) {
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(c, c.packageName + ".fileprovider", target)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        // 1.9.116：FDS 在后台时，系统（荣耀等）会悄悄拦下弹出的安装界面；同时发一条通知，点它也能装
        try { installNotice(c, i, f.name) } catch (e: Throwable) { }
        try { c.startActivity(i) } catch (e: Exception) { }
        return true
    }
}
