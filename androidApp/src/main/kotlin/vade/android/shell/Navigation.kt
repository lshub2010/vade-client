package vade.android.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import com.kyant.backdrop.catalog.components.LiquidBottomTabs as KyantLiquidBottomTabs
import com.kyant.backdrop.catalog.components.LiquidBottomTab
import vade.android.design.glass.VadeGlassTier
import vade.android.design.glass.vadeGlassTier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import com.kyant.backdrop.Backdrop
import top.yukonga.miuix.kmp.basic.Text
import vade.android.design.glass.vadeGlass
import vade.android.design.motion.VadeMotion
import vade.android.design.motion.pressScale
import vade.android.design.tokens.VadeDesign
import vade.ui.icon.ShellGlyphs
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons

private val labels = listOf("会话", "活动", "能力", "我的")
private val icons = listOf(VadeIcons.Chat, VadeIcons.Activity, VadeIcons.Grid, VadeIcons.Person)

@Composable
internal fun Counter(count: Int, modifier: Modifier = Modifier, dot: Boolean = false) {
    val text = badgeText(count) ?: return
    val t = VadeDesign.tokens
    // The parent action always reads the real count, even for a visual dot or 99+.
    val measure = if (dot) Modifier.size(t.metrics.statusDot) else
        Modifier.defaultMinSize(t.metrics.badgeDiameter, t.metrics.badgeDiameter)
    Box(
        modifier.then(measure).clearAndSetSemantics {}
            .background(t.colors.danger, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (!dot) Text(
            text, Modifier.padding(horizontal = t.spacing.space4),
            style = t.typography.micro, color = t.colors.onDanger, maxLines = 1,
        )
    }
}

@Composable
private fun Destination(
    index: Int, selected: Boolean, highlighted: Boolean, count: Int, modifier: Modifier,
    reduceMotion: Boolean, onSelect: (Int) -> Unit, rail: Boolean = false,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val t = VadeDesign.tokens
    val foreground = if (highlighted) t.colors.accent else t.colors.textSecondary
    val icon = icons[index]
    val badge = notificationLabel(index, count)
    val shape = if (rail) RoundedCornerShape(t.radii.lg) else CircleShape
    // Only the ink scales. Touch and keyboard targets stay the same size throughout a press.
    BoxWithConstraints(
        modifier.clip(shape)
            .selectable(selected, interactionSource = interaction, role = Role.Tab, onClick = { onSelect(index) })
            .semantics(mergeDescendants = true) { if (badge != null) stateDescription = badge },
        contentAlignment = Alignment.Center,
    ) {
        val small = maxWidth < t.metrics.navBadgeClearance || LocalDensity.current.fontScale > 1.25f
        Column(
            Modifier.pressScale(interaction, reducedMotion = reduceMotion),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(contentAlignment = Alignment.Center) {
                val tint = if (highlighted && rail) Modifier.background(
                    t.colors.accent.copy(alpha = SelectionTint), RoundedCornerShape(t.radii.md),
                ) else Modifier
                Box(Modifier.size(t.metrics.navIconPlate).then(tint), contentAlignment = Alignment.Center) {
                    VadeIcon(
                        if (highlighted) ShellGlyphs.navFilledVariantOf(icon) ?: icon else icon,
                        contentDescription = null, tint = foreground, size = t.metrics.iconLg,
                    )
                }
                Counter(
                    count,
                    Modifier.align(Alignment.TopEnd)
                        .offset(x = if (small) t.metrics.zero else t.spacing.space8),
                    dot = small,
                )
            }
            Text(
                labels[index], color = foreground, style = t.typography.navigation,
                maxLines = if (rail) 2 else 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Matches the measured label line rather than guessing from fontScale (non-linear on Android 14+). */
@Composable
internal fun dockHeight() = with(VadeDesign.tokens) {
    val line = with(LocalDensity.current) { typography.navigation.lineHeight.toDp() }
    maxOf(metrics.navHeight, metrics.navIconPlate + line + spacing.space16)
}

/** A narrow contour follows the actual glyphs, leaving the glass between tabs clear. */
@Composable
private fun DockLabel(label: String, ink: Color) {
    val t = VadeDesign.tokens
    val width = with(LocalDensity.current) { t.metrics.strokeBold.toPx() }
    val style = t.typography.navigation
    val outline = remember(style, width) {
        style.copy(drawStyle = Stroke(width = width, join = StrokeJoin.Round))
    }
    Box(contentAlignment = Alignment.Center) {
        Text(
            label, Modifier.clearAndSetSemantics {},
            color = t.colors.surfaceElevated.copy(alpha = t.glass.dockTintAlpha), style = outline,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(label, color = ink, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The 2.0.2 catalog ships as example source, not in the AAR. Use its actual two rows
 * and combined layer so the travelling lens refracts the real glyphs under the finger.
 * Only one row contributes semantics. No second route dispatch on external selection.
 */
@Composable
private fun CatalogDock(
    selectedIndex: Int, onSelect: (Int) -> Unit, activityCount: Int, proposalCount: Int,
    backdrop: Backdrop, reduceMotion: Boolean, modifier: Modifier,
) {
    val t = VadeDesign.tokens
    val selectedNow by rememberUpdatedState(selectedIndex)
    val select by rememberUpdatedState(onSelect)
    key(if (reduceMotion) selectedIndex else -1) {
        KyantLiquidBottomTabs(
            selectedTabIndex = { selectedNow },
            onTabSelected = { select(it) },
            backdrop = backdrop,
            tabsCount = DestinationCount,
            isLightTheme = !t.isDark,
            accentColor = t.colors.accent,
            containerColor = t.colors.surfaceElevated.copy(alpha = t.glass.dockSurfaceAlpha),
            panelHeight = dockHeight(),
            reducedMotion = reduceMotion,
            onReselect = { select(selectedNow) },
            modifier = modifier.fillMaxWidth().selectableGroup(),
        ) { ink ->
            labels.indices.forEach { i ->
                val count = when (i) { 1 -> activityCount; 2 -> proposalCount; else -> 0 }
                val badge = notificationLabel(i, count)
                val active = selectedIndex == i
                LiquidBottomTab(
                    onClick = { select(i) },
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        selected = active
                        if (badge != null) stateDescription = badge
                    },
                ) {
                    Box(Modifier.size(t.metrics.navIconPlate), contentAlignment = Alignment.Center) {
                        val icon = icons[i]
                        VadeIcon(
                            if (active) ShellGlyphs.navFilledVariantOf(icon) ?: icon else icon, null,
                            tint = ink ?: t.colors.textPrimary, size = t.metrics.iconLg,
                        )
                        val dot = count > 99 || LocalDensity.current.fontScale > 1.25f
                        Counter(count, Modifier.align(Alignment.TopEnd)
                            .offset(x = if (dot) t.metrics.zero else t.spacing.space8), dot)
                    }
                    DockLabel(labels[i], ink ?: t.colors.textSecondary)
                }
            }
        }
    }
}

/** One opaque surface for both the fixed bar and the system gesture inset below it. */
@Composable
internal fun fixedDockColor(): Color = if (LocalAppearance.current?.skin == Skin.Material)
    VadeDesign.colors.surface else VadeDesign.colors.background

/**
 * Read the pointer in the graphics layer. Only crossing a slot boundary recomposes the
 * destination ink. On release the same lens settles from the finger, not from the old tab.
 */
@Composable
internal fun LiquidBottomTabs(
    selected: Int, onSelect: (Int) -> Unit, activityCount: Int, proposalCount: Int,
    backdrop: Backdrop, style: VadeBarStyle, reduceMotion: Boolean, modifier: Modifier = Modifier,
) {
    val t = VadeDesign.tokens
    // The catalog dock invokes lens() unconditionally. API 31–32 must use a blur-only face.
    if (style == VadeBarStyle.FloatingBlur && (LocalAppearance.current?.skin ?: Skin.Miuix) == Skin.Glass &&
        vadeGlassTier(LocalView.current.isHardwareAccelerated) == VadeGlassTier.Refraction
    ) {
        CatalogDock(selected, onSelect, activityCount, proposalCount, backdrop, reduceMotion, modifier)
        return
    }
    val fixed = style == VadeBarStyle.Fixed
    val shape = if (fixed) RectangleShape else CircleShape
    val latestSelect by rememberUpdatedState(onSelect)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val over = with(LocalDensity.current) { t.metrics.dragOvershoot.toPx() }
    val interactions = remember { List(DestinationCount) { MutableInteractionSource() } }
    val pressed by interactions[selected.coerceIn(labels.indices)].collectIsPressedAsState()
    val position = remember { Animatable(selected.toFloat()) }
    var finger by remember { mutableFloatStateOf(selected.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var released by remember { mutableStateOf<Float?>(null) }
    var releaseId by remember { mutableIntStateOf(0) }
    val hover by remember { derivedStateOf { nearestTab(finger) } }
    val active = if (dragging) hover else selected
    LaunchedEffect(dragging, selected, reduceMotion, releaseId) {
        if (dragging) {
            released = null
            position.stop()
        } else if (reduceMotion) {
            position.snapTo(selected.toFloat())
            released = null
        } else {
            val origin = released
            if (origin != null) {
                position.snapTo(origin)
                released = null
            }
            // A short, critically damped correction after direct manipulation, never a
            // decorative bounce. A tap travels between centres with the on-screen curve.
            val settle = if (origin != null) spring<Float>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium,
                visibilityThreshold = VadeMotion.DockSnapThreshold,
            ) else tween(t.motion.standardMs, easing = t.motion.move)
            position.animateTo(selected.toFloat(), settle)
        }
    }
    val gripping = (dragging || pressed) && !reduceMotion
    val stretch by animateFloatAsState(
        if (gripping) VadeMotion.DragScale else 1f,
        animationSpec = tween(if (gripping) t.motion.fastMs else VadeMotion.ReleaseMs, easing = t.motion.enter),
        label = "dockGrip",
    )
    val face = when (style) {
        VadeBarStyle.Fixed -> Modifier.background(fixedDockColor())
        VadeBarStyle.Floating -> Modifier.background(t.colors.surfaceElevated, shape)
            .border(t.metrics.strokeHairline, t.colors.border, shape)
        VadeBarStyle.FloatingBlur -> Modifier.vadeGlass(
            backdrop = backdrop, shape = shape, tintColor = t.colors.surfaceElevated,
            tintAlpha = t.glass.dockTintAlpha, navigationBlur = true,
        )
    }
    BoxWithConstraints(
        modifier.fillMaxWidth().height(dockHeight()).then(face).clip(shape)
            .padding(t.spacing.space4).selectableGroup()
            .pointerInput(rtl, over) {
                var owner: PointerId? = null
                var transferred = false
                fun release() {
                    released = finger
                    releaseId++
                    dragging = false
                }
                try {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            transferred = false
                            owner = null
                            finger = tabPosition(it.x, size.width.toFloat(), over, rtl)
                            dragging = true
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            if (owner == null) owner = change.id
                            if (change.id == owner) {
                                finger = tabPosition(change.position.x, size.width.toFloat(), over, rtl)
                            } else transferred = true
                        },
                        onDragCancel = { release() },
                        onDragEnd = {
                            val next = nearestTab(finger)
                            if (!transferred) latestSelect(next)
                            release()
                        },
                    )
                } finally {
                    dragging = false
                }
            },
    ) {
        val slot = maxWidth / DestinationCount
        Box(
            Modifier.width(slot).fillMaxHeight()
                .graphicsLayer {
                    val x = if (dragging) finger else released ?: position.value
                    translationX = (if (rtl) -1f else 1f) * slot.toPx() * x
                    scaleX = if (reduceMotion) 1f else stretch
                    scaleY = scaleX
                }
                .background(t.colors.accent.copy(alpha = SelectionTint), CircleShape),
        )
        Row(Modifier.fillMaxSize()) {
            labels.indices.forEach { i ->
                Destination(
                    i, selected == i, active == i,
                    when (i) { 1 -> activityCount; 2 -> proposalCount; else -> 0 },
                    Modifier.weight(1f).fillMaxHeight(), reduceMotion, onSelect, interaction = interactions[i],
                )
            }
        }
    }
}

@Composable
internal fun NavigationRail(
    selected: Int, onSelect: (Int) -> Unit, activityCount: Int, proposalCount: Int,
    backdrop: Backdrop, style: VadeBarStyle, reduceMotion: Boolean, modifier: Modifier = Modifier,
) {
    val t = VadeDesign.tokens
    val tier = if (style == VadeBarStyle.FloatingBlur) vadeGlassTier(LocalView.current.isHardwareAccelerated)
        else VadeGlassTier.Flat
    val chrome = railChrome(style, tier)
    val shape = if (chrome.fixed) RectangleShape else RoundedCornerShape(t.radii.xl)
    val rim = t.colors.accent.copy(alpha = .32f)
    val face = when (chrome.face) {
        RailFace.Edge -> Modifier.background(t.colors.surface)
        RailFace.Solid -> Modifier.background(t.colors.surfaceElevated, shape)
            .border(t.metrics.strokeHairline, t.colors.border, shape)
        RailFace.Frosted, RailFace.FrostedFallback -> Modifier.vadeGlass(
            backdrop = backdrop.takeIf { chrome.face == RailFace.Frosted },
            shape = shape,
            tintColor = t.colors.surfaceElevated,
            borderColor = rim,
            borderWidth = t.metrics.strokeBold,
            highlight = false,
            tintAlpha = RailGlassTint,
            navigationBlur = true,
        )
    }
    val density = LocalDensity.current
    val extraLine = if (density.fontScale > 1.25f) with(density) { t.typography.navigation.lineHeight.toDp() }
        else t.metrics.zero
    val height = maxOf(t.metrics.railItemHeight, dockHeight() + extraLine, t.metrics.touchTargetMin)
    Box(modifier, contentAlignment = Alignment.TopStart) {
        Column(
            Modifier.padding(horizontal = chrome.outerInset, vertical = if (chrome.fixed) t.metrics.zero else t.spacing.space8)
                .fillMaxWidth()
                .then(if (chrome.fixed) Modifier.fillMaxHeight() else Modifier)
                .then(face).clip(shape)
                .selectableGroup().verticalScroll(rememberScrollState())
                .padding(horizontal = chrome.itemInset, vertical = t.spacing.space12),
            verticalArrangement = Arrangement.spacedBy(t.spacing.space8),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            labels.indices.forEach { i ->
                Destination(
                    i, selected == i, selected == i,
                    when (i) { 1 -> activityCount; 2 -> proposalCount; else -> 0 },
                    Modifier.fillMaxWidth().height(height), reduceMotion, onSelect, rail = true,
                )
            }
        }
    }
}
