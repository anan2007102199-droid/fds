package app.fds.relay

import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.padding
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** 给“连接”那一行看的一句话状态。 */
fun relaySummary(c: Context): String {
    val on = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(RelayService.KEY_ON, false)
    if (!on) return "关"
    val s = RelayService.status
    return if (s.startsWith("已连上")) "已连上" else s.take(10)
}

/**
 * “AI 连接”：一个入口地址，任何支持自定义连接器（MCP）的 AI 都能用它来操作这台手机。
 * 默认一键生成走 FDS 公用中转站的入口；懂行的人也可以填自己的中转站。
 */
@Composable
fun RelayCard(startOpen: Boolean = false) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var open by remember { mutableStateOf(startOpen) }
    var on by remember { mutableStateOf(prefs.getBoolean(RelayService.KEY_ON, false)) }
    var url by remember { mutableStateOf(prefs.getString(RelayService.KEY_URL, "") ?: "") }
    var status by remember { mutableStateOf(RelayService.status) }
    var hint by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(url) }
    var deviceToken by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        // 打开 FDS 时，如果开关是开着的就自动连上
        if (on && RelayService.status == "没开") try { RelayService.start(context) } catch (e: Exception) { }
        while (true) {
            status = RelayService.status
            delay(1500)
        }
    }

    fun useUrl(u: String, turnOn: Boolean) {
        prefs.edit().putString(RelayService.KEY_URL, u.trim()).apply()
        url = u.trim()
        if (turnOn) {
            prefs.edit().putBoolean(RelayService.KEY_ON, true).apply()
            try { RelayService.stop(context) } catch (e: Exception) { }
            try { RelayService.start(context) } catch (e: Exception) { hint = "启动失败：" + (e.message ?: "") }
            on = true
        }
    }

    fun copy(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FDS 入口", text))
        hint = "已复制。去 AI 应用里粘贴就行"
    }

    app.fds.FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                app.fds.TitleInfo(
                    "AI 连接" + (if (on) "（开）" else "（关）"),
                    "给这台手机一个入口地址。把地址加到任何支持“自定义连接器 / MCP”的 AI 里（比如 Claude），它就能用 FDS 的工具操作你的手机：读屏、点击、打开应用、文件、网页等。\n" +
                        "外部连接不会继承本机完全控制。请核对每次授权的内容。地址等于钥匙，别发给别人。"
                )
                if (on) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = { want ->
                if (want) {
                    val bad = RelayLogic.checkUrl(url)
                    if (bad != null) {
                        hint = "先点“生成我的入口”"
                        open = true
                        return@Switch
                    }
                    useUrl(url, true)
                } else {
                    prefs.edit().putBoolean(RelayService.KEY_ON, false).apply()
                    RelayService.stop(context)
                    on = false
                }
                hint = ""
            })
        }
        if (!startOpen) {
            TextButton(onClick = { open = !open }) { Text(if (open) "收起" else "设置") }
        }
        if (open) {
            val mcp = RelayLogic.mcpUrl(url)
            if (mcp == null) {
                Text("第一次用：点下面生成一个只属于这台手机的入口。", style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    useUrl(RelayLogic.entryUrl(RelayLogic.newSecret()), true)
                    hint = "入口已生成并打开，复制下面的地址加到 AI 里"
                }) { Text("生成我的入口") }
            } else {
                Text("给 AI 用的地址：", style = MaterialTheme.typography.bodySmall)
                Text(mcp, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { copy(mcp) }) { Text("复制地址") }

                }
                Text(
                    "怎么加：\n" +
                        "• Claude：设置 → 连接器 → 添加自定义连接器，名字随便填（比如 FDS），粘贴地址。\n" +
                        "• 其他 AI：在它的设置里找“连接器”“MCP”“工具”之类的选项，粘贴同一个地址。\n" +
                        "加好后对它说“打开设置看电量”试试。",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (RelayService.lastAction.isNotEmpty()) Text("最近一次：" + RelayService.lastAction, style = MaterialTheme.typography.bodySmall)
            var alwaysRaw by remember { mutableStateOf(prefs.getString(RelayLogic.KEY_ALWAYS, "") ?: "") }
            var resetFailed by remember { mutableStateOf(false) }
            var confirmReset by remember { mutableStateOf(false) }
            if (resetFailed || url.isNotBlank() || on || alwaysRaw.isNotEmpty()) {
                OutlinedButton(onClick = { confirmReset = true }) { Text("断开并重置入口") }
            }
            if (confirmReset) androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text("断开所有外部连接并清除授权？") },
                text = { Text("排队请求将失效，已执行的操作无法撤回。重置后保持关闭。" +
                    if (RelayLogic.isV2(url)) "请另外在中转站撤销旧凭证。" else "重新连接需要更新 AI 里的地址。") },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("取消") } },
                confirmButton = {
                    TextButton(onClick = {
                        confirmReset = false
                        val result = RelayService.resetSecret(context)
                        resetFailed = result == RelayService.ResetResult.FAILED
                        on = false
                        url = if (result == RelayService.ResetResult.ROTATED)
                            prefs.getString(RelayService.KEY_URL, "").orEmpty() else ""
                        custom = url
                        deviceToken = ""
                        showAdvanced = false
                        alwaysRaw = prefs.getString(RelayLogic.KEY_ALWAYS, "").orEmpty()
                        hint = when (result) {
                            RelayService.ResetResult.ROTATED -> "已重置并关闭。请在 AI 里更新地址，再手动开启。"
                            RelayService.ResetResult.DISCONNECTED -> "本机已断开。使用 V2 时请在中转站撤销旧凭证。"
                            RelayService.ResetResult.FAILED -> "重置未完成，请勿重新连接。请核对中转站凭证并重试。"
                        }
                    }) { Text("断开并重置") }
                }
            )
            val alwaysList = RelayLogic.alwaysSet(alwaysRaw)
            if (alwaysList.isNotEmpty()) {
                Text("已“总是允许”的操作：" + alwaysList.sorted().joinToString("、"), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    prefs.edit().remove(RelayLogic.KEY_ALWAYS).apply()
                    alwaysRaw = ""
                    hint = "都收回了，下次会重新问你"
                }) { Text("全部收回") }
            }
            Text("要求：已开无障碍（读屏/点击）和悬浮窗（弹确认框）。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            // 新配对方式（安全验收前只显示「还没启用」）
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            ExternalPairingCard()
            TextButton(onClick = { showAdvanced = !showAdvanced }) { Text(if (showAdvanced) "收起高级" else "高级：用自己的中转站") }
            if (showAdvanced) {
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it; hint = "" },
                    singleLine = true,
                    label = { Text("wss://…/phone-v2/设备标识（或旧版地址）") },
                    modifier = Modifier.fillMaxWidth()
                )
                if (RelayLogic.isV2(custom)) {
                    OutlinedTextField(
                        value = deviceToken,
                        onValueChange = { deviceToken = it; hint = "" },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        label = { Text("独立设备凭证（留空保留已存凭证）") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("V2 需要管理员预配置独立客户端凭证；不要把设备凭证交给 AI。", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = {
                    val bad = RelayLogic.checkUrl(custom)
                    if (bad != null) { hint = bad; return@TextButton }
                    if (RelayLogic.isV2(custom)) {
                        val vault = app.fds.core.ai.KeyVault(context)
                        val slot = RelayLogic.deviceTokenSlot(custom)
                        val token = deviceToken.trim()
                        try {
                            if (token.isNotEmpty()) {
                                if (!RelayLogic.validDeviceToken(token)) { hint = "设备凭证格式不对"; return@TextButton }
                                vault.save(token, slot)
                            } else if (!RelayLogic.validDeviceToken(vault.load(slot).orEmpty())) {
                                hint = "请配置设备凭证"; return@TextButton
                            }
                        } catch (e: Exception) { hint = "无法保存设备凭证"; return@TextButton }
                    }
                    deviceToken = ""
                    useUrl(custom, on)
                    hint = "已保存"
                }) { Text("保存地址") }
            }
        }
        if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
