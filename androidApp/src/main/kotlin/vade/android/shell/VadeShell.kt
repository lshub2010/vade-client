package vade.android.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import vade.ui.app.InputFocus
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import com.kyant.backdrop.backdrops.layerBackdrop
import vade.android.design.glass.LocalLiquidReducedMotion
import vade.android.design.glass.rememberVadeBackdrop
import vade.android.design.motion.rememberReducedMotion
import vade.android.design.tokens.VadeDesign
import vade.ui.app.AppBackStack
import vade.ui.app.BackLayer
import vade.ui.app.LocalAppBackStack
import vade.ui.app.ShellTier
import vade.ui.app.shellLayoutFor
import vade.ui.app.navigationFor
import vade.ui.ds.theme.LocalAppearance
import vade.ui.ds.theme.Skin

/**
 * Scrollable panes draw all the way under the chrome. Apply this as *content* padding
 * (inside verticalScroll, or as LazyColumn contentPadding). Detail and drawer are already
 * inset, so a fixed composer and the drawer header never have to account for the dock.
 */
val LocalShellPadding = compositionLocalOf { PaddingValues() }

/** Can be used by a list item to close the drawer even when reselecting the same row. */
val LocalCloseSessionDrawer = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * The host owns routes, the connection and its subscriptions. This shell never opens a
 * second socket when the available width changes. The two optional panes are real slots:
 * a missing pane doesn't leave behind a divider, empty navigation item or inert button.
 */
