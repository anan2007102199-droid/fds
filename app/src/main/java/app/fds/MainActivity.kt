package app.fds

import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.PlayArrow
import android.Manifest
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.Add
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

class MainActivity : ComponentActivity() {
    private val fdsApp by lazy { application as FdsApp }
    private var overlayGranted by mutableStateOf(false)
    private var a11yOn by mutableStateOf(false)
    private var resumeTick by mutableStateOf(0)
    private var locked by mutableStateOf(false)
    private var leftAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        locked = app.fds.account.AppLock.isOn(this)
        if (intent?.getBooleanExtra("wf_open", false) == true) app.fds.WorkflowRuns.pendingOpen.value = true
        FdsNav.take(intent)
        if (locked) window.decorView.post { unlock() }
        Look.load(this)
        setContent {
            FdsTheme {
                run {
                    if (locked) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("FDS 已锁定", style = MaterialTheme.typography.headlineMedium)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { unlock() }) { Text("解锁") }
                        }
                    } else {
                        HomeScreen(fdsApp.core, fdsApp.runner, fdsApp.log, overlayGranted, a11yOn, resumeTick)
                    }
                }
            }
        }
    }

    private fun unlock() {
        app.fds.account.AppLock.prompt(this, "解锁 FDS", { locked = false }, { })
    }

    override fun onStop() {
        super.onStop()
        leftAt = System.currentTimeMillis()
    }

    override fun onStart() {
        super.onStart()
        if (app.fds.account.AppLock.isOn(this) && !locked && leftAt > 0 && System.currentTimeMillis() - leftAt > 30_000) {
            locked = true
            unlock()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("wf_open", false)) app.fds.WorkflowRuns.pendingOpen.value = true
        FdsNav.take(intent)
    }

    override fun onPause() {
        StallWatch.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        StallWatch.start(fdsApp)
        overlayGranted = Settings.canDrawOverlays(this)
        a11yOn = FdsAccessibilityService.instance != null
        resumeTick++
        // Bring the floating ball back after the app was restarted.
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("ball", false) && overlayGranted) {
            startForegroundService(Intent(this, FloatingBallService::class.java))
        }
        // 外部 AI 连接开关开着就自动连上：以前必须点进「外部 AI 连接」页才会启动，被系统杀掉后也不会回来
        if (prefs.getBoolean(app.fds.relay.RelayService.KEY_ON, false) && app.fds.relay.RelayService.status == "没开")
            try { app.fds.relay.RelayService.start(this) } catch (e: Exception) { }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // 1.9.102：开关先问一句再改，改完提示一下
    val c = LocalContext.current
    val confirm = rememberConfirm()
    val name = shortName(label)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = { on ->
            confirm.ask(if (on) "开启「$name」？" else "关闭「$name」？", label) {
                onChange(on)
                done(c, (if (on) "已开启：" else "已关闭：") + name)
            }
        })
    }
}

private fun nowText(): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

