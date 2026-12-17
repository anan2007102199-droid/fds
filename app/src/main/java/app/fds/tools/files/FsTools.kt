package app.fds.tools.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 文件权限的唯一入口。三档：关闭 / 部分文件夹 / 所有文件。
 * 护栏：只碰手机共享存储（/sdcard），不碰别的应用的数据；删除只是移进 FDS 回收站（30 天内可恢复）。
 */
object FsGuard {
    val FOLDERS = listOf("Download", "Documents", "Pictures", "DCIM", "Movies", "Music")
    private const val MAX_COPY_BYTES = 300L * 1024 * 1024

    fun prefs(context: Context) = context.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun mode(context: Context): String = prefs(context).getString("files_mode", "off") ?: "off"

    fun folders(context: Context): Set<String> {
        val prefs = prefs(context)
        return PhonePaths.allowed(prefs.getStringSet("files_dirs", setOf("Download")).orEmpty(),
            PhonePaths.directories(root()), prefs.getBoolean("files_dirs_exact", false))
    }

    fun hasAllFilesPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

    fun root(): File = Environment.getExternalStorageDirectory()

    fun recycleDir(context: Context): File = File(context.applicationContext.filesDir, "recycle").also { it.mkdirs() }

    fun recycleCount(context: Context): Int = recycleDir(context).listFiles()?.size ?: 0

    fun requireOn(context: Context) {
        if (mode(context) !in setOf("folders", "all")) throw ToolException(ErrorCodes.EXECUTION_FAILED, "用户没有打开「文件管理」权限")
        if (!hasAllFilesPermission()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "还没有授予「所有文件访问」，请让用户在工具页的文件管理里授予")
    }

    /** 把 AI 给的路径（相对 /sdcard 或绝对）变成真实文件，并检查在允许范围内。 */
    /** 严格解析：写、移动、删除都用它。路径不存在就是不存在，绝不“猜”到形似的别的文件上。 */
    fun resolve(context: Context, path: String?): File = resolve(context, path, false, false)

    /**
     * 1.9.194：只读（读、列、搜、导入、复制的来源）才允许宽松匹配（忽略首尾空格、大小写）。
     * 1.9.193 把宽松匹配放在所有工具上：删一个已经不存在的路径时，会删到旁边只差一个空格的那个文件夹——已经出过事。
     */
    fun resolveRead(context: Context, path: String?): File = resolve(context, path, false, true)

    // 只有过滤子项的列表和搜索可以请求根目录，不能把根交给复制、压缩等普通工具。
    internal fun listingRoot(context: Context, path: String): File = resolve(context, path, true, true)

