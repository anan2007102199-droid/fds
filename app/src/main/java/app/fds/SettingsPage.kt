package app.fds

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Scaffold
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import app.fds.core.ai.Providers
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.tools.screen.FdsAccessibilityService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** “设置”页（从 MainActivity 的 HomeScreen 拆出来）。打开别的页面、清空记忆、悬浮球和语音这些还是主界面来做。 */
@Composable
internal fun SettingsPage(
    a11yOn: Boolean, overlayGranted: Boolean, refreshTick: Int, ballOn: Boolean, voiceOn: Boolean,
    memoryCount: () -> Int, onOpen: (String) -> Unit, onClearMemory: () -> Unit,
    onCompanion: (Boolean) -> Unit, onBall: (Boolean) -> Unit, onVoice: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var showBench by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    // 右上角齿轮：展开全部设置；平时只显示常用四项
    var showAll by remember { mutableStateOf(false) }
    PageHeader("我的", if (showAll) "全部设置" else "模型、文件与设置", "idle") {
        androidx.compose.material3.FilledTonalIconButton(onClick = { showAll = !showAll }, modifier = Modifier.size(48.dp)) {
            androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Settings, contentDescription = "设置")
        }
    }
    // 需要你处理的事排最前：结果不明的文件操作、没开的关键权限（都没有就不显示）
    UnresolvedFileOpsSection()
    var search by remember { mutableStateOf("") }
    val term = search.trim()
    fun matches(words: String) = words.contains(term, ignoreCase = true)
    androidx.compose.material3.OutlinedTextField(search, { search = it }, singleLine = true,
        placeholder = { Text("搜索设置，例如插件、权限、更新") },
        trailingIcon = { if (search.isNotEmpty()) TextButton(onClick = { search = "" }) { Text("清空") } },
        modifier = Modifier.fillMaxWidth())
    val sections = mutableListOf<Triple<String, List<Entry>, String>>()
    fun collectSection(title: String, entries: List<Entry>, hint: String = "") {
        val hits = entries.filter { matches(title + " " + it.title + " " + it.status) }
        if (hits.isNotEmpty()) sections.add(Triple(title, hits, hint))
    }
    val permissions = matches("系统状态 权限 悬浮窗 无障碍 读屏 后台运行")
    if (term.isEmpty() && permissions && (!a11yOn || !overlayGranted)) {
        Text("按需开启手机功能", style = MaterialTheme.typography.titleSmall)
        if (!a11yOn) TextButton(onClick = { app.fds.tools.screen.A11yHealth.openSettings(context) }) {
            Text("读屏与点击 · 设置无障碍服务")
        }
        if (!overlayGranted) TextButton(onClick = {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
        }) { Text("悬浮球与确认框 · 设置悬浮窗") }
    }
    val I = androidx.compose.material.icons.Icons.Outlined
    var askClear by remember { mutableStateOf(false) }
    val memCount = remember(askClear) { memoryCount() }
    // 1.9.81：最重要的设置放最上面——AI 动你东西时怎么兜底
    var showUndo by remember { mutableStateOf(false) }
    // 1.9.92：换 AI、换钥匙（API Key）是最常找的设置，以前只能点工作台顶上的小字进去，没人找得到
    var showWallet by remember { mutableStateOf(false) }
    // 1.9.110：fds.open 直达钱包 / 撤回
    val navSub = FdsNav.sub.value
    androidx.compose.runtime.LaunchedEffect(navSub) {
        when (navSub) {
            "wallet" -> { showWallet = true; FdsNav.sub.value = null }
            "undo" -> { showUndo = true; FdsNav.sub.value = null }
        }
    }
    // 1.9.156：AI 做出来的文件放到显眼的地方（以前藏在工具箱里，找不到）
    var showFiles by remember { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    var showOpt by remember { mutableStateOf(false) }
    var showMods by remember { mutableStateOf(false) }
    var showStorage by remember { mutableStateOf(false) }
    collectSection("文件与数据", listOf(
        Entry(I.List, "我的文件", remember(showFiles) {
            val my = try { java.io.File(context.filesDir, "userfiles").listFiles()?.count { it.isFile } ?: 0 } catch (e: Throwable) { 0 }
            val ws = try { workspaceFiles(java.io.File(context.filesDir, "code_ws")).size } catch (e: Throwable) { 0 }
            "文件 $my 个 · 工作区 $ws 个"
        }) { showFiles = true },
        Entry(I.Edit, "直接改手机文件", "不复制到工作区，改前看差异，随时撤回") { showEdit = true },
        Entry(I.Refresh, "撤回改动与备份", remember(showUndo) {
            val n = try { UndoLog.load(context).count { !it.undone } } catch (e: Throwable) { 0 }
            val lim = UndoLog.LIMIT_CHOICES.firstOrNull { it.first == UndoLog.limitMb(context) }?.second ?: "自动"
            "$n 条可撤回 · 备份上限：$lim"
        }) { showUndo = true },
        Entry(I.Build, "存储占用与上限", "看 FDS 各部分占了多少、一键清理、自己定上限") { showStorage = true }
    ), "AI 存的清单、表格、代码都在这里")
    PopPanel(visible = showFiles, onDismiss = { showFiles = false }) { MyFilesPanel() }
    PopPanel(visible = showEdit, onDismiss = { showEdit = false }) { PhoneEditPanel() }
    PopPanel(visible = showMods, onDismiss = { showMods = false }) { ModulesPanel() }
    PopPanel(visible = showOpt, onDismiss = { showOpt = false }) { OptionalFeaturesPanel { id, on -> if (id == "companion") onCompanion(on) } }
    // 1.9.165：存储与数据——占了多少、在哪、上限多少，都由用户看和定
    PopPanel(visible = showStorage, onDismiss = { showStorage = false }) { StorageCard() }
    collectSection("AI 模型", listOf(
        Entry(I.Lock, "钥匙钱包 · API 密钥", remember(showWallet) { "有 " + KeyWallet.load(context).size + " 把钥匙 · 切换、查余额、添加" }) { showWallet = true },
        Entry(I.Star, "AI 模型与接入", remember(showWallet) { try { currentAiLabel(context, (context.applicationContext as FdsApp).core) } catch (e: Throwable) { "" } }) { onOpen("model") },
        // 公测版关闭外部连接（只是入口，执行层由安全内核封锁）
        Entry(I.Send, "外部 AI 连接", remember { app.fds.relay.relaySummary(context) }) { onOpen("relay") },
        Entry(I.Person, "AI 团队", remember { teamLabel(context) }) { onOpen("team") },
        Entry(I.Edit, "记忆", "人设、铁律、AI 记下的事") { onOpen("memory") }
    ), "余额不足、钥匙失效、想换一家 AI，都在这里")
    PopPanel(visible = showWallet, onDismiss = { showWallet = false }) { KeyWalletPanel() }
    PopPanel(visible = showUndo, onDismiss = { showUndo = false }) { UndoPanel() }
    // 1.9.97：原来行动页「更多」里的入口，按用途归到这里
    collectSection("工作流与开发", listOf(
        Entry(I.PlayArrow, "工作流", remember { app.fds.Workflows.load(context).size.let { if (it == 0) "把常做的事存成模板" else "$it 个模板" } }) { onOpen("wf") },
        Entry(I.Create, "我的工具", "AI 为你制作的小工具") { onOpen("webtools") },
        Entry(I.Share, "GitHub", remember { if (app.fds.core.ai.KeyVault(context).hasKey(app.fds.tools.dev.GitHub.SLOT)) "已连接" else "未连接" }) { onOpen("gh") },
        Entry(I.Add, "无电脑构建应用", "新建仓库，由 GitHub 云端编译") { onOpen("starter") },
        // 公测版关闭代码执行：不显示编程环境入口
        *(if (BuildConfig.FDS_PUBLIC_BETA) emptyArray<Entry>() else arrayOf(Entry(I.Build, "编程环境与开发模式", "代码检查、Python 扩展包，开发模式开关") { onOpen("env") }))
    ), "让 AI 做出能留下来的东西")
    collectSection("手机控制", listOf(
        Entry(I.Lock, "高级权限", "Shizuku / Root") { onOpen("shizuku") },
        Entry(I.Lock, "控制权限", "完全控制、应用黑白名单、文件访问") { onOpen("toolbox") },
        Entry(I.Build, "插件与扩展", remember(showMods) { if (app.fds.local.LocalLlm.installed(context)) "本地推理已安装 · 导入或制作扩展" else "本地推理未安装 · 导入或制作扩展" }) { showMods = true }
    ), "AI 在这台手机上能做什么")
    var authOn by remember { mutableStateOf(app.fds.update.SensitiveAuth.enabled(context)) }
    var authMsg by remember { mutableStateOf("") }
    collectSection("隐私与安全", listOf(
        Entry(I.Lock, "敏感确认用指纹或锁屏",
            when {
                authMsg.isNotBlank() -> authMsg
                !app.fds.update.SensitiveAuth.secure(context) -> "这台手机没设锁屏 · 点确认即可"
                authOn -> "已开 · 安装更新、覆盖文件等要验证 · 点一下关闭"
                else -> "已关 · 点确认即可 · 点一下打开"
            }) {
            // 没设锁屏时开关不可改：免得以后设了锁屏却还处在「关闭验证」
            if (!app.fds.update.SensitiveAuth.secure(context)) authMsg = "这台手机没设锁屏，确认时点「确认」即可；设了锁屏后默认会要验证"
            else if (authOn) app.fds.update.SensitiveConfirm.request(context, "关闭敏感确认的身份验证",
                "关闭后，安装更新、覆盖手机文件等敏感操作只需在确认页点「确认」，不再验证指纹或锁屏。拿到你手机的人也能确认。",
                { prefs.edit().putBoolean(app.fds.update.SensitiveAuth.KEY, false).commit(); "已关闭" },
                { r -> authMsg = r; authOn = app.fds.update.SensitiveAuth.enabled(context) })
            else { prefs.edit().putBoolean(app.fds.update.SensitiveAuth.KEY, true).apply(); authOn = true; authMsg = "" }
        },
        Entry(I.Lock, "隐私", "敏感词、聊天走云端还是本地") { showPrivacy = true },
        Entry(I.Lock, "本地安全控制中心（实验）", "设备身份、实验授权与紧急停止") {
            context.startActivity(android.content.Intent(context, app.fds.relay.LocalSecurityActivity::class.java))
        },
        Entry(I.Person, "账号、安全与备份", remember { if (app.fds.account.CloudAccount.loggedIn(context)) "已登录 · 锁屏、导出和恢复" else "恢复码账号 · 锁屏、导出和恢复" }) { onOpen("account") }
    ), "你的数据都在这台手机上")
    PrivacyPanel(showPrivacy) { showPrivacy = false }
    if (askClear) AlertDialog(
        onDismissRequest = { askClear = false },
        title = { Text("清空记忆？") },
        text = { Text("长期记忆全部存在这台手机上，换 AI 公司也不会丢。清空会忘掉近期对话、所有往事和 AI 记下的关于你的事，不能恢复。你自己写的铁律会保留。") },
        confirmButton = { TextButton(onClick = {
            onClearMemory(); askClear = false
        }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { askClear = false }) { Text("取消") } }
    )
    var showCaps by remember { mutableStateOf(false) }
    var showCheck by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(navSub) {
        when (navSub) {
            "selfcheck" -> { showCheck = true; FdsNav.sub.value = null }
            "caps" -> { showCaps = true; FdsNav.sub.value = null }
        }
    }
    collectSection("帮助", listOf(
        Entry(I.Info, "FDS 能做什么", "能做、不做、还在预览的，如实写明") { showCaps = true },
        Entry(I.Build, "一键自检", "AI 钥匙、读屏、文件、撤回、安全闸是否正常") { showCheck = true },
        Entry(I.PlayArrow, "新手引导", "") { onOpen("onboarding") },
        Entry(I.List, "日志", "AI 每一步做了什么") { onOpen("log") },
        Entry(I.Info, "关于", "版本、分享 FDS、反馈问题") { onOpen("about") },
        Entry(I.Info, "能力测试", remember { Bench.lastLine(context) }) { onOpen("bench") }
    ))
    PopPanel(visible = showBench, onDismiss = { showBench = false }) { BenchPanel() }
    PopPanel(visible = showCaps, onDismiss = { showCaps = false }) { CapabilityPanel() }
    PopPanel(visible = showCheck, onDismiss = { showCheck = false }) { SelfCheckPanel() }
    var expanded by remember { mutableStateOf("") }
    if (term.isNotEmpty()) {
        for ((title, items) in sections) EntryGroup(title, items)
    } else {
        val favorites = listOf("AI 模型与接入", "插件与扩展", "我的文件", "控制权限")
        val all = sections.flatMap { it.second }
        EntryGroup("常用", favorites.mapNotNull { name -> all.firstOrNull { it.title == name } })
        if (!showAll) TextButton(onClick = { showAll = true }) { Text("全部设置 ›") }
        if (showAll) FdsCard {
            for ((title, items) in sections) {
                val rest = items.filterNot { it.title in favorites }
                if (rest.isEmpty()) continue
                val open = expanded == title
                val label = when (title) {
                    "AI 模型" -> "密钥、连接与记忆"
                    "手机控制" -> "高级权限 · Shizuku / Root"
                    "文件与数据" -> "文件编辑、备份与存储"
                    else -> title
                }
                Row(Modifier.fillMaxWidth().clickable {
                    if (rest.size == 1) rest.first().onClick()
                    else expanded = if (open) "" else title
                }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Text(if (open) "收起" else "›", color = MaterialTheme.colorScheme.primary)
                }
                if (open) for (item in rest) {
                    Column(Modifier.fillMaxWidth().clickable { item.onClick() }.padding(start = 16.dp, top = 9.dp, bottom = 9.dp)) {
                        Text(item.title, style = MaterialTheme.typography.bodyMedium)
                        if (item.status.isNotBlank()) Text(item.status, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    val look = matches("外观 主题 配色 皮肤")
    val updates = matches("版本 更新 公告 检查升级")
    val common = matches("常用 悬浮球 语音输入 长按")
    val token = matches("Hugging Face 令牌 hf_")
    val limits = matches("任务限制 步数 时间 分钟")
    val appearance = matches("外观 动画 背景 头像 省电")
    val clearMemory = matches("清空记忆")
    if (sections.isEmpty() && !listOf(permissions, look, updates, common, token, limits, appearance, clearMemory).any { it })
        Text("没有找到相关设置，试试更短的关键词。")

    if (updates) FdsCard {
        UpdateCard()
        TextButton(onClick = { onOpen("notes") }) { Text("更新公告（看每个版本改了什么）") }
    }
    var more by remember { mutableStateOf(false) }
    if (term.isEmpty() && showAll) TextButton(onClick = { more = !more }) { Text(if (more) "收起设置" else "外观、悬浮球与更多设置") }
    if (term.isEmpty() && !more) return
    if (look) LookPicker()
    if (common) FdsCard {
        Text("常用", style = MaterialTheme.typography.titleMedium)
        // 1.9.193：陪伴移出常用设置，只在「可选功能」里开关；之后整个做成可下载模块
        SwitchRow("悬浮球（在别的应用里也能叫${PersonaStore.shown}）", ballOn) { onBall(it) }
        if (ballOn) SwitchRow("长按${PersonaStore.shown}说话（语音输入）", voiceOn) { onVoice(it) }
    }

    if (token) FdsCard {
        val vault = remember { app.fds.core.ai.KeyVault(context) }
        var hasHf by remember { mutableStateOf(vault.hasKey(app.fds.tools.ext.WebCallTool.HF_SLOT)) }
        var hfText by remember { mutableStateOf("") }
        TitleHint("Hugging Face 令牌（可选）", "AI 会自己去 Hugging Face 找免费的开源工具（3D、去背景、放大……）。不填也能用，填了免费额度更多。令牌只加密存在这台手机上，AI 看不到，只在访问 Hugging Face 时带上。")
        if (hasHf) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("已保存", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { vault.clear(app.fds.tools.ext.WebCallTool.HF_SLOT); hasHf = false }) { Text("清除") }
        } else {
            androidx.compose.material3.OutlinedTextField(value = hfText, onValueChange = { hfText = it.trim() }, label = { Text("hf_ 开头的令牌") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            TextButton(enabled = hfText.startsWith("hf_"), onClick = { vault.save(hfText, app.fds.tools.ext.WebCallTool.HF_SLOT); hfText = ""; hasHf = true }) { Text("保存") }
        }
    }
    if (clearMemory) EntryGroup("不常用", listOf(
        Entry(I.Delete, "清空记忆", "本机记着 $memCount 条") { askClear = true }
    ))
    var maxStepsText by remember { mutableStateOf(prefs.getInt("max_steps", 0).toString()) }
    var maxMinText by remember { mutableStateOf(prefs.getInt("max_minutes", 0).toString()) }
    if (limits) FdsCard {
        TitleHint("任务限制", "默认不限制：AI 想做多久、做多少步都行，直到做完或你点${PersonaStore.shown}停止。想控制费用的话，可以在这里设上限；0 表示不限制。步数越多越费 token。")
        androidx.compose.material3.OutlinedTextField(
            value = maxStepsText,
            onValueChange = { v ->
                val d = v.filter { it.isDigit() }.take(4)
                maxStepsText = d
                prefs.edit().putInt("max_steps", d.toIntOrNull() ?: 0).apply()
            },
            label = { Text("每个任务最多执行多少步（0 = 不限制）") },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        androidx.compose.material3.OutlinedTextField(
            value = maxMinText,
            onValueChange = { v ->
                val d = v.filter { it.isDigit() }.take(4)
                maxMinText = d
                prefs.edit().putInt("max_minutes", d.toIntOrNull() ?: 0).apply()
            },
            label = { Text("每个任务最长运行多少分钟（0 = 不限制）") },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
    }
    if (appearance) FdsCard {
    Text("外观细节", style = MaterialTheme.typography.titleMedium)
    SwitchRow("背景慢慢动（圆弧、星星、菱形轻轻变化；关掉更省电）", Backdrop.motion.value) { Backdrop.set(context, it) }
    var avatarOn by remember { mutableStateOf(prefs.getBoolean(Avatar.KEY, true)) }
    SwitchRow("界面里显示${PersonaStore.shown}（页面顶上的小头像和问候）", avatarOn) {
    avatarOn = it
    prefs.edit().putBoolean(Avatar.KEY, it).apply()
    }


    }
    if (permissions) SectionTitle("系统状态")
    if (permissions) FdsCard {
    val a11yBroken = remember(refreshTick, a11yOn) { !a11yOn && app.fds.tools.screen.A11yHealth.state(context) == app.fds.tools.screen.A11yHealth.BROKEN }
    Text("读屏幕（无障碍服务）：" + if (a11yOn) "已开启" else if (a11yBroken) "出故障了（关掉再打开就好）" else "未开启")
    if (!a11yOn) {
    if (!a11yBroken) Text("开启后，系统可能提示“受限制的设置”，需先到 设置 → 应用 → FDS → 右上角⋮ → 允许受限制的设置。")
    TextButton(onClick = {
    app.fds.tools.screen.A11yHealth.openSettings(context)
    }) { Text(if (a11yBroken) "去关掉再打开" else "去开启") }
    }
    Text("后台运行权限（悬浮窗）：" + if (overlayGranted) "已授予" else "未授予")
    if (!overlayGranted) {
    TextButton(onClick = {
    context.startActivity(
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.packageName)
        )
    )
    }) { Text("去授予") }
    }

    }
}
