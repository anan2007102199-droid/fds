package app.fds.local

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** The .gguf files the user imported (copied into the app's private storage), and which one is chosen. */
object LocalModels {
    private const val PREFS = "fds_prefs"

    private fun dir(context: Context): File = File(context.filesDir, "models").apply { mkdirs() }

    fun list(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.name.endsWith(".gguf") }?.sortedBy { it.name } ?: emptyList()

    fun selectedName(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("local_model", null)

    fun select(context: Context, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("local_model", name).apply()
    }

    /** The chosen model's file, or null if none is chosen or it is gone. */
    fun selectedFile(context: Context): File? {
        val name = selectedName(context) ?: return null
        return File(dir(context), name).takeIf { it.isFile }
    }

    fun delete(context: Context, name: String) {
        File(dir(context), name).delete()
        if (selectedName(context) == name) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("local_model").apply()
        }
    }

    /**
     * Copies the chosen file in. Blocks: call from a background thread.
     * Returns null on success, otherwise a short reason to show the user.
     */
    fun import(context: Context, uri: Uri, onProgress: (Long) -> Unit): String? {
        try {
            var name: String? = null
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
            }
            val fileName = name?.trim().orEmpty()
            if (!fileName.endsWith(".gguf", ignoreCase = true)) return "请选择 .gguf 结尾的模型文件"
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val target = File(dir(context), safeName)
            val temp = File(dir(context), "$safeName.part")
            var total = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        total += n
                        onProgress(total)
                    }
                }
            } ?: return "读不了这个文件"
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) return "保存失败（空间不够？）"
            return null
        } catch (e: Exception) {
            return "导入失败：" + (e.message ?: "未知原因")
        }
    }
}
