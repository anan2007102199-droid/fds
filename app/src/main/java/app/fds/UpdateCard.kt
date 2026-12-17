package app.fds

import android.content.Context
import app.fds.update.PairRelease
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 「我的」页里的更新卡片：进来时自动查一次（每 6 小时最多一次），也可以手动查。 */
@Composable
fun UpdateCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var info by remember { mutableStateOf<Updater.Info?>(null) }
    var status by remember { mutableStateOf("当前版本 " + Updater.localVersion(context)) }
    var busy by remember { mutableStateOf(false) }

    fun check(manual: Boolean) {
        if (busy) return
        busy = true
        if (manual) status = "正在检查……"
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Updater.check(context) }
                prefs.edit().putLong("update_checked", System.currentTimeMillis()).apply()
                info = r
                status = if (r == null) "已是最新版（" + Updater.localVersion(context) + "）" else "发现新版本 " + r.version
            } catch (e: Exception) {
                if (manual) status = e.message ?: "检查失败，稍后再试。"
            } finally { busy = false }
        }
    }

    var dl by remember { mutableStateOf<Updater.Progress?>(null) }
    var waitingPerm by remember { mutableStateOf<Updater.Info?>(null) }

    LaunchedEffect(Unit) {
        if (System.currentTimeMillis() - prefs.getLong("update_checked", 0L) > 6 * 3600_000L) check(false)
    }

    // 每秒看一眼下载进度；下载本身交给系统，在后台进行，这里离开再回来也能接上。
    LaunchedEffect(Unit) {
        while (true) {
            dl = withContext(Dispatchers.IO) { Updater.progress(context) }
            val w = waitingPerm
            if (w != null && context.packageManager.canRequestPackageInstalls()) {
                waitingPerm = null
                withContext(Dispatchers.IO) { Updater.startDownload(context, w) }
            }
            delay(1000)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("检查更新", style = MaterialTheme.typography.titleMedium)
        SecureComponentSection()
        if (BuildConfig.FDS_WORKER_PRODUCTION) return@Column   // 签名版：FDS 自身只走配对更新，旧更新入口不显示
        val d = dl
        val i = info
        val w = waitingPerm
        if (w != null) {
            Text("请在刚打开的设置页打开“允许安装应用”，然后回到这里，会自动开始下载，不用再点。", style = MaterialTheme.typography.bodyMedium)
        } else if (d != null) {
            when (d.state) {
                1 -> {
                    Text("正在后台下载 " + d.version + "：" + d.percent + "%", style = MaterialTheme.typography.bodyMedium)
                    Text("可以离开这个页面，进度在通知栏里看。", style = MaterialTheme.typography.bodySmall)
                    if (d.message.isNotBlank()) Text("网络不太稳，正在自动重试（" + d.message + "）", style = MaterialTheme.typography.bodySmall)
                }
                2 -> {
                    Text(d.version + " 已下载好，随时可以安装。", style = MaterialTheme.typography.bodyMedium)
                    Button(modifier = Modifier.fillMaxWidth(), onClick = {
                        if (!Updater.install(context, Updater.apkFile(context, d.version))) {
                            status = "请先在设置里允许 FDS 安装应用，回来再点“安装”。"
                        }
                    }) { Text("安装 " + d.version) }
                }
                else -> {
                    Text("下载没成功" + (if (d.message.isNotBlank()) "：" + d.message else "，可能是网络断了。"), style = MaterialTheme.typography.bodyMedium)
                    if (i == null) Button(modifier = Modifier.fillMaxWidth(), onClick = { check(true) }) { Text("重新检查更新") }
                    if (i != null) Button(modifier = Modifier.fillMaxWidth(), onClick = {
                        scope.launch(Dispatchers.IO) { Updater.startDownload(context, i) }
                    }) { Text("重新下载 " + i.version) }
                }
            }
        } else {
            Text(status, style = MaterialTheme.typography.bodyMedium)
            if (i != null) {
                if (i.notes.isNotBlank()) Text(i.notes.take(500), style = MaterialTheme.typography.bodySmall)
                Button(modifier = Modifier.fillMaxWidth(), onClick = {
                    if (context.packageManager.canRequestPackageInstalls()) {
                        scope.launch(Dispatchers.IO) { Updater.startDownload(context, i) }
                    } else {
                        // 先去开“允许安装”，开好回来自动开始下载，免得下完再发现没权限。
                        waitingPerm = i
                        Updater.requestInstallPermission(context)
                    }
                }) { Text("下载并安装 " + i.version) }
            } else {
                Button(enabled = !busy, onClick = { check(true) }) { Text("检查更新") }
            }
        }
    }
}

