package vade.ui.navigation

import androidx.compose.runtime.*

val LocalRouteSafety = staticCompositionLocalOf<RouteSafety?> { null }

/** Workspace outboxes are installed by their own paired host, never restored from an incoming URL. */
val LocalRouteQueuePending = staticCompositionLocalOf<(String) -> Boolean> { { true } }

/** Register a live check even when no text has been committed (IME, modal, picker, wire request). */
@Composable
fun GuardInboundRoute(blocked: () -> Boolean) {
    val scope = LocalRouteSafety.current
    val now by rememberUpdatedState(blocked)
    DisposableEffect(scope) {
        val forget = scope?.observe { now() }
        onDispose { forget?.invoke() }
    }
}
