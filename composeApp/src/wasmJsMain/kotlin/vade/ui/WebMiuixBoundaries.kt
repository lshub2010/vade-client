package vade.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.admin.WorkspaceAdminAccess
import vade.ui.app.WorkspaceAdmin
import vade.ui.ds.theme.VadeTheme

/** An explicit null admin grant; supplying the object bypasses old admin-preference fallback. */
internal object BrowserDataPlaneOnly : WorkspaceAdmin {
    override val state: StateFlow<WorkspaceAdminAccess?> = MutableStateFlow(null)
    override fun close() = Unit

    @Composable
    override fun Controls() {
        Card(Modifier.fillMaxWidth()) {
            Text("独立管理端", style = MiuixTheme.textStyles.title4)
            Text("网页配对不授予管理权限。请使用 Core 管理员提供的独立 HTTPS 管理端。")
        }
    }
}

/** No credential field is ever composed in an insecure or embedded Web document. */
@Composable
internal fun BrowserOriginRequired() {
    VadeTheme {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = { SmallTopAppBar(title = "偕行 · Vade") },
        ) { contentPadding ->
            Column(
                Modifier.fillMaxSize().padding(contentPadding).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Card(Modifier.widthIn(max = 600.dp).fillMaxWidth()) {
                    Text("无法在这里连接 Core", style = MiuixTheme.textStyles.title3)
                    Text("请在独立浏览器标签页打开你信任的 Core HTTPS 站点，再进行配对。")
                }
            }
        }
    }
}
