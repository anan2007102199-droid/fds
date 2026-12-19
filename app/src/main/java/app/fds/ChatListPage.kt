package app.fds

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fds.core.ai.Providers
import app.fds.core.ai.ApiParams
import app.fds.update.SensitiveConfirm
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 聊天列表里一行要显示的东西（纯逻辑，有测试）。 */
object ChatList {
    data class Row(val id: String, val name: String, val preview: String, val time: Long?, val provider: String)

    fun preview(answer: String?): String =
        (answer ?: "").replace(Regex("\\s+"), " ").replace(Regex("[*`#|]"), "").trim().take(40).ifEmpty { "还没聊过" }

    /** 最近聊过的在前，没聊过的按原顺序放后面。 */
    fun sort(rows: List<Row>): List<Row> = rows.withIndex().sortedWith(compareByDescending<IndexedValue<Row>> { it.value.time ?: Long.MIN_VALUE }.thenBy { it.index }).map { it.value }

    fun timeText(t: Long?, now: Long = System.currentTimeMillis()): String {
        if (t == null) return ""
        val sameDay = now / 86_400_000L == t / 86_400_000L
        return SimpleDateFormat(if (sameDay) "HH:mm" else "M月d日", Locale.CHINA).format(Date(t))
    }
}

/**
 * 1.9.196：对话页的首页——像聊天软件一样的智能体列表。
 * 每个智能体有自己的人设、记忆、聊天记录、用哪家 AI、自己的工作区。点一下进入私聊，长按或点 ⋯ 改设置。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatListPage(busy: Boolean, onOpen: (String) -> Unit, onOpenGroup: (String) -> Unit = {}) {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var tick by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var plusMenu by remember { mutableStateOf(false) }
    var newGroup by remember { mutableStateOf(false) }
    var breeding by remember { mutableStateOf(false) }
    var room by remember { mutableStateOf<String?>(null) }
    val groups = remember(tick) { Groups.all(c) }
    var groupMenu by remember { mutableStateOf<String?>(null) }
    val pickGroup = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val gid = groupMenu; groupMenu = null
        if (uri != null && gid != null) AgentAvatars.set(c, "group_" + gid, uri)
    }
    val rows = remember(tick) {
        ChatList.sort(Characters.ids(prefs).map { id ->
            val store = try { ConversationStore(Characters.chatFile(c.filesDir, id)) } catch (e: Throwable) { null }
            val last = try { store?.view()?.lastOrNull() } catch (e: Throwable) { null }
            val p = Characters.providerOf(c, id)
            ChatList.Row(id, Characters.nameOf(c, id), ChatList.preview(last?.answer), last?.timeMs,
                when { p == null -> ""; Breed.isSmall(c, id) -> "小模型 · 第 " + Breed.version(c, id) + " 版"; AgentModel.local(p) -> "本地 · " + (AgentModel.fileName(p) ?: "需重选"); p == "web" -> "网页版"; p.startsWith("web:") -> WebBrains.name(c, p.removePrefix("web:")) + " 网页版"; else -> Providers.byId(p).name.substringBefore("（") })
        })
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("消息", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Box {
                IconButton(onClick = { plusMenu = true }) { Text("＋", style = MaterialTheme.typography.headlineSmall) }
                DropdownMenu(plusMenu, { plusMenu = false }) {
                    DropdownMenuItem(text = { Text("新智能体") }, onClick = { plusMenu = false; creating = true })
                    DropdownMenuItem(text = { Text("养一个小模型") }, onClick = { plusMenu = false; breeding = true })
                    DropdownMenuItem(text = { Text("新群聊") }, onClick = { plusMenu = false; newGroup = true })
                }
            }
        }
        var q by remember { mutableStateOf("") }
        val term = q.trim()
        val previews = remember(tick, groups) { groups.map { it to Groups.messages(c, it.id).lastOrNull() } }
        val matches = previews.filter { (g, last) ->
            g.name.contains(term, true) || ChatList.preview(last?.text).contains(term, true)
        }
        val chats = rows.filter { it.name.contains(term, true) || it.preview.contains(term, true) || it.provider.contains(term, true) }
        OutlinedTextField(q, { q = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            placeholder = { Text("搜索名称、模型或最近消息") },
            trailingIcon = { if (q.isNotEmpty()) TextButton(onClick = { q = "" }) { Text("清空") } })
        if (busy) Text("任务进行中，结束后可切换对话", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (term.isNotEmpty() && matches.isEmpty() && chats.isEmpty())
                Text("没有匹配的对话", Modifier.padding(16.dp))
            for ((g, last) in matches) {
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { if (!busy) onOpenGroup(g.id) }, onLongClick = { groupMenu = g.id })
                    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AgentDot(g.name, 52, "group_" + g.id)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(g.name + "（" + g.members.size + "）", style = MaterialTheme.typography.titleMedium, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(ChatList.timeText(last?.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(if (last == null) "还没聊过" else (if (last.from == "user") "我" else Characters.nameOf(c, last.from)) + "：" + ChatList.preview(last.text),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            for (r in chats) {
                // QQ 风格：头像 + 名字/时间 + 一行预览；长按改设置
                Row(Modifier.fillMaxWidth()
                    .combinedClickable(onClick = { if (!busy) onOpen(r.id) }, onLongClick = { editing = r.id })
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    AgentDot(r.name, 52, r.id)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 名字占满剩余宽度，时间贴右边（之前两个 weight 平分，时间飘在中间）
                            Text(r.name + (if (r.provider.isNotEmpty()) "  · " + r.provider else ""), style = MaterialTheme.typography.titleMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(ChatList.timeText(r.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(r.preview, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (busy) Text("有任务正在进行，做完才能切到别的智能体", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(20.dp))
            Text("长按智能体改设置，长按群聊删群。智能体数量不限，但一起说话的越多，花的 token 越多。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(20.dp))
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var tpl by remember { mutableStateOf("blank") }
        var persona by remember { mutableStateOf("") }
        fun fill(x: AgentTemplates.T) = (x.style + "\n" + x.skill).trim()
        var model by remember { mutableStateOf<String?>(null) }
        var picking by remember { mutableStateOf(false) }
        val providers = remember(picking) { Providers.ALL.filter {
            (c.applicationContext as FdsApp).core.keyVault.hasKey(Providers.slot(it.id))
        }.map { it.id } }
        fun display(v: String?): String = when {
            v == null -> "跟随默认"
            AgentModel.local(v) -> AgentModel.fileName(v) ?: "本地模型"
            v == "web" -> "默认网页"
            v.startsWith("web:") -> WebBrains.name(c, v.removePrefix("web:"))
            else -> Providers.ALL.firstOrNull { it.id == v }?.name ?: v
        }
        if (picking) AgentModelPicker(model, providers, ::display, { picking = false }) {
            model = it
            picking = false
        } else AlertDialog(onDismissRequest = { creating = false }, title = { Text("新智能体") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it.take(30) }, label = { Text("名字") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                // 最重要的是“用哪个 AI”：做成显眼的大按钮
                androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).clickable { picking = true }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("用哪个 AI", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text(display(model), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("云端钥匙、网页版、本地小模型都可以", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Text("换 ›", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                    }
                }
                Text("它是谁", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 14.dp))
                OutlinedTextField(persona, { persona = it.take(2000); if (AgentTemplates.byId(tpl).let { t -> fill(t) != persona }) tpl = "blank" },
                    placeholder = { Text("用自己的话写：它是谁、怎么说话、擅长什么。留空也行，以后慢慢教。") },
                    minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                Text("不知道怎么写？点一个示范填进去再改：", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (x in AgentTemplates.ALL.filter { it.id != "blank" }) androidx.compose.material3.AssistChip(
                        onClick = { tpl = x.id; persona = fill(x) }, label = { Text(x.name) })
                }
            } },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                val id = Characters.create(c, prefs, name, false)
                if (id != null) {
                    Characters.setProvider(c, id, model)
                    val x = AgentTemplates.byId(tpl)
                    val ps = PersonaStore(Characters.personaPrefs(c, id))
                    if (tpl != "blank" && fill(x) == persona.trim()) {
                        // 原样用了示范：连同语气、长短、主动程度一起带上
                        if (x.style.isNotEmpty()) ps.style = x.style
                        ps.skill = x.skill; ps.tone = x.tone; ps.length = x.length; ps.initiative = x.initiative
                    } else if (persona.isNotBlank()) ps.style = persona.trim()
                }
                creating = false; tick++
                if (id != null) editing = id
            }) { Text("创建") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消") } })
    }
    if (newGroup) {
        var gname by remember { mutableStateOf("") }
        val picked = remember { mutableStateListOf<String>() }
        AlertDialog(onDismissRequest = { newGroup = false }, title = { Text("新群聊") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(gname, { gname = it.take(30) }, label = { Text("群名") }, singleLine = true)
                Text("选成员（第一个选的是主持：没人被 @ 时由它回答）", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                for (r in rows) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(r.id in picked, { on -> if (on) picked.add(r.id) else picked.remove(r.id) })
                    Text(r.name + (if (picked.firstOrNull() == r.id) "（主持）" else ""))
                }
            } },
            confirmButton = { TextButton(enabled = picked.size >= 2, onClick = {
                Groups.create(c, gname.ifBlank { picked.joinToString("、") { Characters.nameOf(c, it) }.take(20) }, picked.toList())
                newGroup = false; tick++
            }) { Text("建群") } },
            dismissButton = { TextButton(onClick = { newGroup = false }) { Text("取消") } })
    }
    groupMenu?.let { gid ->
        AlertDialog(onDismissRequest = { groupMenu = null }, title = { Text(Groups.all(c).firstOrNull { it.id == gid }?.name ?: "群聊") },
            text = { Column {
                TextButton(onClick = { pickGroup.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("换群头像") }
                if (AgentAvatars.has(c, "group_" + gid)) TextButton(onClick = { AgentAvatars.clear(c, "group_" + gid); groupMenu = null }) { Text("恢复默认头像") }
                TextButton(onClick = { Groups.delete(c, gid); AgentAvatars.clear(c, "group_" + gid); groupMenu = null; tick++ }) {
                    Text("删除群聊", color = MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(onClick = { groupMenu = null }) { Text("关闭") } })
    }
    editing?.let { id -> PopPanel(visible = true, onDismiss = { editing = null; tick++ }) { AgentSettings(id) { editing = null; tick++ } } }
    room?.let { id -> SmallModelRoom(id) { room = null; tick++ } }
    if (breeding) {
        var bname by remember { mutableStateOf("") }
        var base by remember { mutableStateOf<String?>(null) }
        var pickingBase by remember { mutableStateOf(false) }
        var warn by remember { mutableStateOf("") }
        if (pickingBase) AgentModelPicker(base, emptyList(), { v -> AgentModel.fileName(v) ?: "选一个本地模型" }, { pickingBase = false }) { v ->
            pickingBase = false
            if (AgentModel.local(v)) { base = v; warn = "" } else warn = "小模型只能用手机上的本地模型（千问 0.5B / 1.5B 等）"
        } else AlertDialog(onDismissRequest = { breeding = false }, title = { Text("养一个小模型") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("它是你自己养的一个独立的“人”：用手机上的小模型聊天，喂语料、训练，一版版长大。不求有用，好玩就行。",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(bname, { bname = it.take(30) }, label = { Text("名字") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth().clickable { pickingBase = true }) {
                    Column(Modifier.padding(14.dp)) {
                        Text("底座模型", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(AgentModel.fileName(base) ?: "点这里选择或下载", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("千问 0.5B 约 0.5GB，1.5B 约 1.1GB；也可以导入自己的 GGUF", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                if (warn.isNotBlank()) Text(warn, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(enabled = bname.isNotBlank() && base != null, onClick = {
                val id = Characters.create(c, prefs, bname, false)
                if (id != null) {
                    Characters.setProvider(c, id, base)
                    Breed.markSmall(c, id)
                    PersonaStore(Characters.personaPrefs(c, id)).style = "你叫" + bname.trim() + "。"
                }
                breeding = false; tick++
                if (id != null) room = id
            }) { Text("创建并进入培养室") } },
            dismissButton = { TextButton(onClick = { breeding = false }) { Text("取消") } })
    }
}

@Composable
internal fun AgentDot(name: String, sizeDp: Int = 48, key: String? = null) {
    val c = LocalContext.current
    val ver = AgentAvatars.version.intValue
    val img = remember(key, ver) { key?.let { AgentAvatars.load(c, it) }?.asImageBitmap() }
    if (img != null) {
        androidx.compose.foundation.Image(img, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.size(sizeDp.dp).clip(CircleShape))
        return
    }
    // 1.9.202：默认头像改成柔和的渐变（不再是刺眼的纯色块），和深色星空背景搭
    val pairs = listOf(
        0xFF8E9BFF to 0xFF5B4FB8, 0xFF7FD6C8 to 0xFF3B7F94, 0xFFF4B48C to 0xFFB0607A, 0xFFC9A8F5 to 0xFF6A57B8,
        0xFF9CCBF2 to 0xFF4A6FB0, 0xFFF2A7BE to 0xFF8A5AA8, 0xFFB8D99A to 0xFF4E8A78)
    val (a, b) = pairs[Math.floorMod((key ?: name).hashCode(), pairs.size)]
    val brush = androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(a), Color(b)))
    Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(brush), contentAlignment = Alignment.Center) {
        Text(name.take(1), color = Color.White.copy(alpha = 0.92f), fontWeight = FontWeight.Medium,
            style = if (sizeDp >= 48) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
    }
}

/** 1.9.201：智能体设置改成 QQ 式列表——每行一项，点进去再改；改了就自动保存，没有「保存」按钮。 */
@Composable
fun AgentSettings(id: String, onDone: () -> Unit) {
    val c = LocalContext.current
    val app = c.applicationContext as FdsApp
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val pp = remember(id) { Characters.personaPrefs(c, id) }
    val ps = remember(id) { PersonaStore(pp) }
    var name by remember(id) { mutableStateOf(ps.name) }
    var tone by remember(id) { mutableStateOf(ps.tone) }
    var len by remember(id) { mutableStateOf(ps.length) }
    var init by remember(id) { mutableStateOf(ps.initiative) }
    var style by remember(id) { mutableStateOf(ps.style) }
    var custom by remember(id) { mutableStateOf(ps.customSystem) }
    var skill by remember(id) { mutableStateOf(ps.skill) }
    var prov by remember(id) { mutableStateOf(Characters.providerOf(c, id)) }
    val keyed = remember { Providers.ALL.filter { app.core.keyVault.hasKey(Providers.slot(it.id)) } }
    var msg by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) msg = if (AgentAvatars.set(c, id, uri)) "头像已更换" else "这张图读不了，换一张试试"
    }
    var kbMsg by remember { mutableStateOf("") }
    var kbVer by remember { mutableStateOf(0) }
    val pickKb = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val errs = uris.mapNotNull { u ->
            val n = try { c.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur -> if (cur.moveToFirst()) cur.getString(0) else null } } catch (e: Throwable) { null } ?: "资料.txt"
            Knowledge.add(c, id, u, n)?.let { n + "：" + it }
        }
        kbMsg = if (errs.isEmpty()) (if (uris.isEmpty()) "" else "已放进 " + uris.size + " 份") else errs.joinToString("\n")
        kbVer++
    }
    var sheet by remember { mutableStateOf("") }  // name / ai / habit / style / custom / delete
    fun apply() {
        if (id == Characters.activeId(prefs)) try { app.core.persona.useCharacter(c, id) } catch (e: Throwable) { }
    }
    fun provName(p: String?) = when { p == null -> "跟随默认"; AgentModel.local(p) -> "本地 · " + (AgentModel.fileName(p) ?: "需重选"); p == "web" -> "网页版（跟随默认网站）"; p.startsWith("web:") -> "网页版 · " + WebBrains.name(c, p.removePrefix("web:")); else -> Providers.ALL.firstOrNull { it.id == p }?.name?.substringBefore("（") ?: p }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { AgentDot(name, 56, id) }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(provName(prov), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onDone) { Text("完成") }
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        SetRow("头像", if (AgentAvatars.version.intValue >= 0 && AgentAvatars.has(c, id)) "自己的图片" else "默认") { sheet = "avatar" }
        SetRow("名字", name) { sheet = "name" }
        if (Breed.isSmall(c, id)) {
            SetRow("培养室", "喂语料、训练、换新版本 · 第 " + Breed.version(c, id) + " 版") { sheet = "room" }
            if (sheet == "room") SmallModelRoom(id) { sheet = ""; prov = Characters.providerOf(c, id) }
        }
        SetRow("AI 模型", provName(prov)) { sheet = "ai" }
        val learningModel = if (AgentModel.local(prov)) AgentModel.fileName(prov) else null
        if (learningModel != null) {
            SetRow("回答偏好", "在手机上训练") { sheet = "learn" }
            if (sheet == "learn") LearningDialog(id, learningModel, app.core.localLlm) { sheet = "" }
        }
        SetRow("对话偏好", Options.TONES[tone] + " · " + Options.LENGTHS[len] + " · " + Options.INITIATIVES[init]) { sheet = "habit" }
        SetRow("人设", style.ifBlank { "设定身份与性格" }) { sheet = "style" }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        SetRow("专长", skill.ifBlank { "设置擅长的任务" }) { sheet = "skill" }
        val kbFiles = remember(id, kbVer) { Knowledge.files(c, id) }
        SetRow("资料库", if (kbFiles.isEmpty()) "添加参考文件" else kbFiles.size.toString() + " 份资料") { sheet = "kb" }
        val exList = remember(id, kbVer) { Examples.all(c, id) }
        SetRow("范例", if (exList.isEmpty()) "在聊天中收藏回答" else exList.size.toString() + " 段") { sheet = "ex" }
        var advanced by remember(id) { mutableStateOf(false) }
        SetRow("高级设置", if (advanced) "收起" else "开发者模式、工作区") { advanced = !advanced }
        if (advanced) {
        SetRow("开发者模式", if (ps.devMode) "已开启" else "关") { sheet = "custom" }
        val ws = Workspaces.assigned(c, Workspaces.agentOfCharacter(id))
        SetRow("工作区", ws?.removePrefix("/storage/emulated/0/") ?: "还没有，它要用时会问你", null)
        }
        if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        if (advanced && id != Characters.DEFAULT_ID) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("删除这个智能体", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.fillMaxWidth().clickable { sheet = "delete" }.padding(horizontal = 16.dp, vertical = 14.dp))
        }
    }
    when (sheet) {
        "name" -> {
            var v by remember { mutableStateOf(name) }
            AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("名字") },
                text = { OutlinedTextField(v, { v = it.take(30) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
                confirmButton = { TextButton(onClick = {
                    name = v.trim().ifBlank { "智能体" }; pp.edit().putString("name", name).apply(); apply(); sheet = ""
                }) { Text("好") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "avatar" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("头像") },
            text = { Column {
                TextButton(onClick = { sheet = ""; pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("从相册选一张") }
                if (AgentAvatars.has(c, id)) TextButton(onClick = { AgentAvatars.clear(c, id); sheet = "" }) { Text("恢复默认") }
            } },
            confirmButton = { TextButton(onClick = { sheet = "" }) { Text("关闭") } })
        "ai" -> AgentModelPicker(prov, keyed.map { it.id }, ::provName, { sheet = "" }) { value ->
            prov = value
            Characters.setProvider(c, id, value)
            apply()
            sheet = ""
        }
        "habit" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("说话做事") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OptionRow("语气", Options.TONES, tone) { tone = it; ps.tone = it; apply() }
                OptionRow("回答长短", Options.LENGTHS, len) { len = it; ps.length = it; apply() }
                OptionRow("遇到拿不准的事", Options.INITIATIVES, init) { init = it; ps.initiative = it; apply() }
            } },
            confirmButton = { TextButton(onClick = { sheet = "" }) { Text("完成") } })
        "kb" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("资料库") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("把笔记、范文、设定、说明书等文字资料喂给它。它做事时会先找相关的几段参考。不用显卡、不用懂训练，资料只存在你手机里，只有相关的几段会随任务发给它用的 AI。",
                    style = MaterialTheme.typography.bodySmall)
                val list = remember(kbVer) { Knowledge.files(c, id) }
                for (f in list) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name + "（" + StorageUsage.human(f.length()) + "）", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { Knowledge.delete(c, id, f.name); kbVer++ }) { Text("移除") }
                }
                if (kbMsg.isNotEmpty()) Text(kbMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            } },
            confirmButton = { TextButton(onClick = { pickKb.launch(arrayOf("text/*", "application/json", "application/octet-stream", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.openxmlformats-officedocument.presentationml.presentation")) }) { Text("添加资料") } },
            dismissButton = { TextButton(onClick = { sheet = "" }) { Text("关闭") } })
        "ex" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("范例") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                var question by remember(id) { mutableStateOf("") }
                var answer by remember(id) { mutableStateOf("") }
                var notice by remember(id) { mutableStateOf("") }
                val samples = remember(id, kbVer) { Examples.all(c, id) }
                Text("已保存 ${samples.size} / ${Examples.MAX} 组。范例用于回答参考，不改变模型权重。选择云端时，相关范例可能随请求发给服务商。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(question, { question = it.take(Examples.MAX_Q) }, label = { Text("示例问题") },
                    maxLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(answer, { answer = it.take(Examples.MAX_A) }, label = { Text("希望它怎样回答") },
                    maxLines = 6, modifier = Modifier.fillMaxWidth())
                Button(enabled = question.isNotBlank() && answer.isNotBlank() && samples.size < Examples.MAX, onClick = {
                    try {
                        Examples.add(c, id, question.trim(), answer.trim())
                        question = ""
                        answer = ""
                        kbVer++
                        notice = "已保存到当前智能体"
                    } catch (_: Exception) { notice = "保存失败，请检查存储空间" }
                }) { Text("保存范例") }
                if (samples.size >= Examples.MAX) Text("范例已满，请先移除不需要的记录。")
                if (notice.isNotBlank()) Text(notice, style = MaterialTheme.typography.bodySmall)
                for (e in samples.reversed()) Column(Modifier.padding(top = 8.dp)) {
                    Text("问：" + e.q.take(60), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(e.a.take(120), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { Examples.remove(c, id, e.time); kbVer++ }) { Text("移除") }
                }
            } },
            confirmButton = { TextButton(onClick = { sheet = "" }) { Text("关闭") } })
        "skill" -> {
            var v by remember { mutableStateOf(skill) }
            AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("专长") },
                text = { Column {
                    Text("教它做事的标准和方法：它擅长什么、做这类事要注意什么、你喜欢怎样的结果。人设管「怎么说」，专长管「会什么」。",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(v, { v = it.take(PersonaStore.MAX_SKILL) }, minLines = 6, maxLines = 14, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        placeholder = { Text("例：写视频脚本时先给 3 个开头选我挑；每段不超过 50 字；结尾要有反转") })
                } },
                confirmButton = { TextButton(onClick = { skill = v; ps.skill = v; apply(); sheet = "" }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "style" -> {
            var v by remember { mutableStateOf(style) }
            AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("人设") },
                text = { Column {
                    Text("它是谁、擅长什么、怎么说话。只影响说话做事的方式，绕不过 FDS 的安全规则。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(v, { v = it.take(PersonaStore.MAX_STYLE) }, minLines = 6, maxLines = 14, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                } },
                confirmButton = { TextButton(onClick = { style = v; pp.edit().putString("style", v).apply(); apply(); sheet = "" }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "custom" -> {
            var on by remember { mutableStateOf(ps.devMode) }
            var v by remember { mutableStateOf(ps.customSystem.ifBlank { ps.render() }) }
            var docs by remember { mutableStateOf(ps.toolsDoc) }
            var model by remember { mutableStateOf(ps.apiField("model")) }
            var temp by remember { mutableStateOf(ps.apiField("temperature")) }
            var topP by remember { mutableStateOf(ps.apiField("top_p")) }
            var maxT by remember { mutableStateOf(ps.apiField("max_tokens")) }
            var extra by remember { mutableStateOf(ps.apiField("extra")) }
            val pv = prov ?: (prefs.getString("provider", "deepseek") ?: "deepseek")
            val svc = if (AgentModel.local(pv) || pv == "web" || pv.startsWith("web:")) null else try { Providers.byId(pv) } catch (e: Throwable) { null }
            val probs = ApiParams.problems(temp, topP, maxT, extra, svc != null && !svc.openAiStyle)
            // 自定义服务的地址存在 custom_url，要显示实际会发到的域名
            val svcUrl = if (svc == null) "" else if (svc.id == Providers.CUSTOM)
                (try { Providers.chatUrl(prefs.getString("custom_url", "")?.trim().orEmpty()) } catch (e: Throwable) { "" }) else svc.url
            val svcHost = (try { java.net.URI(svcUrl).host } catch (e: Exception) { null }) ?: svcUrl.ifBlank { "未设置地址" }
            val dest = if (AgentModel.local(pv)) "本地推理，不使用云端 API 参数" else if (svc == null) "网页版" else svc.name.substringBefore("（") + "（" + svcHost + "），模型：" + model.ifBlank { "默认" }
            AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("开发者模式") },
                text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("启用（由你自己配置发给 AI 的内容）", modifier = Modifier.weight(1f)); Switch(on, { on = it })
                    }
                    if (on) {
                        Text("系统提示词（已填入现在的人设，直接改）", style = MaterialTheme.typography.labelLarge)
                        OutlinedTextField(v, { v = it.take(PersonaStore.MAX_CUSTOM) }, minLines = 5, maxLines = 12, modifier = Modifier.fillMaxWidth())
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("附带 FDS 工具说明")
                                Text("关掉后只发你写的提示词；工具还在，但 AI 可能不太会用。权限不受影响。", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(docs, { docs = it })
                        }
                        Text("API 参数（留空 = 用默认）", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                        OutlinedTextField(model, { model = it.take(120) }, label = { Text("模型名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(temp, { temp = it.take(6) }, label = { Text("temperature") }, singleLine = true, modifier = Modifier.weight(1f))
                            OutlinedTextField(topP, { topP = it.take(6) }, label = { Text("top_p") }, singleLine = true, modifier = Modifier.weight(1f))
                        }
                        OutlinedTextField(maxT, { maxT = it.take(8) }, label = { Text("最大输出 token") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(extra, { extra = it.take(4000) }, label = { Text("其他参数（JSON 格式，可不填）") }, minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth())
                        // 1.9.211：说清发到哪个服务、用哪个模型；参数不合法直接报错
                        Text(if (svc == null) "这个智能体用网页版：API 参数不生效，只有提示词生效。"
                            else "会发到：" + dest,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        for (x in probs) Text("• " + x, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                } },
                confirmButton = { TextButton(enabled = !on || probs.isEmpty(), onClick = {
                    sheet = ""
                    val text = v; val o = on; val d = docs
                    val fields = mapOf("model" to model, "temperature" to temp, "top_p" to topP, "max_tokens" to maxT, "extra" to extra)
                    SensitiveConfirm.request(c, "保存开发者模式",
                        "「" + name + "」" + (if (o) "以后按你配置的提示词和 API 参数做事，发到：" + dest else "恢复用人设") + "。确认是你本人操作。",
                        action = { ps.devMode = o; ps.customSystem = if (o) text else ""; ps.toolsDoc = d; fields.forEach { (k, x) -> ps.setApiField(k, x) }; "已保存" },
                        onResult = { r -> msg = "开发者模式：" + r; custom = ps.activeCustom; apply() })
                }) { Text("验证并保存") } },
                dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
        }
        "delete" -> AlertDialog(onDismissRequest = { sheet = "" }, title = { Text("删除「" + name + "」？") },
            text = { Text("它的聊天记录和人设会一起删掉。") },
            confirmButton = { TextButton(onClick = {
                sheet = ""
                if (Characters.delete(c, prefs, id)) { AgentAvatars.clear(c, id); onDone() } else msg = "正在用的智能体不能删，先切到别的"
            }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { sheet = "" }) { Text("取消") } })
    }
}

@Composable
private fun SetRow(title: String, value: String, onClick: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable { onClick() } else it }
        .padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(1f).padding(start = 16.dp))
        if (onClick != null) Text("  ›", color = MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun OptionRow(title: String, opts: List<String>, sel: Int, onSel: (Int) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Column {
            opts.forEachIndexed { i, o -> Row(Modifier.fillMaxWidth().clickable { onSel(i) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(sel == i, { onSel(i) }); Text(o) } }
        }
    }
}
