package vade.ui.app

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.StateFlow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import kotlinx.coroutines.flow.MutableStateFlow
import vade.ui.admin.parseAdminEndpoint
import vade.ui.admin.WorkspaceAdminAccess
import vade.ui.ds.components.GlassButton
import vade.ui.ds.tokens.VadeDesign

internal interface WorkspaceAdmin {
    val state: StateFlow<WorkspaceAdminAccess?>
    @Composable fun Controls()
    fun close()
}

internal val LocalWorkspaceAdmin = staticCompositionLocalOf<WorkspaceAdmin?> { null }

@Composable
internal fun AdminSecret(label: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    TextField(value, change, label = label, enabled = enabled, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun AdminButton(label: String, enabled: Boolean, click: () -> Unit) {
    if (LocalMiuixWorkspace.current) WorkspaceButton(label, click, Modifier.fillMaxWidth(), enabled)
    else GlassButton(onClick = click, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
internal fun AdminNote(text: String, warning: Boolean = false) {
    Text(text, style = VadeDesign.typography.caption,
        color = if (warning) VadeDesign.colors.danger else VadeDesign.colors.textSecondary)
}

/** FR-9.16: browsing the separate admin SPA is not a grant to the data-plane app. */
internal fun externalAdminAddress(value: String, origin: EntryEndpoint): String? {
    val endpoint = parseAdminEndpoint(value) ?: return null
    if (!endpoint.isSecure || (origin.host.equals(endpoint.host, true) && origin.port == endpoint.port)) return null
    return endpoint.baseUrl
}

internal class WebWorkspaceAdmin(
    private val origin: EntryEndpoint, private val open: (String) -> Unit,
) : WorkspaceAdmin {
    override val state: StateFlow<WorkspaceAdminAccess?> = MutableStateFlow(null)
    override fun close() = Unit

    @Composable
    override fun Controls() {
        var address by remember(origin) { mutableStateOf("") }
        val target = externalAdminAddress(address, origin)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("独立管理站点", style = VadeDesign.typography.body, color = VadeDesign.colors.onSurface)
            AdminNote("网页配对不包含管理权限。请填写管理员提供的独立 HTTPS 地址，在新标签页核对站点和证书后登录。不要在此粘贴绑定链接或密码。")
            TextField(address, { address = it }, label = "管理地址，例如 https://core.example:8444",
                singleLine = true, modifier = Modifier.fillMaxWidth())
            if (address.isNotEmpty() && target == null) {
                AdminNote("请使用独立的 HTTPS 地址，不含路径、凭据或查询参数。", warning = true)
            }
            if (target != null) AdminNote("前往 $target。若浏览器拦截了新标签页，请手动打开此地址。")
            AdminButton("打开管理登录页", target != null) { target?.let { open("$it/#/login") } }
            AdminButton("查看 Core 本机模块", target != null) { target?.let { open("$it/#/nodes") } }
            AdminButton("查看技能", target != null) { target?.let { open("$it/#/skills") } }
            AdminButton("查看记忆", target != null) { target?.let { open("$it/#/memory") } }
            AdminNote("浏览器管理会话只读，不会授权此页。需要编辑时请使用已绑定的桌面或安卓客户端。")
        }
    }
}
