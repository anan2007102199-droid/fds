package app.fds

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/** 把文字存成 txt 并打开系统分享（可以存到文件、发给别人）。 */
internal fun shareTxt(c: Context, name: String, text: String): Boolean = try {
    val dir = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: c.cacheDir, "logs").also { it.mkdirs() }
    val f = File(dir, name.replace(Regex("""[^\w一-龥.-]"""), "_").take(60) + ".txt")
    BoundedLogs.export(f, text)
    val uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)
    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, f.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "导出日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: Exception) { false }

/**
 * 日志页：按任务分开，最新的在上。每个任务先看小结和可疑的地方；
 * 点开看过程；「导出 txt」带上完整过程，发给别人排查用。
 */
@Composable
fun LogScreen(log: ActivityLog, onBack: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf(log.readAll()) }
    // 1.9.85：连着的闲聊合成一条；可以只看干活或只看闲聊，导出也按这个分类
    var kind by remember { mutableStateOf(0) } // 0 全部 1 干活 2 闲聊
    val tasks = remember(text, kind) {
        LogTasks.grouped(LogTasks.split(text)).filter { kind == 0 || (kind == 1 && !it.isChat) || (kind == 2 && it.isChat) }.reversed()
    }
    var open by remember { mutableStateOf(-1) }
    var msg by remember { mutableStateOf("") }
    var askClear by remember { mutableStateOf(false) }
    var askDel by remember { mutableStateOf(-1) }
    val ver = remember { try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" } catch (e: Exception) { "" } }
    Column(
        modifier = Modifier.systemBarsPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PageHeader("日志", "按任务分开，只存在这部手机上。想让人帮忙排查，就把那个任务导出成 txt 发过去")
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            TextButton(onClick = { text = log.readAll(); msg = "" }) { Text("刷新") }
            TextButton(enabled = tasks.isNotEmpty(), onClick = {
                val all = tasks.reversed().joinToString("\n\n" + "═".repeat(20) + "\n\n") { LogTasks.export(it, ver) }
                if (!shareTxt(context, "FDS日志_" + listOf("全部", "执行", "闲聊")[kind], all)) msg = "导出失败"
            }) { Text("导出" + listOf("全部", "执行", "闲聊")[kind]) }
            if (!askClear) TextButton(onClick = { askClear = true }) { Text("清空") }
            else TextButton(onClick = { log.clear(); text = ""; askClear = false }) { Text("确定清空", color = MaterialTheme.colorScheme.error) }
        }
        Row {
            for ((k, label) in listOf("全部", "执行", "闲聊").withIndex()) TextButton(onClick = { kind = k; open = -1 }) {
                Text(if (kind == k) "✓$label" else label)
            }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (tasks.isEmpty()) Text("（还没有日志）", style = MaterialTheme.typography.bodySmall)
        for ((i, t) in tasks.withIndex()) {
            FdsCard {
                Column(Modifier.fillMaxWidth().clickable { open = if (open == i) -1 else i }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.title.take(60), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 2)
                        Text(if (open == i) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(t.start + " · " + LogTasks.summary(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (t.result.isNotEmpty()) Text("结果：" + t.result.take(80), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                }
                val hints = remember(t) { LogTasks.hints(t) }
                for (h in hints) Text("⚠ " + h, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { if (!shareTxt(context, "FDS日志_" + t.start.replace(' ', '_').replace(':', '-'), LogTasks.export(t, ver))) msg = "导出失败" }) { Text("导出 txt") }
                    TextButton(onClick = { copyText(context, LogTasks.export(t, ver)); msg = "" }) { Text("复制") }
                    if (askDel != i) TextButton(onClick = { askDel = i }) { Text("删除") }
                    else TextButton(onClick = {
                        if (t.parts.isEmpty()) log.removeTask(t.start, t.title) else t.parts.forEach { p -> log.removeTask(p.start, p.title) }
                        text = log.readAll(); askDel = -1; open = -1
                    }) {
                        Text("确定删除", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (open == i) {
                    val shown = t.entries.takeLast(300)
                    if (t.entries.size > shown.size) Text("只显示最后 300 条，全部内容请导出", style = MaterialTheme.typography.labelSmall)
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            for (e in shown) Text(e.stamp.substringAfter(' ') + "  " + e.text.take(400), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                                color = if (e.text.contains(" → 失败") || e.text.contains("没等到")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}
