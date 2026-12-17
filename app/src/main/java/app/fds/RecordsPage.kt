package app.fds

import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * 1.9.93「记录」页：AI 做过什么、改了哪些文件、怎么撤回，都在这一页。
 * 以前撤回藏在「更多」里、日志藏在设置里、终端占了底部一格。
 */
@Composable
fun RecordsPage(onOpenLog: () -> Unit, onOpenTerminal: () -> Unit, onOpenJournal: () -> Unit,
                onOpenProjects: () -> Unit = {}, onOpenInbox: () -> Unit = {}) {
    val context = LocalContext.current
    val I = androidx.compose.material.icons.Icons.Outlined
    PageHeader("记录", "AI 执行过什么、改动了哪些文件、怎么撤回", "idle")
    EntryGroup("查看", listOf(
        Entry(I.List, "执行日志", "每次任务的小结和完整过程，可分类导出") { onOpenLog() },
        Entry(I.Search, "实时终端", "AI 正在执行的每一步") { onOpenTerminal() },
        Entry(I.DateRange, "任务日记", "按天看完成了哪些事") { onOpenJournal() }
    ))
    EntryGroup("你的东西", listOf(
        Entry(I.List, "项目", remember { try { Projects.list(context).size.toString() + " 个长期项目" } catch (e: Throwable) { "" } }) { onOpenProjects() },
        Entry(I.Email, "输入筐与规范卡", remember { try { app.fds.tools.files.Inbox.count(context).toString() + " 个给 AI 的文件" } catch (e: Throwable) { "" } }) { onOpenInbox() }
    ))
    FdsCard {
        UndoPanel()
    }
    val n = remember { try { UndoLog.load(context).count { !it.undone } } catch (e: Throwable) { 0 } }
    if (n == 0) Text("还没有文件改动。AI 以后改、写、删的每一个文件都会出现在这里。", style = MaterialTheme.typography.bodySmall)
    // 1.9.95 安全闸拦截记录
    val blocked = remember { app.fds.relay.GateLog.list(context) }
    FdsCard {
        Text("安全闸拦下的操作", style = MaterialTheme.typography.titleMedium)
        if (blocked.isEmpty()) Text("还没有拦过任何操作。外部 AI 在「完全控制」下想付钱、输密码时会被拦，并记在这里。", style = MaterialTheme.typography.bodySmall)
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
        for (b in blocked.take(10)) Text(fmt.format(java.util.Date(b.time)) + "  " + b.what + "\n原因：" + b.why, style = MaterialTheme.typography.bodySmall)
    }
}