    private fun resolve(context: Context, path: String?, allowRoot: Boolean, loose: Boolean): File {
        requireOn(context)
        val mode = mode(context)
        if (path.isNullOrBlank()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少路径")
        val allowed = if (mode == "folders") folders(context) else emptySet()
        val f = try {
            PhonePaths.resolve(root(), path, mode, allowed, allowRoot)
        } catch (e: Exception) {
            null
        }
        if (f != null && f.exists()) return f
        if (!loose) {
            if (f != null) return f
            return try { PhonePaths.resolve(root(), path, mode, allowed, allowRoot) } catch (e: Exception) {
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, e.message ?: "路径无法核验")
            }
        }
        // 1.9.192：名字前后多一个空格、大小写不同（如文件夹叫「 MyDocuments」）就找不到。
        // 没找到时按「去掉首尾空格、不分大小写」逐级再找一遍；只有唯一匹配才用，用的仍然走同样的范围检查。
        val loose = looseFix(root(), path)
        if (loose != null) try {
            val g = PhonePaths.resolve(root(), loose, mode, allowed, allowRoot)
            if (g.exists()) return g
        } catch (e: Exception) { }
        // 1.9.193：要新建的文件：它的上级文件夹如果不存在，但有一个只差空格/大小写的已有文件夹，就存进那个，
        // 不再新建一个几乎同名的（上次微调包就被存进了另一个 MyDocuments）。从最深的上级往上找。
        run {
            val parts = path.trim().trimEnd('/').split('/')
            for (cut in parts.size - 1 downTo 1) {
                val parent = parts.take(cut).joinToString("/")
                if (parent.isBlank()) continue
                val exact = try { PhonePaths.resolve(root(), parent, mode, allowed, true) } catch (e: Exception) { null }
                if (exact != null && exact.exists()) break
                val lp = looseFix(root(), parent) ?: continue
                val g = try { PhonePaths.resolve(root(), lp + "/" + parts.drop(cut).joinToString("/"), mode, allowed, allowRoot) } catch (e: Exception) { null }
                if (g != null) return g
            }
        }
        if (f != null) return f
        return try {
            PhonePaths.resolve(root(), path, mode, allowed, allowRoot)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, e.message ?: "路径无法核验")
        }
    }

    /** 逐级宽松匹配（去掉首尾空格、不分大小写）。唯一匹配时返回相对存储根的真实路径，否则 null。 */
    internal fun looseFix(root: File, path: String): String? {
        val rp = root.path.trimEnd('/')
        var rel = path.trim()
        for (pre in listOf(rp, "/storage/emulated/0", "/sdcard")) if (rel.startsWith(pre)) { rel = rel.removePrefix(pre); break }
        val segs = rel.split('/').filter { it.isNotBlank() }
        if (segs.isEmpty() || segs.any { it.trim() == ".." }) return null
        // 每一级都把「名字一样」和「去空格、不分大小写后一样」的都试一遍（回溯），整条路径只有唯一一个全对的才用
        val found = ArrayList<String>()
        fun walk(dir: File, i: Int, acc: List<String>) {
            if (found.size > 1) return
            if (i == segs.size) { found.add(acc.joinToString("/")); return }
            val key = segs[i].trim().lowercase()
            val kids = dir.listFiles() ?: return
            for (k in kids.filter { it.name == segs[i] || it.name.trim().lowercase() == key }.distinctBy { it.name }.take(4))
                walk(k, i + 1, acc + k.name)
        }
        walk(root, 0, emptyList())
        return found.singleOrNull()
    }

    fun requireNotRoot(f: File) {
        if (f.path == root().canonicalPath) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不能对存储根目录做这个操作")
        val top = f.path.removePrefix(root().canonicalPath).trimStart('/').substringBefore('/')
        if (f.path.removePrefix(root().canonicalPath).trimStart('/') == top) {
            // 直接对顶层文件夹本身（如 Download、DCIM）动手
            if (f.isDirectory) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不能整个移动或删除顶层文件夹，请针对里面的文件")
        }
    }

    fun size(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun checkSize(f: File) {
        if (size(f) > MAX_COPY_BYTES) throw ToolException(ErrorCodes.EXECUTION_FAILED, "太大了（超过 300MB），请用户自己处理")
    }
}

private fun schema(props: JsonObject, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun str(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun arg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

private fun d(id: String, name: String, desc: String, schema: JsonObject, ask: Boolean, risk: RiskLevel, ro: Boolean) =
    ToolDescriptor(
        id = id, version = 1, name = name, description = desc, inputSchema = schema,
        risk = risk, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = if (ask) ApprovalMode.ALWAYS else ApprovalMode.NEVER,
        timeoutMs = 60_000, readOnly = ro
    )

/** fs.list */
class FsListTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.list", "查看文件夹",
        "列出手机存储里某个文件夹的内容。path 相对存储根目录，例如 Download；传 / 表示根目录。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), false, RiskLevel.LOW, true
    )

    override fun describeAction(arguments: JsonObject) = "查看文件夹：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.listingRoot(context, arg(arguments, "path").orEmpty().ifEmpty { "/" })
        if (!f.isDirectory) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "不是文件夹或不存在")
        val root = f == FsGuard.root().canonicalFile
        val allowed = if (root && FsGuard.mode(context) == "folders") FsGuard.folders(context) else null
        val visible = f.listFiles().orEmpty().filter {
            (if (root) PhonePaths.top(it.name) else PhonePaths.visible(it.name)) &&
                (allowed == null || it.name in allowed) && !java.nio.file.Files.isSymbolicLink(it.toPath())
        }.sortedBy { it.name }.take(200)
        return buildJsonObject {
            put("items", buildJsonArray {
                for (k in visible) add(buildJsonObject {
                    put("name", k.name)
                    put("dir", k.isDirectory)
                    if (k.isFile) put("bytes", k.length())
                })
            })
        }
    }
}

/** fs.read */
class FsReadTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.read", "读取文件内容",
        "读取一个文字文件的前 4000 字（txt、md、csv、json、日志等）。每次都会先问用户。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), true, RiskLevel.MEDIUM, true
    )

    override fun describeAction(arguments: JsonObject) = "读取文件：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolveRead(context, arg(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        if (f.length() > 5_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件太大，不读")
        val head = f.inputStream().use { it.readNBytes0(16000) }
        if (head.take(512).count { it.toInt() == 0 } > 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这不是文字文件")
        return buildJsonObject { put("text", String(head, Charsets.UTF_8).take(4000)); put("bytes", f.length()) }
    }

    private fun java.io.InputStream.readNBytes0(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < max) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }
}

