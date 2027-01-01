package vade.android.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import vade.android.design.motion.VadeMotion
import vade.android.design.tokens.VadeDesign
import vade.android.design.tokens.VadeTokens

/** Deliberately not a session id, title, endpoint or data revision. Those updates must be instant. */
internal data class PageAddress(val tab: Int, val depth: Int)

internal data class PagePose(val offset: Dp, val opacity: Float) {
    fun remaining(progress: Float): PagePose {
        val left = 1f - progress.coerceIn(0f, 1f)
        return PagePose(offset * left, 1f - (1f - opacity) * left)
    }
}

internal data class PagePlan(
    val start: PagePose, val duration: Int, val changesTab: Boolean, val curve: Easing,
)

/** Return null on first mount, same-location updates, shortcuts and nested redirects during a tab change. */
internal fun pagePlan(
    from: PageAddress?, to: PageAddress, tokens: VadeTokens, keyboard: Boolean, reduced: Boolean,
    rtl: Boolean, nested: Boolean = false, parentMoving: Boolean = false, interrupted: PagePose? = null,
): PagePlan? {
    if (from == null || from == to || keyboard || parentMoving) return null
    val tabChange = from.tab != to.tab
    if (nested && tabChange) return null
    val back = !tabChange && to.depth < from.depth
    val forward = if (tabChange) to.tab > from.tab else !back
    val direction = if (forward != rtl) 1f else -1f
    val travel = if (reduced) tokens.metrics.zero else when {
        tabChange -> tokens.spacing.space20
        back -> tokens.spacing.space16
        else -> tokens.spacing.space32
    } * direction
    // Retarget an interrupted handoff without flashing back to the initial opacity. For a rapid
    // reversal, settle in place rather than teleporting to the opposite side of the reading line.
    val offset = when {
        interrupted == null -> travel
        interrupted.offset.value * travel.value <= 0f -> tokens.metrics.zero
        else -> interrupted.offset
    }
    val opacity = interrupted?.opacity ?: if (reduced) .82f else .48f
    val duration = if (back || reduced || interrupted != null) tokens.motion.fastMs else tokens.motion.standardMs
    return PagePlan(PagePose(offset, opacity), duration, tabChange, tokens.motion.enter)
}

/** Android does not always change InputMode before delivering Ctrl+number or Escape. Observe,
 * never consume, the event at the host so Enter on a child and delayed shortcuts behave alike. */
internal class NavigationInput {
    var keyboard: Boolean? = null
}

internal fun Modifier.observeNavigationInput(input: NavigationInput): Modifier =
    onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) input.keyboard = it.key != Key.Back
        false
    }.pointerInput(input) {
        awaitPointerEventScope {
            while (true) {
                if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) {
                    input.keyboard = false
                }
            }
        }
    }

/** One live route, not AnimatedContent: no outgoing RPC collectors, pickers, forms or drafts. */
internal class PageArrival(val address: PageAddress, private val plan: PagePlan?) {
    private val progress = Animatable(if (plan == null) 1f else 0f)
    val changesTab get() = plan?.changesTab == true

    suspend fun run() {
        if (plan != null) progress.animateTo(1f, VadeMotion.tween(durationMs = plan.duration, easing = plan.curve))
    }

    fun unfinished(): PagePose? = plan?.let {
        val fraction = progress.value
        if (fraction < 1f) it.start.remaining(fraction) else null
    }

    // Read the animation only at draw time. The title shares the same clock but travels less;
    // no change to hit targets, scroll position, IME padding or the backdrop sampling rectangle.
    fun layer(title: Boolean = false): Modifier {
        val start = plan?.start ?: return Modifier
        return Modifier.graphicsLayer {
            val left = 1f - progress.value
            translationX = start.offset.toPx() * left * if (title) .35f else 1f
            alpha = 1f - (1f - start.opacity) * left
        }
    }
}

private class ArrivalHistory {
    var committed: PageArrival? = null
}

@Composable
internal fun rememberPageArrival(
    address: PageAddress, keyboard: Boolean, reduced: Boolean, parent: PageArrival? = null,
): PageArrival {
    val history = remember { ArrivalHistory() }
    val tokens = VadeDesign.tokens
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val arrival = remember(address, rtl, reduced, keyboard) {
        // Read the outgoing pose exactly once, not for every frame of the outgoing effect.
        Snapshot.withoutReadObservation {
            val last = history.committed
            PageArrival(address, pagePlan(
                last?.address, address, tokens, keyboard, reduced, rtl,
                nested = parent != null, parentMoving = parent?.unfinished() != null,
                interrupted = last?.unfinished(),
            ))
        }
    }
    // An abandoned composition never advances the navigation history. Changing the target
    // cancels the previous effect immediately; the incoming layer is ready on its first frame.
    SideEffect { history.committed = arrival }
    LaunchedEffect(arrival) { arrival.run() }
    return arrival
}

internal class PageOwner(
    val arrival: PageArrival,
    val input: NavigationInput,
    val keyboardMode: Boolean,
    val reduced: Boolean,
)

internal val LocalPageOwner = compositionLocalOf<PageOwner?> { null }

/** Call above a nested route's key, so history survives changes of page, not just data refreshes. */
@Composable
internal fun Modifier.secondaryPageMotion(tab: Int, depth: Int): Modifier {
    val owner = LocalPageOwner.current ?: return this
    val arrival = rememberPageArrival(
        PageAddress(tab, depth), owner.input.keyboard ?: owner.keyboardMode, owner.reduced, owner.arrival,
    )
    return this.then(arrival.layer())
}
