package app.fds

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 模块页的展示数据。真正的目录来自签名的 catalog.json（GPT 安全内核），接上前只列计划中的模块，不能下载。 */
object ModuleCatalogView {
    data class Item(val id: String, val name: String, val desc: String, val kind: String, val state: State)
    enum class State { PLANNED, AVAILABLE, INSTALLED }

    /** 安装器是否已启用。签名校验、撤销、防降级全部就绪前永远是 false。 */
    const val INSTALLER_ENABLED = false

    val PLANNED = listOf(
        Item("tex", "贴图处理", "游戏贴图的批量变体与编辑工具", "script", State.PLANNED),
        Item("companion", "陪伴", "角色的生活、日记、出门、主动找你（现在在「可选功能」里开关）", "resource", State.PLANNED),
    )

    fun kindLabel(k: String) = if (k == "script") "脚本模块（在隔离环境里运行）" else "资源模块（图片、声音、模型）"
    fun stateLabel(s: State) = when (s) {
        State.PLANNED -> "开发中"
        State.AVAILABLE -> "可下载"
        State.INSTALLED -> "已安装"
    }
    fun canDownload(s: State) = INSTALLER_ENABLED && s == State.AVAILABLE
}

/** 1.9.190：模块管理页（界面先行，安装器在签名校验就绪前关闭）。 */
@Composable
fun ModulesPanel() {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("插件与模块", style = MaterialTheme.typography.titleLarge)
        LocalPluginCard()
        Text("社区扩展 · 资料包", style = MaterialTheme.typography.titleMedium)
        Text("用 .fdsmod 分享资料、范例和提示模板。它是签名 ZIP 包，无需系统安装。仅支持纯文本，不加载脚本、原生库或 APK。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        app.fds.modules.ModulesV2Section()
        app.fds.modules.ModuleTrustSection()
        var makeOpen by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { makeOpen = true }) { Text("做一个资料模块") }
        if (makeOpen) app.fds.modules.ModuleMakerWizard(onClose = { makeOpen = false })
    }
}