/**
 * 签名版（桥接/正式）唯一的更新入口：组件状态、检查签名配对更新、展示两包版本与大小、明确确认后安装；
 * 安装未核实时显示等待/放弃/解除，记录损坏时可重建。取消/失败不恢复旧执行方式。
 */
@Composable
private fun SecureComponentSection() {
    // 公测单包不分发独立安全组件：不显示组件状态和配对更新
    if (!BuildConfig.FDS_WORKER_PRODUCTION || BuildConfig.FDS_PUBLIC_BETA) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(app.fds.update.SecureComponent.State.NOT_REQUIRED) }
    var record by remember { mutableStateOf<java.util.Properties?>(null) }
    var damage by remember { mutableStateOf<ByteArray?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<app.fds.update.PairUpdater.Plan?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            withContext(Dispatchers.IO) {
                state = app.fds.update.SecureComponent.state(context)
                try {
                    record = app.fds.update.PairUpdater.pending(context)
                    damage = null
                    unreadable = false
                } catch (e: app.fds.update.PairUpdater.StateCorrupt) {
                    record = null
                    damage = e.original
                    unreadable = false
                } catch (_: Exception) {
                    unreadable = true
                    record = null
                    damage = null
                }
            }
            delay(3000)
        }
    }
    fun run(block: () -> String) {
        busy = true
        scope.launch { msg = try { withContext(Dispatchers.IO) { block() } } catch (e: Exception) { e.message ?: "没成功" }; busy = false }
    }
    Text(app.fds.update.SecureComponent.label(state), style = MaterialTheme.typography.bodyMedium)
    var consent by remember { mutableStateOf(app.fds.update.SecureComponent.workerConsent(context)) }
    if (state == app.fds.update.SecureComponent.State.READY) {
        Text(if (consent) "本次运行已允许（重启 FDS 后需要重新允许）：你在「文件管理」里允许的文件夹，可以交给安全执行组件处理（组件不能联网，只生成变更清单，真正改动仍要你批准）。"
             else "未允许：AI 整理文件等功能需要把你在「文件管理」里允许的文件夹交给安全执行组件处理。组件不能联网，真正改动仍要你批准。",
             style = MaterialTheme.typography.bodySmall)
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            if (consent) {   // 撤销是收紧权限，不需要验证
                msg = try { app.fds.update.SecureComponent.revokeWorker(context); "" } catch (e: Exception) { e.message ?: "没成功" }
                consent = app.fds.update.SecureComponent.workerConsent(context)
            } else {
                val expected = app.fds.update.SecureComponent.consentSnapshot()
                app.fds.update.SensitiveConfirm.request(context, "允许交给安全执行组件处理", "本次运行期间，你在「文件管理」里允许的文件夹可以交给安全执行组件读取。组件不能联网，真正改动仍要你批准。",
                { app.fds.update.SecureComponent.allowWorker(context, expected); "已允许（只对之后开始的任务生效）" }) {
                msg = it; consent = app.fds.update.SecureComponent.workerConsent(context) }
            }
        }) { Text(if (consent) "撤销这个允许" else "本次运行允许交给安全执行组件处理") }
    }
    if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall)
    val observed = record
    val ps = observed?.getProperty("pending.status")
    val tx = observed?.getProperty("pending.tx")
    val original = damage
    val p = plan
    when {
        unreadable -> Text("暂时读不到更新记录，已停止更新，请稍后重试")
        original != null -> {
            Text("更新记录损坏，任务已暂停。重建会以当前已装版本为防降级下限，之前记录的历史下限会丢失。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { app.fds.update.SensitiveConfirm.request(context, "重建更新记录", "以当前已装版本为防降级下限，之前的历史下限会丢失。",
                { app.fds.update.PairUpdater.rebuildState(context, original) }) { msg = it } }) { Text("我知道了，重建更新记录") }
        }
        ps == "unknown" -> {
            Text("上次安装结果和预期不一致，任务已暂停。请在系统「应用管理」里看一下 FDS 和安全执行组件的版本。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { app.fds.update.SensitiveConfirm.request(context, "解除「结果不明」", "这次安装的结果不会记为成功，只解除暂停。确认你已经核对过两个程序的版本。",
                { app.fds.update.PairUpdater.acknowledgeUnknown(context, tx); "已解除，这次结果没有记为成功" }) { msg = it } }) { Text("我已核对，解除") }
        }
        ps != null -> {
            Text("正在安装更新，任务暂停中。如果没看到系统弹窗，可以放弃这次安装。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { run { app.fds.update.PairUpdater.reconcile(context).ifEmpty { "已核实" } } }) { Text("重新核实") }
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = { run { app.fds.update.PairUpdater.abandon(context, tx) } }) { Text("放弃这次安装") }
        }
        p != null -> {
            Text(p.summary(), style = MaterialTheme.typography.bodySmall)
            Text("安装时会先停止正在跑的任务，装完核对前不能开始新任务。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                plan = null
                app.fds.update.SensitiveConfirm.request(context, "确认安装更新", p.summary() + "\n安装时会先停止正在跑的任务。",
                    { app.fds.update.PairUpdater.install(context, p); "已交给系统安装，请在系统弹窗里确认。" }) {
                    msg = it
                    scope.launch(Dispatchers.IO) { app.fds.update.PairUpdater.discard(p) }
                }
            }) { Text("确认安装") }
            Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                plan = null
                scope.launch(Dispatchers.IO) { app.fds.update.PairUpdater.discard(p) }
                msg = "已取消"
            }) { Text("取消") }
        }
        else -> {
            for (channel in listOf(PairRelease.Channel.STABLE, PairRelease.Channel.PREVIEW)) {
                val preview = channel == PairRelease.Channel.PREVIEW
                Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
                    if (busy) return@Button
                    msg = "正在查找并核对……"
                    busy = true
                    scope.launch {
                        msg = try {
                            val m = withContext(Dispatchers.IO) { app.fds.update.PairUpdater.check(context, channel) }
                            if (m == null) {
                                if (preview) "没有可用的已签名预览版。" else "没有可用的已签名稳定版。"
                            } else {
                                plan = withContext(Dispatchers.IO) { app.fds.update.PairUpdater.prepare(context, m) }
                                "已下载并核对签名和身份，请确认下面的内容。"
                            }
                        } catch (e: Exception) { e.message ?: "没成功，稍后再试" }
                        busy = false
                    }
                }) { Text(if (preview) "单次检查预览版（测试用）" else when (state) {
                    app.fds.update.SecureComponent.State.MISSING -> "安装安全执行组件"
                    app.fds.update.SecureComponent.State.INVALID -> "修复安全执行组件"
                    else -> "检查 FDS 和组件更新"
                }) }
            }
        }
    }
}

