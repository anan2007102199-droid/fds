package app.fds

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 哪里都能打开 AI 终端：把它设成 true，主界面就切到终端。 */
val terminalOpen = androidx.compose.runtime.mutableStateOf(false)

/** 终端里每种行的颜色（黑底上看得清）。 */
internal fun terminalColor(kind: String): Color = when (kind) {
    "task" -> Color(0xFFE6C9FF)
    "ask" -> Color(0xFF7FB8FF)
    "ai" -> Color(0xFFF2F2F2)
    "call" -> Color(0xFF8BE39B)
    "ok" -> Color(0xFF9AA59C)
    "err" -> Color(0xFFFF8A80)
    "wait" -> Color(0xFFFFD27F)
    "user" -> Color(0xFFFFB3E0)
    "done" -> Color(0xFFB9F6CA)
    else -> Color(0xFF8C8C99)
}

/** 筛选：全部 / 只看工具调用 / 只看 AI 说的话 / 只看出错。 */
fun terminalFilter(lines: List<AiTerminal.Line>, mode: String): List<AiTerminal.Line> = when (mode) {
    "tools" -> lines.filter { it.kind in setOf("call", "ok", "err", "wait", "task") }
    "ai" -> lines.filter { it.kind in setOf("ask", "ai", "user", "task", "done") }
    "err" -> lines.filter { it.kind == "err" || it.kind == "task" }
    else -> lines
}

/**
 * AI 终端：把 AI 的调动过程原样摊开给你看。只能看、能长按选中复制，没有输入框，改不了任何东西。
 * 新行出来会自动滚到底；你往上翻的时候不打扰你，点“回到最新”再跟上。
 */
@Composable
fun TerminalScreen(running: () -> Boolean, embedded: Boolean = false, onBack: () -> Unit) {
    val context = LocalContext.current
    var ver by remember { mutableStateOf(-1) }
    var lines by remember { mutableStateOf(AiTerminal.all()) }
    var mode by remember { mutableStateOf("all") }
    var copied by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(running()) }
    // 打开终端之后才出现的行会淡入；打开时已有的行直接显示
    val openedAt = remember { System.currentTimeMillis() }
    val blink = androidx.compose.animation.core.rememberInfiniteTransition()
    val cursorA by blink.animateFloat(1f, 0f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(530), androidx.compose.animation.core.RepeatMode.Reverse))
    LaunchedEffect(Unit) {
        while (true) {
            if (AiTerminal.version != ver) { ver = AiTerminal.version; lines = AiTerminal.all() }
            live = running()
            kotlinx.coroutines.delay(if (live) 400 else 1500)
        }
    }
    val shown = terminalFilter(lines, mode)
    val list = rememberLazyListState()
    val atBottom = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= shown.size - 1 } ?: true
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) follow = atBottom }
    LaunchedEffect(shown.size, mode, follow) { if (follow && shown.isNotEmpty()) list.scrollToItem(shown.size) }
    val bg = Color(0xFF0E0E14)
    val dim = Color(0xFF8C8C99)
    Column(modifier = (if (embedded) Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(bg).padding(10.dp)
        else Modifier.fillMaxSize().background(bg).systemBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp))) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("AI 终端", color = Color(0xFFE6C9FF), fontFamily = FontFamily.Monospace, fontSize = 18.sp)
                Text((if (live) "● 正在运行" else "○ 没有任务在跑") + " · " + lines.size + " 行 · 只读", color = if (live) Color(0xFF8BE39B) else dim, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            TextButton(onClick = {
                copyText(context, AiTerminal.dump())
                copied = true
            }) { Text(if (copied) "已复制" else "复制全部", color = Color(0xFF7FB8FF)) }
            if (!embedded) TextButton(onClick = onBack) { Text("关闭", color = Color(0xFFF2F2F2)) }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            for ((id, label) in listOf("all" to "全部", "tools" to "工具调用", "ai" to "AI 说的", "err" to "出错")) {
                TextButton(onClick = { mode = id; follow = true }) {
                    Text((if (mode == id) "[" + label + "]" else label), color = if (mode == id) Color(0xFFE6C9FF) else dim, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                }
            }
        }
        if (lines.isEmpty()) Text("→AI 问 AI · AI> AI 说的 · $ 调用工具 · < 结果 · ! 出错 · ? 等你批准", color = dim, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
            if (shown.isEmpty()) {
                Text("$ _\n\n还没有记录。让 AI 做一件事，这里会一行一行显示它问了 AI 什么、调了哪个工具、拿到什么结果。\n记录只在内存里，FDS 被关掉就清空，不另外花 token。",
                    color = dim, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            } else SelectionContainer {
                LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    items(shown) { l ->
                        val fresh = l.time >= openedAt
                        val a = remember(l) { androidx.compose.animation.core.Animatable(if (fresh) 0f else 1f) }
                        LaunchedEffect(l) { if (fresh) a.animateTo(1f, androidx.compose.animation.core.tween(320)) }
                        Text(AiTerminal.format(l), color = terminalColor(l.kind), fontFamily = FontFamily.Monospace, fontSize = 11.5.sp, lineHeight = 15.sp,
                            modifier = Modifier.graphicsLayer { alpha = a.value; translationX = (1f - a.value) * 6.dp.toPx() })
                    }
                    item {
                        Text(if (live) "$ █" else "$ _", color = Color(0xFF8BE39B), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            modifier = Modifier.graphicsLayer { alpha = if (live) cursorA else 0.5f })
                    }
                }
            }
            if (!follow && shown.isNotEmpty()) {
                TextButton(onClick = { follow = true }, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd).background(Color(0xFF26263A))) {
                    Text("↓ 回到最新", color = Color(0xFFE6C9FF))
                }
            }
        }
    }
}
