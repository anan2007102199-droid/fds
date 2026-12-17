package app.fds

import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Build
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/** 1.9.14 工作台：A 快捷开头 + B 一眼看全 + C 过程时间线。 */
object Workbench {
    val QUICK = listOf(
        "做个小程序" to "帮我做一个小程序：",
        "处理图片" to "帮我处理这张图片：",
        "整理文件" to "帮我整理输入筐里的文件：",
        "上网查" to "上网查一下："
    )
}

/** A：常用开头。
 *  1.9.152：一排小标签，可以左右滑；点一下填进输入框。不再用大色块。 */
@Composable
fun QuickStarts(onPick: (String) -> Unit) {
    Row(
        Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for ((label, text) in Workbench.QUICK) Box(
            Modifier.clip(RoundedCornerShape(999.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
                .clickable { onPick(text) }.padding(horizontal = 12.dp, vertical = 6.dp)
        ) { Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** B：三个小数字。 */
@Composable
fun StatTiles(items: List<Pair<String, String>>, onTap: (Int) -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((k, it) in items.withIndex()) Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable { onTap(k) }.padding(10.dp)
        ) {
            Text(it.first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(it.second, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/** C：她边做边汇报的话，竖线时间线，最后一条是正在做的。 */
@Composable
fun ThoughtTimeline(done: Boolean = false) {
    var said by remember { mutableStateOf(listOf<String>()) }
    LaunchedEffect(Unit) {
        while (true) {
            val th = try { TaskConsole.thoughts() } catch (e: Throwable) { emptyList() }
            if (th != said) said = th
            kotlinx.coroutines.delay(300)
        }
    }
    if (said.isEmpty()) return
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((k, s) in said.takeLast(8).withIndex()) {
                val last = !done && k == said.takeLast(8).size - 1
                Text((if (last) "▸ " else "✓ ") + s.removePrefix("💬 ").take(200),
                    style = MaterialTheme.typography.bodyMedium, softWrap = true, modifier = Modifier.fillMaxWidth(),
                    color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}


/** 1.9.155：行动页「今天的状态」：三块小卡片。只读，不调 AI。 */
@Composable
fun TodayStatus(running: Boolean) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val undo = remember(running) { try { UndoLog.load(c).count { !it.undone } } catch (e: Throwable) { -1 } }
    val relay = remember(running) { try { app.fds.relay.relaySummary(c) } catch (e: Throwable) { "" } }
    val ai = remember(running) { try { currentAiLabel(c, (c.applicationContext as FdsApp).core) } catch (e: Throwable) { "" } }
    val tiles = listOf(
        Triple("当前 AI", ai.substringBefore(" · ").ifBlank { "未设置" }, androidx.compose.ui.graphics.Color(0xFFA78BFA)),
        Triple("可撤回", if (undo < 0) "—" else "$undo 条", androidx.compose.ui.graphics.Color(0xFF34D399)),
        Triple("外部 AI", relay.ifBlank { "未连接" }, androidx.compose.ui.graphics.Color(0xFF60A5FA))
    )
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text("今天的状态", style = MaterialTheme.typography.titleSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, v, tint) in tiles) Column(
                Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(RoundedCornerShape(999.dp)).background(tint))
                    Spacer(Modifier.width(6.dp))
                    Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(v, style = MaterialTheme.typography.titleSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}