/**
 * 「核实未完成的文件操作」：只在本机界面由用户确认（AI 和远程都调不到）。
 * 展示原计划和现在源/目标是否存在；确认只追加一条核对记录，不重试、不删除、不补偿。
 */
@Composable
internal fun UnresolvedFileOpsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<app.fds.update.JournalScan.Item>>(emptyList()) }
    var msg by remember { mutableStateOf("") }
    fun reload() { scope.launch { items = withContext(Dispatchers.IO) {
        try { app.fds.update.JournalScan.unresolved(app.fds.core.kernel.fs.FsProgram.txDir(context)) } catch (e: Exception) { msg = "读取操作记录失败，仍暂停文件执行和安装"; emptyList() } } } }
    LaunchedEffect(Unit) { while (true) { reload(); delay(5000) } }
    if (items.isEmpty()) { if (msg.isNotBlank()) Text(msg); return }
    // 要你处理的事放在「我的」最上面，用醒目的底色
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("需要你处理", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onErrorContainer)
    val journals = items.count { it.i < 0 }
    val summary = if (journals == 0) "有 ${items.size} 条文件操作结果不明。涉及的文件夹和安装更新已暂停。"
        else if (journals == items.size) "有 ${journals} 份账本无法核实。文件变更和安装更新已暂停。"
        else "有 ${journals} 份账本无法核实，另有 ${items.size - journals} 条待核对操作。文件变更和安装更新已暂停。"
    Text(summary,
        style = MaterialTheme.typography.bodyMedium)
    if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall)
    val root = try { app.fds.tools.files.FsGuard.root() } catch (e: Exception) { null }
    fun state(p: String) = if (p.isEmpty() || root == null) "" else if (java.io.File(root, p).exists()) "（现在存在）" else "（现在不存在）"
    for (it in items.take(10)) {
        val desc = if (it.i < 0) "账本需要核对：" + (it.journal?.name ?: "")
            else "原计划：" + it.op + " " + it.path + state(it.path) + (if (it.to.isNotEmpty()) " → " + it.to + state(it.to) else "")
        Text(desc, style = MaterialTheme.typography.bodySmall)
        if (it.state == "unreadable") {
            Text("这份记录现在读不了（" + it.path + "），先保持暂停。", style = MaterialTheme.typography.bodySmall)
            Button(modifier = Modifier.fillMaxWidth(), onClick = { msg = ""; reload() }) { Text("重新读取") }
            continue
        }
        if (it.state == "corrupt") {
            Text(it.to + " 字节 · 摘要 " + it.snapshot.take(12) + " · " + it.path +
                " · 时间 " + java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(it.journal?.lastModified() ?: 0L)),
                style = MaterialTheme.typography.bodySmall)
            RepairCorruptRow(it) { m -> msg = m; reload() }
            continue
        }
        Text("清单 " + it.fingerprint.take(12) + " · 第 " + (it.i + 1) + " 条")
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            app.fds.update.SensitiveConfirm.request(context, "确认已核对这一条", desc + "\n只记录你的核对，不代表当时操作成功，不会重试或补救。", {
                try { val fdsApp = context.applicationContext as app.fds.FdsApp
                    fdsApp.runner.cancel()
                    check(app.fds.update.UpgradeGate.awaitIdle(30_000L)) { "当前任务仍未结束" }
                    app.fds.update.UpgradeGate.review(it); "已记录你的核对（不代表当时操作成功）" }
                catch (e: Exception) { "没能记录，仍保持结果不明：" + (e.message ?: "") }
            }) { m -> msg = m; reload() }
        }) { Text("我已核对这一条") }
    }
    }
    }
}