@Composable
fun HomeScreen(
    core: FdsCore,
    runner: AgentRunner,
    activityLog: ActivityLog,
    overlayGranted: Boolean,
    a11yOn: Boolean,
    refreshTick: Int = 0
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var log by remember { mutableStateOf(listOf<String>()) }
    var providerId by remember { mutableStateOf(prefs.getString("provider", "deepseek") ?: "deepseek") }
    var hasKey by remember { mutableStateOf(core.keyVault.hasKey(Providers.slot(providerId))) }
    var tab by remember { mutableStateOf(0) }
    var chatOpen by remember { mutableStateOf(false) }
    var groupOpen by remember { mutableStateOf<String?>(null) }
    var noteEntry by remember { mutableStateOf(app.fds.Changelog.unseen(context)) }
    var showAllNotes by remember { mutableStateOf(false) }
    noteEntry?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { app.fds.Changelog.markSeen(context); noteEntry = null },
            title = { Text("更新公告 · v" + e.version) },
            text = { Column(modifier = Modifier.verticalScroll(rememberScrollState())) { e.lines.forEach { Text("· $it", style = MaterialTheme.typography.bodyMedium) } } },
            confirmButton = { TextButton(onClick = { app.fds.Changelog.markSeen(context); noteEntry = null }) { Text("知道了") } },
            dismissButton = { TextButton(onClick = { app.fds.Changelog.markSeen(context); noteEntry = null; showAllNotes = true }) { Text("历史公告") } }
        )
    }
    if (showAllNotes) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showAllNotes = false },
            title = { Text("更新公告") },
            text = { Column(modifier = Modifier.verticalScroll(rememberScrollState())) { Text(app.fds.Changelog.asText(app.fds.Changelog.recent()), style = MaterialTheme.typography.bodyMedium) } },
            confirmButton = { TextButton(onClick = { showAllNotes = false }) { Text("关闭") } }
        )
    }
    if (app.fds.WorkflowRuns.pendingOpen.value) {
        WorkflowResultDialog(
            onDismiss = { app.fds.WorkflowRuns.pendingOpen.value = false },
            onOpenTools = { tab = 4; app.fds.WorkflowRuns.pendingOpen.value = false }
        )
    }
    var tierTick by remember { mutableStateOf(0) }
    val tierNow = if (tierTick >= 0) Tiers.current(prefs) else ""
    var chatRoute by remember { mutableStateOf(prefs.getString("chat_route", "cloud") ?: "cloud") }
    val allFilesOk = remember(refreshTick) { app.fds.tools.files.FsGuard.hasAllFilesPermission() }
    var filesMode by remember { mutableStateOf(prefs.getString("files_mode", "off") ?: "off") }
    var filesDirs by remember { mutableStateOf(prefs.getStringSet("files_dirs", setOf("Download")) ?: setOf("Download")) }
    var allowWeb by remember { mutableStateOf(prefs.getBoolean("allow_web", true)) }
    var allowStage by remember { mutableStateOf(prefs.getBoolean("allow_stage", false)) }
    var aiSource by remember { mutableStateOf(prefs.getString("ai_source", "cloud") ?: "cloud") }
    var modelName by remember {
        val p = Providers.byId(providerId)
        mutableStateOf(prefs.getString(if (p.id == "deepseek") "model" else "model_" + p.id, p.defaultModel) ?: p.defaultModel)
    }
    val modelReady = when (aiSource) {
        "local" -> app.fds.local.LocalModels.selectedName(context) != null
        "web" -> (prefs.getString("web_site", "") ?: "").isNotBlank()
        else -> hasKey && modelName.isNotBlank()
    }
    var allowRead by remember { mutableStateOf(prefs.getBoolean("allow_read", false)) }
    var allowType by remember { mutableStateOf(prefs.getBoolean("allow_type", false)) }
    var allowTouch by remember { mutableStateOf(prefs.getBoolean("allow_touch", false)) }
    var ballOn by remember { mutableStateOf(prefs.getBoolean("ball", false)) }
    var voiceOn by remember {
        mutableStateOf(
            prefs.getBoolean("voice", false) &&
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var careOn by remember { mutableStateOf(prefs.getBoolean("care", false)) }
    var careMode by remember { mutableStateOf(prefs.getInt("care_mode", 1)) }
    var allowOcr by remember { mutableStateOf(prefs.getBoolean("allow_ocr", false)) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    var appReactOn by remember { mutableStateOf(prefs.getBoolean("app_react", false)) }
    var humanTouch by remember { mutableStateOf(prefs.getBoolean("human_touch", true)) }
    var workGlow by remember { mutableStateOf(prefs.getBoolean(WorkingGlow.KEY, true)) }
    var showMore by remember { mutableStateOf(false) }
    var showPerms by remember { mutableStateOf(false) }
    var allowSettings by remember { mutableStateOf(prefs.getBoolean("allow_settings", false)) }
    var allowClipboard by remember { mutableStateOf(prefs.getBoolean("allow_clipboard", false)) }
    var allowNotif by remember { mutableStateOf(prefs.getBoolean("allow_notif", false)) }
    fun applyTier(id: String) {
        if (id.isNotEmpty()) Tiers.apply(prefs, id)
        tierTick++
        allowRead = prefs.getBoolean("allow_read", false)
        allowType = prefs.getBoolean("allow_type", false)
        allowTouch = prefs.getBoolean("allow_touch", false)
        allowOcr = prefs.getBoolean("allow_ocr", false)
        allowSettings = prefs.getBoolean("allow_settings", false)
        allowClipboard = prefs.getBoolean("allow_clipboard", false)
        allowNotif = prefs.getBoolean("allow_notif", false)
        allowWeb = prefs.getBoolean("allow_web", true)
        allowStage = prefs.getBoolean("allow_stage", false)
        filesMode = prefs.getString("files_mode", "off") ?: "off"
        if (id.isNotEmpty() && (id == Tiers.FULL || id == Tiers.ALL) && !app.fds.tools.files.FsGuard.hasAllFilesPermission()) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))
                )
            } catch (e: Exception) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
    val writeSettingsOk = remember(refreshTick) { Settings.System.canWrite(context) }
    val dndOk = remember(refreshTick) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
            .isNotificationPolicyAccessGranted
    }
    val notifOk = remember(refreshTick) {
        (Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: "")
            .contains(context.packageName)
    }
    var showLog by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var showAccount by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showBench by remember { mutableStateOf(false) }
    var showUndo by remember { mutableStateOf(false) }
    var showRitual by remember { mutableStateOf(false) }
    var showProjects by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    var showJournal by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(!prefs.getBoolean("onboarded", false)) }
    var termsOk by remember { mutableStateOf(prefs.getBoolean("terms_ok", false)) }
    var showPersona by remember { mutableStateOf(false) }
    var charTick by remember { mutableStateOf(0) }
    var showModel by remember { mutableStateOf(false) }
    var showWebTools by remember { mutableStateOf(false) }
    var showShizuku by remember { mutableStateOf(false) }
    // 1.9.97：弹窗入口提到外层，「我的」「记录」页也能打开（以前只在行动页的「更多」里）
    var conn by remember { mutableStateOf("") }
    var logText by remember { mutableStateOf("") }
    var lastTask by remember { mutableStateOf(runner.currentGoal) }
    var goal by remember { mutableStateOf("") }
    var aiRunning by remember { mutableStateOf(runner.running) }
    var aiAnswer by remember { mutableStateOf(if (runner.running) "" else runner.lastResult) }
    // 界面切到后台再回来时可能被系统重建：以后台真正在跑的任务为准，每秒对一次
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val r = runner.running
            if (r && !aiRunning) {
                aiRunning = true
                if (lastTask.isEmpty()) lastTask = runner.currentGoal
                aiAnswer = ""
            } else if (!r && aiRunning) {
                aiRunning = false
                if (aiAnswer.isEmpty()) aiAnswer = runner.lastResult
            }
            kotlinx.coroutines.delay(1000)
        }
    }
    // 1.9.110：fds.open 直达某一页（AI 不用回桌面找图标、点底栏）
    val navReq = FdsNav.pending.value
    androidx.compose.runtime.LaunchedEffect(navReq) {
        val w = navReq ?: return@LaunchedEffect
        FdsNav.pending.value = null
        // 1.9.121：先关掉已经打开的面板（以前开着日志时直达行动页跳不过去）
        showLog = false; showBench = false; showModel = false; showMemory = false; showAbout = false
        showWebTools = false; showShizuku = false; conn = ""
        when (w) {
            "act" -> tab = 0
            "chat" -> tab = 6
            "records" -> tab = 8
            "term" -> tab = 7
            "me", "wallet", "undo", "selfcheck", "caps" -> tab = 3
            "toolbox" -> tab = 4
            "bench" -> { tab = 3; showBench = true }
            "model" -> { tab = 3; showModel = true }
            "memory" -> { tab = 3; showMemory = true }
            "about" -> { tab = 3; showAbout = true }
            "webtools" -> { tab = 3; showWebTools = true }
            "shizuku" -> { tab = 3; showShizuku = true }
            "log" -> { tab = 3; logText = activityLog.readAll(); showLog = true }
            "team", "relay", "wf", "env", "gh", "demo" -> { tab = 3; conn = w }
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    var personalTick by remember { mutableStateOf(0) }
    val personalLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { personalTick++ }

    /** Tells the floating assistant the care-reminder settings changed (it picks a new random time). */
    fun careChanged() {
        if (ballOn && overlayGranted) {
            context.startForegroundService(
                Intent(context, FloatingBallService::class.java).setAction(FloatingBallService.ACTION_CARE_UPDATE)
            )
        }
    }

    fun restartBall() {
        if (ballOn && overlayGranted) {
            context.stopService(Intent(context, FloatingBallService::class.java))
            context.startForegroundService(Intent(context, FloatingBallService::class.java))
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        voiceOn = granted
        prefs.edit().putBoolean("voice", granted).apply()
        // The floating service needs a restart to be allowed to use the microphone in the background.
        if (granted) restartBall()
    }

    fun addLog(line: String) {
        log = listOf(nowText() + "  " + line) + log
    }

    fun setBall(on: Boolean) {
        if (on) {
            if (!overlayGranted) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.packageName)
                    )
                )
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            prefs.edit().putBoolean("ball", true).apply()
            ballOn = true
            context.startForegroundService(Intent(context, FloatingBallService::class.java))
        } else {
            prefs.edit().putBoolean("ball", false).apply()
            ballOn = false
            context.stopService(Intent(context, FloatingBallService::class.java))
        }
    }

    fun runAi(resume: String? = null, provider: String? = null): Boolean {
        val ui = Handler(Looper.getMainLooper())
        val task = resume ?: goal
        if (runner.running) {
            // 后台还在做上一个任务：不要再开新的，也不要把它当成失败
            aiRunning = true
            if (lastTask.isEmpty()) lastTask = runner.currentGoal
            android.widget.Toast.makeText(context, "AI 还在做：" + runner.currentGoal.take(30) + "。看“执行中”卡片，或先停止它", android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        if (provider != null) runner.relayTo = provider
        val started = runner.start(
            task = task,
            onEvent = { line -> ui.post { addLog(line) } },
            onDone = { answer ->
                ui.post {
                    aiAnswer = answer
                    aiRunning = false
                }
            }
        )
        if (started) {
            lastTask = task
            if (resume == null) goal = ""
            aiRunning = true
            aiAnswer = ""
        } else if (provider != null && runner.relayTo == provider) {
            runner.relayTo = null
        }
        return started
    }

    // 系统返回键：先关二级页面，再从其它标签回首页，最后才退出 App
    val anySub = showAccount || showAbout || showJournal || showFiles || showProjects || showRitual ||
        showMemory || showShizuku || showWebTools || showModel || showPersona || showLog || terminalOpen.value
    androidx.activity.compose.BackHandler(enabled = anySub || tab != 0) {
        when {
            terminalOpen.value -> terminalOpen.value = false
            showAccount -> showAccount = false
            showAbout -> showAbout = false
            showJournal -> showJournal = false
            showFiles -> showFiles = false
            showProjects -> showProjects = false
            showRitual -> showRitual = false
            showMemory -> showMemory = false
            showShizuku -> showShizuku = false
            showWebTools -> showWebTools = false
            showModel -> {
                showModel = false
                providerId = prefs.getString("provider", "deepseek") ?: "deepseek"
                hasKey = core.keyVault.hasKey(Providers.slot(providerId))
                val p = Providers.byId(providerId)
                modelName = prefs.getString(if (p.id == "deepseek") "model" else "model_" + p.id, p.defaultModel) ?: p.defaultModel
                aiSource = prefs.getString("ai_source", "cloud") ?: "cloud"
            }
            showPersona -> showPersona = false
            showLog -> showLog = false
            else -> tab = 0
        }
    }

    if (terminalOpen.value) {
        TerminalScreen(running = { runner.running }) { terminalOpen.value = false }
        return
    }
    if (showAccount) {
        AccountScreen(core) { showAccount = false }
        return
    }
    if (showAbout) {
        AboutScreen(activityLog) { showAbout = false }
        return
    }
    if (showJournal) {
        JournalScreen { showJournal = false }
        return
    }
    if (showFiles) {
        FilesScreen(
            canAsk = modelReady && !aiRunning,
            onAsk = { text ->
                goal = text
                showFiles = false
                tab = 0
                runAi()
            },
            onBack = { showFiles = false }
        )
        return
    }
    if (showProjects) {
        ProjectsScreen(
            canAsk = modelReady && !aiRunning,
            onAsk = { text ->
                goal = text
                showProjects = false
                tab = 0
                runAi()
            },
            onBack = { showProjects = false }
        )
        return
    }
    if (showRitual) {
        RitualScreen(
            canAsk = modelReady && !aiRunning,
            onAsk = { text ->
                goal = text
                showRitual = false
                tab = 0
                runAi()
            },
            onBack = { showRitual = false }
        )
        return
    }
    if (showMemory) {
        MemoryScreen(core.memory) { showMemory = false }
        return
    }
    if (showShizuku) {
        ShizukuScreen(
            canStartWizard = allowRead && allowTouch && modelReady && !aiRunning,
            onStartWizard = {
                goal = DevAuthWizard.GOAL
                showShizuku = false
                runAi()
            },
            onBack = { showShizuku = false }
        )
        return
    }
    if (showWebTools) {
        WebToolsScreen { showWebTools = false }
        return
    }
    if (showModel) {
        ModelScreen(core) {
            showModel = false
            providerId = prefs.getString("provider", "deepseek") ?: "deepseek"
            hasKey = core.keyVault.hasKey(Providers.slot(providerId))
            val p = Providers.byId(providerId)
            modelName = prefs.getString(if (p.id == "deepseek") "model" else "model_" + p.id, p.defaultModel) ?: p.defaultModel
            aiSource = prefs.getString("ai_source", "cloud") ?: "cloud"
        }
        return
    }
    if (showPersona) {
        androidx.compose.runtime.key(charTick) {
            PersonaScreen(
                core.persona,
                characters = { CharactersPanel(context.applicationContext as FdsApp) { charTick++ } }
            ) { showPersona = false }
        }
        return
    }
    if (showLog) {
        LogScreen(activityLog) { showLog = false }
        return
    }

    if (!termsOk || (showOnboarding && !showModel)) {
        OnboardingScreen(
            termsOk = termsOk,
            onTermsOk = {
                termsOk = true
                prefs.edit().putBoolean("terms_ok", true).apply()
            },
            modelReady = modelReady,
            a11yOn = a11yOn,
            overlayGranted = overlayGranted,
            screenOn = allowRead && allowType && allowTouch && allowOcr,
            onScreenSwitch = { on ->
                allowRead = on
                allowType = on
                allowTouch = on
                allowOcr = on
                prefs.edit()
                    .putBoolean("allow_read", on)
                    .putBoolean("allow_type", on)
                    .putBoolean("allow_touch", on)
                    .putBoolean("allow_ocr", on)
                    .apply()
            },
            canAiHelp = modelReady && a11yOn && overlayGranted && allowRead && allowTouch,
            aiRunning = aiRunning,
            onOpenModel = { showModel = true },
            onAiHelp = {
                goal = OnboardingWizard.GOAL
                runAi()
            },
            onTry = { t ->
                goal = t
                showOnboarding = false
                prefs.edit().putBoolean("onboarded", true).apply()
                runAi()
            },
            onFinish = {
                showOnboarding = false
                prefs.edit().putBoolean("onboarded", true).apply()
            },
            onUseWeb = { aiSource = "web"; prefs.edit().putString("ai_source", "web").apply() }
        )
        return
    }
    var companionOn by remember { mutableStateOf(prefs.getBoolean("companion_on", false)) }
    if (!companionOn && tab == 2) tab = 0
    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f)) {
                // 陪伴是可选功能：在 ⚙ 设置里打开后才出现在底部
                // 1.9.93：按用户要做的事组织——行动（下达、看进度）· 对话 · 记录（做过什么、改了哪些文件、撤回、终端）· 我的（AI 与钥匙、权限、设置）
                val items = buildList {
                    // 1.9.212：图标风格跟主题走（线条 / 实心），也能换成自己的图片
                    val filled = Themes.iconStyle == "filled"
                    add(Triple(if (filled) androidx.compose.material.icons.Icons.Filled.Home else androidx.compose.material.icons.Icons.Outlined.Home, "行动", 0))
                    add(Triple(if (filled) androidx.compose.material.icons.Icons.Filled.Email else androidx.compose.material.icons.Icons.Outlined.MailOutline, "对话", 6))
                    add(Triple(if (filled) androidx.compose.material.icons.Icons.Filled.List else androidx.compose.material.icons.Icons.Outlined.List, "记录", 8))
                    // 1.9.97：陪伴不再占底部一格（和 GPT、DeepSeek 商量后），开了的话在「我的」里进
                    add(Triple(if (filled) androidx.compose.material.icons.Icons.Filled.AccountCircle else androidx.compose.material.icons.Icons.Outlined.AccountCircle, "我的", 3))
                }
                for ((icon, label, idx) in items) {
                    NavigationBarItem(
                        selected = tab == idx || (idx == 0 && tab !in listOf(1, 2, 3, 4, 6, 7, 8)) || (idx == 8 && tab in listOf(1, 7)) || (idx == 3 && tab in listOf(2, 4)),
                        onClick = { tab = idx },
                        icon = { NavIcon(icon, label, idx) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { inner ->
        // 换页：旧页面先轻轻淡下去、往下沉一点；看不见的时候再换成新页面（新页面排版最费劲的那一下藏在这里），
        // 等它排好了，再从下面浮上来、慢慢显出。动画时只改透明度和位置，不重新排版，所以顺。
        val pageScroll = rememberScrollState()
        val pageIn = remember { androidx.compose.animation.core.Animatable(1f) }
        var shownTab by remember { mutableStateOf(tab) }
        androidx.compose.runtime.LaunchedEffect(tab) {
            if (tab == shownTab) { pageIn.animateTo(1f, androidx.compose.animation.core.tween(200)); return@LaunchedEffect }
            pageIn.animateTo(0f, androidx.compose.animation.core.tween(130, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            shownTab = tab
            pageScroll.scrollTo(0)
            // 等新页面排好、第一批数据读完（几帧），再让它出来
            repeat(3) { androidx.compose.runtime.withFrameNanos { } }
            pageIn.animateTo(1f, androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f)))
        }
        // 1.9.34：键盘只由这里统一让位（清单里固定 adjustNothing，系统不推不缩）。
        // consumeWindowInsets(inner) 让 imePadding 自动扣掉底部导航栏已经留的那截，不会顶高
        if (shownTab == 6 || shownTab == 7) Box(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().graphicsLayer { val v = pageIn.value; alpha = v; translationY = (1f - v) * 14.dp.toPx() }) {
            // 1.9.196：对话页先显示智能体列表，点一个进入私聊
            if (shownTab == 6 && groupOpen != null) GroupChatPage(groupOpen!!) { groupOpen = null }
            else if (shownTab == 6 && !chatOpen) ChatListPage(busy = aiRunning, onOpen = { id ->
                val fa = context.applicationContext as FdsApp
                if (Characters.switch(fa, id)) chatOpen = true
                else android.widget.Toast.makeText(context, "有任务正在进行，做完再切", android.widget.Toast.LENGTH_SHORT).show()
            }, onOpenGroup = { gid -> groupOpen = gid })
            else if (shownTab == 6) ChatPage(aiRunning, lastTask, aiAnswer, modelReady,
                onSend = { t -> goal = t; runAi() }, onStop = { runner.cancel() }, onOpenWork = { tab = 0 },
                navSpace = inner.calculateBottomPadding(), onBack = { chatOpen = false })
            else TerminalScreen(running = { runner.running }, embedded = true) { tab = 8 }
        } else Column(
            modifier = Modifier
                .padding(inner)
                .consumeWindowInsets(inner)
                .imePadding()
                .graphicsLayer {
                    val v = pageIn.value
                    alpha = v
                    translationY = (1f - v) * 14.dp.toPx()
                    val sc = 0.985f + 0.015f * v
                    scaleX = sc
                    scaleY = sc
                }
                .padding(horizontal = 20.dp)
                .verticalScroll(pageScroll),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            when (shownTab) {
                0 -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MoonMark(34.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f).clickable { showModel = true }) {
                            Text("FDS", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                                letterSpacing = androidx.compose.ui.unit.TextUnit(4f, androidx.compose.ui.unit.TextUnitType.Sp))
                            Text(
                                "✦ " + remember(refreshTick, showModel, aiSource) { currentAiLabel(context, core) },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                        // 1.9.101：去掉顶上的「⚙ 设置」——和底部「我的」重复
                    }
                    CrashNotice()
                    A11yFixCard(refreshTick)
                    val unfinished = remember(refreshTick, aiRunning, shownTab) { if (aiRunning || runner.running) null else app.fds.Checkpoint.load(prefs) }
                    unfinished?.let { u ->
                        var gone by remember(u) { mutableStateOf(false) }
                        if (!gone) Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("⏸ 上次的任务没做完", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(u.goal.take(80), style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "做到第 ${u.count} 步 · " + (if (u.paused) "暂停中" else "被中断了") + (if (u.by.isNotBlank()) " · 上次用的：" + u.by else ""),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                val risky = app.fds.Checkpoint.sideEffects(u)
                                if (risky.isNotEmpty()) Text("已做过的有副作用的步骤：" + risky.size + " 个，继续时不会重复", style = MaterialTheme.typography.bodySmall)
                                if (u.pending.isNotBlank()) Text("中断时正在执行：" + u.pending + "。不确定是否完成，继续时会先检查，不直接重做。", style = MaterialTheme.typography.bodySmall)
                                val confirm = rememberConfirm()
                                var undoMsg by remember(u) { mutableStateOf("") }
                                var undoTick by remember(u) { mutableStateOf(0) }
                                val undoIds = remember(u, undoTick) { UndoLog.taskEntries(context).map { it.id }.toSet() }
                                val undoN = undoIds.size
                                fun resumeTask(id: String? = null, name: String? = null) {
                                    if (app.fds.Checkpoint.load(prefs) != u) {
                                        undoMsg = "任务状态已变化，请重新打开行动页"
                                        return
                                    }
                                    gone = runAi(app.fds.Checkpoint.resumePrompt(u, name), id)
                                    if (!gone) undoMsg = "未能启动，已保留进度，请稍后重试"
                                }
                                if (undoMsg.isNotEmpty()) Text(undoMsg, style = MaterialTheme.typography.bodySmall)
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton(onClick = { resumeTask() }) { Text("继续") }
                                    var relayMenu by remember { mutableStateOf(false) }
                                    Box {
                                        TextButton(onClick = { relayMenu = true }) { Text("换个 AI 继续") }
                                        DropdownMenu(expanded = relayMenu, onDismissRequest = { relayMenu = false }) {
                                            // 只列出能用的：填过 Key 的云端服务，和已选好的本地模型
                                            val targets = Providers.ALL.filter { it.id != Providers.CUSTOM && core.keyVault.hasKey(Providers.slot(it.id)) }
                                                .map { it.id to it.name } +
                                                (if (app.fds.local.LocalModels.selectedFile(context) != null) listOf("local" to "本地模型") else emptyList())
                                            if (targets.isEmpty()) DropdownMenuItem(text = { Text("还没有可用的 AI，请先在“模型”页设置") }, onClick = { relayMenu = false })
                                            for ((id, name) in targets) {
                                                DropdownMenuItem(text = { Text(name + if (name == u.by) "（上次用的）" else "") }, onClick = {
                                                    relayMenu = false
                                                    resumeTask(id, name)
                                                })
                                            }
                                        }
                                    }
                                    TextButton(onClick = {
                                        confirm.ask("放弃上次任务？", "将清除恢复进度，保留已完成的文件改动。") {
                                            if (!runner.running && app.fds.Checkpoint.load(prefs) == u) {
                                                app.fds.Checkpoint.clear(prefs)
                                                gone = true
                                            } else undoMsg = "任务状态已变化，请重新打开行动页"
                                        }
                                    }) { Text("放弃") }
                                    if (undoN > 0) TextButton(onClick = {
                                        confirm.ask("撤回并放弃任务？", "将恢复旧内容或删除新建文件，共 $undoN 处。全部撤回后才清除恢复进度。") {
                                            if (runner.running || app.fds.Checkpoint.load(prefs) != u) {
                                                undoMsg = "任务状态已变化，请重新打开行动页"
                                            } else {
                                                val result = UndoLog.rollback(context, undoIds)
                                                undoMsg = result.message
                                                undoTick++
                                                if (result.complete && !runner.running && app.fds.Checkpoint.load(prefs) == u) {
                                                    app.fds.Checkpoint.clear(prefs)
                                                    gone = true
                                                    android.widget.Toast.makeText(context, undoMsg, android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }) { Text("放弃并撤回改动（" + undoN + " 处）") }
                                }
                            }
                        }
                    }
                    FdsCard {
                        GreetingRow(aiRunning, lastTask)
                        // 1.9.50：和 GPT 商量后，统计块不再常驻首页（项目、输入筐收进「更多」）
                        // 1.9.152：极简输入框——发送键在框里右下角，快捷开头是一排小标签，专注台是小图标
                        val canRun = modelReady && goal.isNotBlank() && !aiRunning
                        Column(Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                modifier = Modifier.fillMaxWidth(),
                                value = goal,
                                onValueChange = { goal = it },
                                minLines = 3, maxLines = 8,
                                shape = RoundedCornerShape(22.dp),
                                placeholder = { Text(if (aiRunning) "正在做上一件事…" else "想让 AI 做什么？") }
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { tab = 11 }) { Text("专注台") }
                                when {
                                    aiRunning -> Text("任务进行中", style = MaterialTheme.typography.bodySmall)
                                    !modelReady -> TextButton(onClick = { showModel = true }) { Text("先配置 AI") }
                                    else -> androidx.compose.material3.Button(enabled = canRun, onClick = { runAi() }) {
                                        Text("开始任务")
                                    }
                                }
                            }
                        }
                    }

        // ---- 还需要的系统权限（只列出你开的功能用得上、但还没给的） ----
        val needA11y = (allowRead || allowType || allowTouch || allowOcr) && !a11yOn
        val needOverlay = (ballOn || allowTouch) && !overlayGranted
        val needWrite = allowSettings && !writeSettingsOk
        val needDnd = allowSettings && !dndOk
        val needNotif = allowNotif && !notifOk
        if (needA11y || needOverlay || needWrite || needDnd || needNotif) {
            ExpandHeader(showPerms, if (showPerms) "收起系统权限提示" else "⚠ 还有系统权限没开，点这里查看") { showPerms = !showPerms }
            androidx.compose.animation.AnimatedVisibility(
            visible = showPerms,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(300)) + androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(300)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200)) + androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(200))
        ) {
        Column {
            if (needA11y) {
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }) { Text("开启无障碍服务 · 读屏与点击") }
            }
            if (needOverlay) {
                TextButton(onClick = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + context.packageName)
                        )
                    )
                }) { Text("允许悬浮窗 · 显示悬浮球和确认框") }
            }
            if (needWrite) {
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + context.packageName))
                    )
                }) { Text("允许修改系统设置 · 调节亮度") }
            }
            if (needDnd) {
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                }) { Text("设置勿扰权限") }
            }
            if (needNotif) {
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }) { Text("设置通知使用权") }
            }
            Text(
                "回到 FDS 后这里会自动刷新。如果刚更新过版本，截图识别提示不可用，把无障碍服务关掉再打开一次。",
                style = MaterialTheme.typography.bodySmall
            )
            }
        }
        } else if (allowRead || allowType || allowTouch || allowOcr || allowSettings || allowNotif || ballOn) {
        }

                    // 1.9.155：今天的状态（用户选的）——不用翻到「我的」就知道底气在哪
                    if (!aiRunning) TodayStatus(aiRunning)
                    // 还没接 AI：放一个一步步的接入引导（接好就自动消失）
                    if (!modelReady && aiSource != "local") AiSetupCard(core, startOpen = false) { id ->
                        providerId = id
                        hasKey = true
                        aiSource = "cloud"
                        val pv = Providers.byId(id)
                        modelName = prefs.getString(if (pv.id == "deepseek") "model" else "model_" + pv.id, pv.defaultModel) ?: pv.defaultModel
                    }
                    if (!modelReady && aiSource != "local") WebStartCard { aiSource = "web" }

                    // 任务状态：只在正在做、或刚做完时出现（以前的“执行中心”和“最近任务”合成一张）
                    var answerY by remember { mutableStateOf(-1) }
                    // 做完了、而你已经往下翻过了：轻轻滚回到回答
                    androidx.compose.runtime.LaunchedEffect(aiAnswer, aiRunning) {
                        if (!aiRunning && aiAnswer.isNotEmpty() && answerY >= 0 && pageScroll.value > answerY) pageScroll.animateScrollTo(answerY)
                    }
                    if (aiRunning || lastTask.isNotEmpty()) Box(Modifier.onGloballyPositioned { answerY = it.positionInParent().y.toInt() }) { FdsCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (aiRunning) { BreathingDot(); Spacer(Modifier.width(6.dp)) }
                            Text(
                                if (aiRunning) "执行中…" else "✓ 上一个任务",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            // 1.9.48：终端在底栏已经有了，这里只留「详情」
                            TextButton(onClick = { tab = 5 }) { Text("详情") }
                        }
                        if (lastTask.isNotEmpty()) Text("你：" + lastTask.take(80), style = MaterialTheme.typography.bodyMedium)
                        if (aiRunning) {
                            LiveStatusLine(remember { core.registry.descriptors().associate { it.id to it.name } })
                            ThoughtTimeline()
                            if (lastTask.contains("【专注台】")) BenchPreview(aiRunning)
                            TextButton(onClick = { runner.cancel() }) { Text("停止任务") }
                        } else if (aiAnswer.isNotEmpty()) {
                            ThoughtTimeline(done = true)
                            if (lastTask.contains("【专注台】")) BenchPreview(aiRunning)
                            Reveal(aiAnswer) {
                                androidx.compose.foundation.text.selection.SelectionContainer { Column { AnswerText(aiAnswer) } }
                                TaskOutputsList(aiAnswer)
                                FailureNotice(aiAnswer, { showModel = true }, { goal = lastTask; runAi() }, lastTask, { t -> goal = t; runAi() })
                                val st = remember(aiAnswer) { AiTerminal.stats() }
                                val done = doneLine(st.first, st.second, st.third)
                                val usageLine = Usage.taskLine()
                                val foot = listOf(done, usageLine).filter { it.isNotEmpty() }.joinToString("\n")
                                if (foot.isNotEmpty()) Text(foot, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    } }

                    // 进行中的长期项目：工作台上直接“接着做”，不用先钻进项目页
                    val activeProject = remember(refreshTick, aiRunning, showProjects) {
                        try { Projects.active(Projects.list(context)) } catch (e: Exception) { null }
                    }
                    if (activeProject != null && !aiRunning) FdsCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(Projects.kind(activeProject.kind).mark + "  《" + activeProject.title + "》", style = MaterialTheme.typography.titleSmall)
                                Text(if (activeProject.next.isNotBlank()) "下一步：" + activeProject.next.take(40)
                                    else activeProject.steps.count { it.status == "done" }.toString() + "/" + activeProject.steps.size + " 步",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            TextButton(enabled = modelReady, onClick = { goal = Projects.continuePrompt(activeProject); runAi() }) { Text("接着做") }
                        }
                    }
                    // 入口分三组：AI（谁来想）/ 做东西（产出）/ 手机与账号（AI 能碰什么）。每行写着现在的状态，点开是弹窗或新页面
                    WorkflowRunHost()
                    // 1.9.97：「更多」拆掉了——行动页只管下达和看进度；项目、输入筐在「记录」，AI、构建、权限在「我的」
                }

                11 -> {
                    FocusBenchPage(aiRunning, lastTask, aiAnswer, onRun = { t, p -> if (p.isNotEmpty()) runner.relayTo = p; goal = t; runAi() }, onStop = { runner.cancel() }, onBack = { tab = 0 })
                }

                8 -> {
                    RecordsPage(
                        onOpenLog = { logText = activityLog.readAll(); showLog = true },
                        onOpenTerminal = { tab = 7 },
                        onOpenJournal = { showJournal = true },
                        onOpenProjects = { showProjects = true },
                        onOpenInbox = { tab = 1 })
                }

                1 -> {
                    PageHeader("输入筐与规范卡", "给 AI 的文件，和 AI 写代码前要读的规范卡", "curious")
                    TextButton(onClick = { tab = 8 }) { Text("‹ 回记录") }
                    InboxScreen(busy = aiRunning) { t -> goal = t; runAi() }
                }

                // 1.9.193：陪伴页去掉了

                5 -> {
                    TaskPage(aiRunning, lastTask, aiAnswer, log, core, runner,
                        onOpenModel = { showModel = true }, onRun = { t -> goal = t; runAi() },
                        onShowLog = { logText = activityLog.readAll(); showLog = true }, onShowJournal = { showJournal = true })
                }

                4 -> {
                    ToolboxPage(refreshTick, overlayGranted, personalTick,
                        onShowFiles = { showFiles = true },
                        onAskPersonal = { personalLauncher.launch(arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALENDAR)) },
                        onRun = { t -> goal = t; runAi() },
                        onPermsChanged = { applyTier("") })
                }

                else -> {
                    SettingsPage(a11yOn, overlayGranted, refreshTick, ballOn, voiceOn,
                        memoryCount = { runner.memoryCount() },
                        onOpen = { w -> when (w) { "bench" -> showBench = true; "companion" -> tab = 2; "toolbox" -> tab = 4; "shizuku" -> showShizuku = true;
                            "webtools" -> showWebTools = true; "team", "relay", "wf", "env", "gh", "starter", "dev" -> conn = w;
                            "demo" -> conn = "demo"
                            "memory" -> showMemory = true; "account" -> showAccount = true; "onboarding" -> showOnboarding = true;
                            "about" -> showAbout = true; "notes" -> showAllNotes = true; "model" -> showModel = true; "log" -> { logText = activityLog.readAll(); showLog = true } } },
                        onClearMemory = { runner.clearAllMemory(); lastTask = ""; aiAnswer = "" },
                        onCompanion = { companionOn = it }, onBall = { setBall(it) },
                        onVoice = { on -> if (on) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else { voiceOn = false; prefs.edit().putBoolean("voice", false).apply() } })
                }
            }
            // 点哪行，就在屏幕中间弹出那一项；点外面收起（哪一页都能弹）
            PopPanel(visible = showBench, onDismiss = { showBench = false }) { BenchPanel() }
            PopPanel(visible = showUndo, onDismiss = { showUndo = false }) { UndoPanel() }
            PopPanel(visible = conn in listOf("team", "gh", "relay", "own", "wf", "env", "dev", "demo"), onDismiss = { conn = "" }) {
                when (conn) {
                    "demo" -> DemoPanel(onRunAi = {
                        try { DemoTry.prepare(context); conn = ""; tab = 0; goal = DemoTry.TASK; runAi() } catch (e: Throwable) {
                            android.widget.Toast.makeText(context, "准备示例文件失败：" + (e.message ?: ""), android.widget.Toast.LENGTH_LONG).show() }
                    })
                    "team" -> app.fds.team.TeamCard(core)
                    "gh" -> GitHubCard(startOpen = true)
                    "relay" -> app.fds.relay.RelayCard(startOpen = true)
                    "own" -> OwnAccountsPanel()
                    "env" -> { DevModeRow(); ExtPacksPanel() }
                    "dev" -> DevModeRow()
                    "wf" -> WorkflowCard(onRun = { t -> conn = ""; tab = 0; goal = t; runAi() })
                }
            }
            if (conn == "starter") StarterCard(openNow = true) { conn = "" }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun FdsCard(content: @Composable ColumnScope.() -> Unit) {
    // 像印在纸上的一张卡片：不要阴影，一圈很细的紫色描边
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable
internal fun SectionTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (action != null) {
            Text(
                "$action >",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { onAction() }.padding(4.dp)
            )
        }
    }
}
