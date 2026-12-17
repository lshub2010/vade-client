package vade.android.shell

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import vade.android.design.glass.VadeGlassTier
import kotlin.math.abs
import kotlin.math.roundToInt

/** Same order as the four saved destinations. Use indices only at this boundary. */
internal const val DestinationCount = 4
internal const val SelectionTint = .08f
internal const val RailGlassTint = .94f

internal enum class RailFace { Edge, Solid, Frosted, FrostedFallback }

internal data class RailChrome(val face: RailFace, val outerInset: Dp) {
    val fixed: Boolean get() = face == RailFace.Edge
    // Keep 56dp / 64dp targets regardless of treatment in the 72dp / 80dp slot.
    val itemInset: Dp get() = 8.dp - outerInset
}

internal fun railChrome(style: VadeBarStyle, tier: VadeGlassTier): RailChrome = when (style) {
    VadeBarStyle.Fixed -> RailChrome(RailFace.Edge, 0.dp)
    VadeBarStyle.Floating -> RailChrome(RailFace.Solid, 4.dp)
    VadeBarStyle.FloatingBlur -> RailChrome(
        if (tier == VadeGlassTier.Flat) RailFace.FrostedFallback else RailFace.Frosted,
        4.dp,
    )
}

typealias VadeBarStyle = vade.ui.ds.theme.NavigationStyle

internal enum class ShellAction { Select, OpenList, KeepDetail, CloseDetail }

internal fun tabAction(
    target: Int, selected: Int, detailOpen: Boolean, hasList: Boolean,
    twoPane: Boolean, compact: Boolean,
): ShellAction = when {
    target != 0 || selected != 0 || !detailOpen || !hasList -> ShellAction.Select
    twoPane -> ShellAction.KeepDetail
    compact -> ShellAction.OpenList
    else -> ShellAction.CloseDetail
}

/** Pointer pixels → fractional tab index; soften overscroll but cap it at the given limit. */
internal fun tabPosition(x: Float, width: Float, limit: Float, rtl: Boolean): Float {
    if (width <= 0f || !width.isFinite() || !x.isFinite()) return 0f
    val slot = width / DestinationCount
    val raw = (if (rtl) width - x else x) / slot - .5f
    val capped = raw.coerceIn(0f, (DestinationCount - 1).toFloat())
    val distance = raw - capped
    val max = limit.coerceAtLeast(0f) / slot
    return if (max == 0f) capped else capped + max * distance / (max + abs(distance))
}

internal fun nearestTab(value: Float): Int =
    if (!value.isFinite()) 0 else value.roundToInt().coerceIn(0, DestinationCount - 1)

internal fun badgeText(count: Int): String? = when {
    count <= 0 -> null
    count > 99 -> "99+"
    else -> count.toString()
}

/** Tab names already live in bottom navigation / the rail. Never reserve a second title row. */
internal enum class HeaderMode { None, Actions, Detail }

internal fun headerMode(title: String?, hasBack: Boolean, hasActions: Boolean): HeaderMode = when {
    title != null || hasBack -> HeaderMode.Detail
    hasActions -> HeaderMode.Actions
    else -> HeaderMode.None
}

/** Keep the composer one tap away. Overflow is itself one full-sized target. */
internal fun headerSlots(
    available: Float, titleMin: Float, target: Float, actionCount: Int,
): Int {
    if (actionCount <= 0 || target <= 0f) return 0
    val slots = ((available - titleMin) / target).toInt().coerceAtLeast(1)
    return if (slots >= actionCount) actionCount else slots - 1
}

/** Distinguish a deliberate flick toward the edge from a drag reversed before release. */
internal fun dismissDrawer(
    visibleFraction: Float, velocityTowardEdge: Float, flingThreshold: Float,
): Boolean = when {
    velocityTowardEdge >= flingThreshold -> true
    velocityTowardEdge <= -flingThreshold -> false
    else -> visibleFraction < .65f
}

internal fun notificationLabel(index: Int, count: Int): String? = when {
    count <= 0 -> null
    index == 1 -> "$count 条活动通知"
    index == 2 -> "$count 条技能提案待审核"
    else -> null
}