/** 1.8.19：不让 AI 用 fs.write 写“假的”图片/压缩包（只是字的占位文件）。 */
internal object FsWriteRules {
    private val BIN = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "zip", "rwmod", "apk", "7z", "rar", "pdf", "xlsx", "docx", "pptx", "mp3", "mp4", "gguf", "so", "jar")
    fun isBinary(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in BIN
}

/** fs.write */
class FsWriteTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.write", "写入文件",
        "把文字写进手机存储里的文件（已有文件须为 1 MiB 内 UTF-8 文本，须本人验证后覆盖）。path 相对存储根目录，如 Documents/清单.txt。每次都会先问用户。",
        schema(buildJsonObject { put("path", str(300)); put("content", str(50000)) }, listOf("path", "content")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "写入文件：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, arg(arguments, "path"))
        FsGuard.requireNotRoot(f)
        if (f.isDirectory) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这是文件夹")
        if (FsWriteRules.isBinary(f.name)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "fs.write 只能写文字文件。图片、压缩包、模组包这类要先在工作区 files/ 里做好，再用 ws.export 存到手机；不要写占位文件冒充。")
        val content = arg(arguments, "content") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少文字")
        val note = try {
            if (f.exists()) {
                app.fds.core.kernel.fs.PhoneDirect.modelReplace(context, f.path) { content }
            } else {
                app.fds.UndoLog.createPhone(context, f, content)
            }
        } catch (_: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "写入未确认成功，请核对文件与操作记录，勿自动重试")
        }
        return buildJsonObject { put("written", f.name); put("note", note) }
    }
}

internal fun moveToRecycle(context: Context, f: File, copyOnly: Boolean = false) {
    FsGuard.checkSize(f)
    val rel = f.path.removePrefix(FsGuard.root().canonicalPath).trimStart('/')
    synchronized(app.fds.update.JournalScan) {
        val dest = app.fds.RecycleBudget.destination(FsGuard.recycleDir(context), f, rel, app.fds.StorageUsage.RECYCLE_CAP)
        check(f.copyRecursively(dest, overwrite = false)) { "回收站备份失败" }
        if (!copyOnly) check(f.deleteRecursively()) { "文件未完全移入回收站，请核对" }
    }
}

/** fs.copy */
class FsCopyTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.copy", "复制文件",
        "复制文件或文件夹。from、to 都相对存储根目录；to 已存在时会拒绝。每次都会先问用户。",
        schema(buildJsonObject { put("from", str(300)); put("to", str(300)) }, listOf("from", "to")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "复制：" + (arg(arguments, "from") ?: "") + " → " + (arg(arguments, "to") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val src = FsGuard.resolveRead(context, arg(arguments, "from"))
        val dst = FsGuard.resolve(context, arg(arguments, "to"))
        if (!src.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "源文件不存在")
        if (dst.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "目标已存在，不会覆盖")
        FsGuard.checkSize(src)
        dst.parentFile?.mkdirs()
        src.copyRecursively(dst, overwrite = false)
        return buildJsonObject { put("copied", dst.name) }
    }
}

/** fs.move（也用来重命名） */
class FsMoveTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.move", "移动或重命名",
        "移动文件或文件夹，也可用来重命名。from、to 都相对存储根目录；to 已存在时会拒绝。每次都会先问用户。",
        schema(buildJsonObject { put("from", str(300)); put("to", str(300)) }, listOf("from", "to")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "移动：" + (arg(arguments, "from") ?: "") + " → " + (arg(arguments, "to") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val src = FsGuard.resolve(context, arg(arguments, "from"))
        val dst = FsGuard.resolve(context, arg(arguments, "to"))
        FsGuard.requireNotRoot(src)
        if (!src.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "源文件不存在")
        if (dst.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "目标已存在，不会覆盖")
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            FsGuard.checkSize(src)
            src.copyRecursively(dst, overwrite = false)
            src.deleteRecursively()
        }
        return buildJsonObject { put("moved", dst.name) }
    }
}

