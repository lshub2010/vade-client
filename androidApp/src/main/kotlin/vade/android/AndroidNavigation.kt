package vade.android

import android.content.Intent
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import vade.android.integration.VadeConnection
import vade.ui.navigation.RouteAttempt
import vade.ui.navigation.externallyRoutableSetting
import vade.ui.pages.modules.CheckedNavigation
import vade.ui.pages.modules.NavigationRequest
import vade.ui.pages.modules.resolve

/** Never deserialize extras, take URI grants, or forward a VIEW intent to other components. */
internal fun Intent.navigationRequest(cold: Boolean): NavigationRequest? {
    if (action != Intent.ACTION_VIEW || flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val raw = if (selector == null && clipData == null && type == null) dataString else null
    return if (cold) NavigationRequest.launch(raw) else NavigationRequest.current(raw)
}

@Composable
internal fun AndroidNavigation(
    request: NavigationRequest?, connection: VadeConnection, origin: () -> List<Any?>,
    blocked: () -> Boolean, open: (CheckedNavigation) -> Unit, reject: (String) -> Unit,
) {
    val currentOrigin by rememberUpdatedState(origin)
    val busy by rememberUpdatedState(blocked)
    val navigate by rememberUpdatedState(open)
    LaunchedEffect(request, connection) {
        if (request == null || !request.pending) return@LaunchedEffect
        val attempt = RouteAttempt({ currentOrigin() }, { busy() }, connection.conversations::hasPending)
        if (!attempt.check()) {
            request.discard()
            reject("请先处理当前输入或操作，再重新打开链接。")
            return@LaunchedEffect
        }
        val ready = !request.cold || withTimeoutOrNull(5_000) {
            snapshotFlow { connection.busy }.first { !it }
            connection.restoredAtLaunch
        } == true
        val sources = connection.sources
        if (!ready || sources == null || connection.busy || !attempt.check()) {
            request.discard()
            reject("当前无法跳转，请检查连接并先处理未完成的操作。")
            return@LaunchedEffect
        }
        val target = request.resolve(sources, panel = false)
        if (target == null) {
            reject("无法打开链接。请确认当前连接、访问权限和目标是否仍然有效。")
            return@LaunchedEffect
        }
        if (target is CheckedNavigation.Settings && !externallyRoutableSetting(target.tab, android = true)) {
            reject("设备管理不能通过链接打开，请从应用内的管理页面进入。")
            return@LaunchedEffect
        }
        val opened = attempt.apply((target as? CheckedNavigation.Session)?.row?.id, live = {
            !connection.busy && sources === connection.sources && target.client === connection.client && target.current()
        }) { navigate(target) }
        if (!opened) reject("正在处理当前操作或待发消息，未跳转。请从列表手动进入。")
    }
}
