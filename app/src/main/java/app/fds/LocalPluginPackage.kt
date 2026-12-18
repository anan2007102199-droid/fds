package app.fds

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal object LocalPluginPackage {
    const val VERSION = "1.0.1"
    const val CODE = 2L
    const val SIZE_LIMIT = 128L * 1024 * 1024
    const val HASH = "d71a2e5845bf93c970033532b21ddd53de72b7eab3f4832ada89e2d2d20a2c3f"
    private const val URL_APK = "https://github.com/sicufds/fds-releases/releases/download/llm-1.0.1/FDS-LLM-1.0.1.apk"

    fun digest(file: File): String {
        require(file.length() in 1..SIZE_LIMIT) { "插件大小异常" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val n = input.read(bytes)
                if (n < 0) break
                digest.update(bytes, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verify(context: Context, file: File) {
        require(digest(file) == HASH) { "文件与官方插件不一致，请重新下载。" }
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val p = requireNotNull(pm.getPackageArchiveInfo(file.path, flags)) { "无法读取 APK" }
        val signed = requireNotNull(p.signingInfo?.apkContentsSigners?.singleOrNull())
        require(p.packageName == app.fds.local.LocalLlm.PKG && p.longVersionCode == CODE &&
            p.versionName == VERSION && signed == pm.getPackageInfo(context.packageName, flags)
                .signingInfo?.apkContentsSigners?.singleOrNull()) { "插件身份或签名不匹配" }
        val old = try { pm.getPackageInfo(p.packageName, 0) } catch (_: PackageManager.NameNotFoundException) { null }
        require(old == null || old.longVersionCode <= CODE) { "已安装更高版本，禁止降级" }
    }

    fun prepare(context: Context, uri: Uri?, progress: (Long) -> Unit): File {
        val file = File.createTempFile("fds-llm-", ".apk", context.cacheDir)
        try {
            fun copy(input: InputStream) {
                input.use { stream ->
                    file.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        var size = 0L
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            size += n
                            require(size <= SIZE_LIMIT) { "插件超过 128 MB" }
                            out.write(buffer, 0, n)
                            progress(size)
                        }
                    }
                }
            }
            if (uri != null) {
                require(uri.scheme == "content") { "请使用系统文件选择器" }
                copy(requireNotNull(context.contentResolver.openInputStream(uri)))
            } else {
                val conn = URL(URL_APK).openConnection() as HttpsURLConnection
                try {
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    conn.instanceFollowRedirects = true
                    check(conn.responseCode == 200) { "下载失败，可导入已下载的官方 APK" }
                    copy(conn.inputStream)
                } finally { conn.disconnect() }
            }
            verify(context, file)
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }
}