/** fs.delete：移进回收站，不是真删。 */
class FsDeleteTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.delete", "删除文件（进回收站）",
        "删除文件或文件夹：实际是移进 FDS 回收站，30 天内可用 fs.restore 恢复。每次都会先问用户。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), true, RiskLevel.HIGH, false
    )

    override fun describeAction(arguments: JsonObject) = "删除（进回收站）：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, arg(arguments, "path"))
        FsGuard.requireNotRoot(f)
        if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "不存在")
        moveToRecycle(context, f)
        return buildJsonObject { put("moved_to_recycle", f.name); put("note", "30 天内可恢复") }
    }
}

/** fs.restore：从回收站恢复；不传 name 则列出回收站。 */
class FsRestoreTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.restore", "回收站恢复",
        "不传 name：列出回收站里的项目；传 name：把它恢复到原位置（原位置已有同名文件则拒绝）。",
        schema(buildJsonObject { put("name", str(300)) }, emptyList()), true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "回收站：" + (arg(arguments, "name") ?: "查看")

    override fun execute(arguments: JsonObject): JsonObject {
        FsGuard.requireOn(context)
        val dir = FsGuard.recycleDir(context)
        val name = arg(arguments, "name")
        val all = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
        if (name.isNullOrBlank()) {
            return buildJsonObject {
                // 1.9.194：同时给出原位置，恢复时写原位置或文件名都行
                put("items", buildJsonArray { for (k in all) add(buildJsonObject { put("name", k.name); put("from", RecycleNames.original(k.name)) }) })
            }
        }
        // 1.9.194：以前只认回收站里的内部名（时间戳__路径），AI 写原路径或文件名都找不到，删错了救不回来
        val item = RecycleNames.pick(all.map { it.name }, name)?.let { File(dir, it) }
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "回收站里没有这一项（不传 name 可以列出回收站里的东西和它们的原位置）")
        if (!item.canonicalPath.startsWith(dir.canonicalPath + "/") || !item.exists()) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "回收站里没有这一项")
        }
        val rel = RecycleNames.original(item.name)
        val target = FsGuard.resolve(context, rel)
        if (target.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "原位置已经有同名文件")
        target.parentFile?.mkdirs()
        item.copyRecursively(target, overwrite = false)
        item.deleteRecursively()
        return buildJsonObject { put("restored", rel) }
    }
}

/** fs.share：打开系统分享面板并附上文件，由用户选发到哪里、按发送。 */
class FsShareTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.share", "分享文件",
        "打开系统分享面板并附上这个文件（比如把更新包发到网盘）。AI 不会自动发出，由用户自己选目标并按发送。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), false, RiskLevel.LOW, false
    )

    override fun describeAction(arguments: JsonObject) = "分享文件：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, arg(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        val app = context.applicationContext
        val uri = try {
            FileProvider.getUriForFile(app, app.packageName + ".fileprovider", f)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法生成分享链接")
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            app.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有能接收文件的应用")
        }
        return buildJsonObject { put("opened", true); put("note", "用户需要自己选择目标并按发送") }
    }
}

/** 1.9.194：回收站里的名字是「时间戳__原路径（/ 换成 ｜）」。按内部名、原路径或文件名都能找到。 */
object RecycleNames {
    fun original(item: String): String = item.substringAfter("__").replace('｜', '/')
    private fun norm(p: String) = p.trim().removePrefix("手机:").trim('/').replace(Regex("/+"), "/")

    /** 找不到返回 null；同一个原位置删过好几次就取最新的；只给文件名且有多个不同原位置时不猜。 */
    fun pick(items: List<String>, query: String): String? {
        if (query in items) return query
        val q = norm(query)
        if (q.isEmpty()) return null
        val exact = items.filter { norm(original(it)) == q }
        if (exact.isNotEmpty()) return exact.maxByOrNull { it.substringBefore("__").toLongOrNull() ?: 0L }
        val loose = items.filter { norm(original(it)).trim().equals(q.trim(), ignoreCase = true) ||
            norm(original(it)).split('/').map { s -> s.trim() } == q.split('/').map { s -> s.trim() } }
        if (loose.isNotEmpty()) return loose.maxByOrNull { it.substringBefore("__").toLongOrNull() ?: 0L }
        val byName = items.filter { norm(original(it)).substringAfterLast('/').trim() == q.substringAfterLast('/').trim() }
        return if (byName.map { norm(original(it)) }.distinct().size == 1) byName.maxByOrNull { it.substringBefore("__").toLongOrNull() ?: 0L } else null
    }
}
