package vade.ui.admin

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared Android/Desktop controls with each app's own native password field, actions and typography.
 * No WebView bridge, dynamic admin adapter, saved-state password, navigation arguments or clipboard.
 */
@Composable
fun LocalModuleControls(
    access: LocalModuleAccess,
    enabled: Boolean,
    current: () -> Boolean,
    note: @Composable (String, Boolean) -> Unit,
    action: @Composable (String, Boolean, () -> Unit) -> Unit,
    secret: @Composable (String, (String) -> Unit) -> Unit,
) {
    var open by remember(access) { mutableStateOf(false) }
    if (!open) {
        action("安装模块与查看状态", enabled) { open = true }
        return
    }
    val active by rememberUpdatedState(current)
    val model = remember(access) { LocalModuleDirectory(access) { active() } }
    val scope = rememberCoroutineScope()
    DisposableEffect(model) { onDispose { model.dispose() } }
    LaunchedEffect(model) { model.refresh() }
    val ready = enabled && !model.busy
    val review = model.review
    val watching = review == null && model.rows.any { it.progress }
    LaunchedEffect(model, watching) { if (watching) model.watch() }
    note("安装位置：${access.client.baseUrl} 所在的 Core 主机。只列出主机预先批准的包。", false)
    action("收起本机模块", !model.busy) { open = false }
    if (review != null) {
        key(review) {
            LaunchedEffect(review) {
                delay(90_000)
                model.expire(review)
            }
            var password by remember { mutableStateOf("") }
            note(review.item.description, false)
            note("清单 SHA-256\n${review.item.sha256}", false)
            note(review.warning, true)
            DisposableEffect(review) { onDispose { password = "" } }
            secret(password) { password = it }
            action(review.confirmLabel, ready && LocalModuleDirectory.validPassword(password)) {
                val input = password
                password = ""
                scope.launch { model.confirm(review, input) }
            }
            action("取消", true) {
                password = ""
                model.cancel()
            }
        }
        return
    }
    model.notice?.let { note(it, true) }
    if (model.busy && model.rows.isEmpty()) note("正在核对 Core 的本机模块…", false)
    action("刷新状态", ready) { scope.launch { model.refresh() } }
    if (model.rows.isNotEmpty()) {
        note("以下为上次核对的状态。已认证连接只表示模块已接入，不代表工具配置完成。", false)
        note("涉及目录、凭据或命令授权的模块，请按部署文档单独配置。", false)
    }
    for (row in model.rows) {
        key(row.name) {
            note(row.description, false)
            note(row.state.label, row.state == LocalState.FAILED || row.state == LocalState.BLOCKED)
            row.action?.let { label -> action(label, ready) { model.propose(row) } }
        }
    }
}