@Composable
fun VadeShell(
    selected: Int,
    onSelect: (Int) -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onNestedBack: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onNew: (() -> Unit)? = null,
    activityCount: Int = 0,
    proposalCount: Int = 0,
    onProposals: (() -> Unit)? = null,
    approvalCount: Int = 0,
    onApprovals: (() -> Unit)? = null,
    approvalBanner: (@Composable () -> Unit)? = null,
    connected: Boolean? = null,
    listPane: (@Composable () -> Unit)? = null,
    detailOpen: Boolean = false,
    sidePane: (@Composable () -> Unit)? = null,
    sidePaneOwner: Any? = null,
    detailKey: String? = null,
    barStyle: VadeBarStyle = VadeBarStyle.FloatingBlur,
    connectionLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val t = VadeDesign.tokens
    val backdrop = rememberVadeBackdrop()
    val reduceMotion = rememberReducedMotion()
    val keyboardMode = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val reduced = reduceMotion || keyboardMode
    val input = remember { NavigationInput() }
    val arrival = rememberPageArrival(
        PageAddress(selected, if (selected == 0 && detailOpen) 1 else 0),
        keyboard = input.keyboard ?: keyboardMode, reduced = reduceMotion,
    )
    val owner = remember(arrival, keyboardMode, reduceMotion) {
        PageOwner(arrival, input, keyboardMode, reduceMotion)
    }
    val stack = LocalAppBackStack.current ?: remember { AppBackStack() }
    val canBack = onBack != null || stack.isHandling
    val dispatchBack: () -> Unit = { if (!stack.dispatch()) onBack?.invoke() }
    // Child dialogs may intercept system Back; within the shared stack alerts outrank drawers.
    BackHandler(enabled = canBack, onBack = dispatchBack)
    val rootFocus = remember { FocusRequester() }
    CompositionLocalProvider(
        LocalAppBackStack provides stack,
        LocalPageOwner provides owner,
        LocalLiquidReducedMotion provides reduced,
    ) {
        ShellViewport(modifier, approvalBanner) {
            val density = LocalDensity.current
            val direction = LocalLayoutDirection.current
            val horizontal = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
            val edges = horizontal.asPaddingValues()
            val width = maxWidth - edges.calculateLeftPadding(direction) - edges.calculateRightPadding(direction)
            val skin = LocalAppearance.current?.skin ?: Skin.Miuix
            // Glass is a treatment of Miuix, not another adaptive navigation family.
            val layout = shellLayoutFor(width).navigationFor(if (skin == Skin.Glass) Skin.Miuix else skin,
                if (barStyle == VadeBarStyle.FloatingBlur) VadeBarStyle.Floating else barStyle)
            val compact = layout.tier == ShellTier.Compact
            val bottom = layout.showsBottomBar
            val list = listPane.takeIf { selected == 0 }
            val split = list != null && layout.twoPane
            val drawerEnabled = compact && detailOpen && list != null
            val panelEnabled = layout.hasRightPanel && sidePane != null
            var drawer by rememberSaveable(detailKey, selected, drawerEnabled) { mutableStateOf(false) }
            // Never restore an open panel into a different session or connection.
            var panel by remember(selected, detailKey, panelEnabled, sidePaneOwner) { mutableStateOf(false) }
            val closeDrawer: () -> Unit = { drawer = false }
            BackLayer(enabled = panel && panelEnabled, onBack = { panel = false })
            BackLayer(enabled = drawer && drawerEnabled, onBack = closeDrawer)
            val actions = headerActions(
                onSearch, onNew, approvalCount, onApprovals, proposalCount, onProposals,
                onPanel = if (panelEnabled) ({ panel = !panel }) else null, panelOpen = panel,
            )
            val bottomInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Bottom)
            val bottomSafe = bottomInsets.asPaddingValues().calculateBottomPadding()
            val fixed = barStyle == VadeBarStyle.Fixed
            val gutter = if (fixed) t.metrics.zero else t.spacing.space12
            val showBar = bottom && !(detailOpen && !split) && WindowInsets.ime.getBottom(density) == 0
            val footer = bottomSafe + if (showBar) dockHeight() + gutter else t.metrics.zero
            val largePageTitle = maxHeight >= 420.dp && WindowInsets.ime.getBottom(density) == 0
            val scrollPadding = PaddingValues(bottom = footer)
            val choose: (Int) -> Unit = { index ->
                when (tabAction(index, selected, detailOpen, list != null, split, compact)) {
                    ShellAction.OpenList -> drawer = true
                    ShellAction.KeepDetail -> Unit
                    ShellAction.CloseDetail -> if (onBack != null) onBack() else onSelect(index)
                    ShellAction.Select -> { drawer = false; panel = false; onSelect(index) }
                }
            }
            val underlying = if (drawer && drawerEnabled) Modifier.clearAndSetSemantics {} else Modifier
            Box(
                Modifier.fillMaxSize().observeNavigationInput(input).onKeyEvent { event ->
                    when {
                        event.type != KeyEventType.KeyDown || event.nativeKeyEvent.repeatCount > 0 -> false
                        event.key == Key.Escape && (onNestedBack != null || canBack) -> {
                            if (onNestedBack != null) onNestedBack() else dispatchBack()
                            true
                        }
                        drawer || InputFocus.isTextInputFocused || event.isAltPressed || event.isShiftPressed -> false
                        !event.isMetaPressed && !event.isCtrlPressed -> false
                        event.key == Key.K && onSearch != null -> { onSearch(); true }
                        event.key == Key.N && onNew != null -> { onNew(); true }
                        event.key == Key.One -> { choose(0); true }
                        event.key == Key.Two -> { choose(1); true }
                        event.key == Key.Three -> { choose(2); true }
                        event.key == Key.Four || event.key == Key.Comma -> { choose(3); true }
                        else -> false
                    }
                }.focusRequester(rootFocus).focusable(),
            ) {
                // This focus target is subcomposed by BoxWithConstraints. Request from the
                // same composition so a first frame cannot race its attachment.
                LaunchedEffect(rootFocus) { if (!drawer) rootFocus.requestFocus() }
                // Measure the toolbar in normal flow. The stock Miuix large title can
                // grow with type size; no guessed height or duplicated status-bar inset.
                Column(Modifier.fillMaxSize().then(underlying)) {
                    val headerModifier = Modifier.fillMaxWidth().windowInsetsPadding(horizontal)
                    if (detailOpen) {
                        ConversationHeader(
                            title, connected, connectionLabel, if (onApprovals != null) approvalCount else 0,
                            titleMotion = arrival.layer(title = true), actions = actions,
                            onBack = if (onBack != null) dispatchBack else null,
                            onList = if (drawerEnabled) ({ drawer = true }) else null,
                            modifier = headerModifier.background(t.colors.background),
                        )
                    } else {
                        PageHeader(
                            title, onNestedBack, actions, material = skin == Skin.Material,
                            large = largePageTitle,
                            subtitle = if (selected == 0) connectionLabel.orEmpty() else "",
                            modifier = headerModifier,
                        )
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        // Capture only the canvas, never the overlay that samples it.
                        Row(
                            Modifier.fillMaxSize().layerBackdrop(backdrop).background(t.colors.background)
                                .windowInsetsPadding(horizontal).consumeWindowInsets(bottomInsets),
                        ) {
                            if (!bottom) {
                                // Reserve precisely the same route width in all three styles.
                                // The frosted overlay can sample this low-key canvas tint.
                                Spacer(Modifier.width(layout.railWidth).fillMaxHeight().background(
                                    Brush.verticalGradient(listOf(t.colors.accent.copy(alpha = .10f), Color.Transparent)),
                                ))
                            }
                            if (split) {
                                // A push on a tablet moves the detail only, never its source list.
                                val moveList = if (arrival.changesTab) arrival.layer() else Modifier
                                Box(Modifier.width(layout.listWidth).fillMaxHeight().clipToBounds().then(moveList)) {
                                    CompositionLocalProvider(LocalShellPadding provides scrollPadding) { list() }
                                }
                                VerticalRule(Modifier.padding(scrollPadding))
                            }
                            val scrollsBehindChrome = selected != 0 || list != null && !split && !detailOpen
                            val pane = if (scrollsBehindChrome) Modifier else Modifier.padding(scrollPadding)
                            Box(Modifier.weight(1f).fillMaxHeight().then(pane).clipToBounds().then(arrival.layer())) {
                                if (scrollsBehindChrome) {
                                    CompositionLocalProvider(LocalShellPadding provides scrollPadding) {
                                        if (list != null) list() else content()
                                    }
                                } else content()
                            }
                            if (panel && panelEnabled) {
                                VerticalRule(Modifier.padding(scrollPadding))
                                Box(Modifier.width(layout.panelWidth).fillMaxHeight().padding(scrollPadding)) {
                                    key(sidePaneOwner, detailKey) { sidePane() }
                                }
                            }
                        }
                        if (!bottom) {
                            // Sibling of the captured Row, not its child: never sample the rail itself.
                            NavigationRail(
                                selected, choose, activityCount, proposalCount, backdrop, barStyle, reduced,
                                Modifier.align(Alignment.TopStart).windowInsetsPadding(horizontal)
                                    .width(layout.railWidth).fillMaxHeight().padding(scrollPadding),
                            )
                        }
                        if (showBar) {
                            val margin = when {
                                fixed -> t.metrics.zero
                                width < t.metrics.drawerMaxWidth -> t.spacing.space12
                                else -> t.metrics.navGutter
                            }
                            Box(
                                Modifier.align(Alignment.BottomCenter)
                                    // Paint before padding: tabs stay above the gesture handle, but
                                    // their opaque fixed surface extends under it, edge to edge.
                                    .then(if (fixed) Modifier.fillMaxWidth().background(fixedDockColor()) else Modifier)
                                    .windowInsetsPadding(horizontal)
                                    .padding(bottom = bottomSafe + gutter).padding(horizontal = margin),
                            ) {
                                LiquidBottomTabs(
                                    selected, choose, activityCount, proposalCount, backdrop, barStyle, reduced,
                                    if (fixed) Modifier else Modifier.widthIn(max = t.metrics.navMaxWidth),
                                )
                            }
                        }
                    }
                }
                if (drawerEnabled) SessionDrawer(drawer, reduced, closeDrawer, list)
            }
        }
    }
}

/**
 * Measure the live notice before the viewport, not over it. Its actual height (including
 * wrapping) moves the toolbar, drawer, rail and scroll panes together in the same frame.
 * The top safe inset is consumed exactly once; an absent notice has no height or gap.
 */
@Composable
private fun ShellViewport(
    modifier: Modifier,
    approvalBanner: (@Composable () -> Unit)?,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    Column(
        modifier.fillMaxSize().background(VadeDesign.colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
    ) {
        if (approvalBanner != null) {
            Box(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.Center,
            ) { approvalBanner() }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), content = content)
    }
}

@Composable
private fun VerticalRule(modifier: Modifier) {
    val t = VadeDesign.tokens
    Spacer(modifier.fillMaxHeight().width(t.metrics.strokeHairline).background(t.colors.border))
}