/**
 * 损坏记录的专用入口（只在本机界面，没有工具/远程入口）：预览拿一次性票据 → 默认取消的二次确认 →
 * 停任务并等真实退出 → 独占写入归档和接管凭证。不重放、不补偿、不恢复授权，不算成功。
 */
@Composable
private fun RepairCorruptRow(item: app.fds.update.JournalScan.Item, done: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ticket by remember(item.journal?.name, item.snapshot) { mutableStateOf<app.fds.update.JournalScan.RepairTicket?>(null) }
    var busy by remember { mutableStateOf(false) }
    val t = ticket
    androidx.compose.runtime.DisposableEffect(t) {
        onDispose { if (t != null) app.fds.update.JournalScan.cancelPreview(t) }
    }
    if (t == null) {
        Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
            ticket = try { app.fds.update.JournalScan.preview(app.fds.core.kernel.fs.FsProgram.txDir(context), item) }
                catch (e: Exception) { done(e.message ?: "没法预览"); null }
        }) { Text("查看并处理这份损坏记录") }
        return
    }
    Text(if (t.review != null) "这份记录缺少开头和逐项撤回凭据。可在下一页查看清单，再点取消去核对文件。仅查看不会解除暂停。"
        else "无法可靠列出完整清单。请先核对文件，无法确认时请取消并保留暂停。",
        style = MaterialTheme.typography.bodyMedium)
    Button(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
        app.fds.update.JournalScan.cancelPreview(t); ticket = null; done("已取消")
    }) { Text("取消") }
    androidx.compose.material3.OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy, onClick = {
        busy = true
        app.fds.update.SensitiveConfirm.request(context, "保留原件并接管未核实结果", t.confirmationBody(), {
            try {
                val fa = context.applicationContext as app.fds.FdsApp
                fa.runner.cancel()
                check(app.fds.update.UpgradeGate.awaitIdle(30_000L)) { "当前任务仍未结束" }
                app.fds.update.UpgradeGate.repair(t)
                "已保留原件并记录你的接管：这份记录的结果仍然不明，也不能据此撤回"
            } catch (e: Exception) { "没有完成，仍保持暂停：" + (e.message ?: "") }
        }) { m -> app.fds.update.JournalScan.cancelPreview(t); ticket = null; busy = false; done(m) }
    }) { Text(if (t.review != null) "查看清单并决定是否接管" else "保留原件并接管未核实结果") }
}
