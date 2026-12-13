package vade.android.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import vade.ui.app.InputFocus
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import com.kyant.backdrop.backdrops.layerBackdrop
import vade.android.design.glass.LocalLiquidReducedMotion
import vade.android.design.glass.rememberVadeBackdrop
import vade.android.design.glass.vadeHeaderGlass
import vade.android.design.motion.rememberReducedMotion
import vade.android.design.tokens.VadeDesign
import vade.ui.app.AppBackStack
import vade.ui.app.BackLayer
import vade.ui.app.LocalAppBackStack
import vade.ui.app.ShellTier
import vade.ui.app.shellLayoutFor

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
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onNew: (() -> Unit)? = null,
    activityCount: Int = 0,
    proposalCount: Int = 0,
    onProposals: (() -> Unit)? = null,
    approvalCount: Int = 0,
    onApprovals: (() -> Unit)? = null,
    connected: Boolean? = null,
    listPane: (@Composable () -> Unit)? = null,
    detailOpen: Boolean = false,
    sidePane: (@Composable () -> Unit)? = null,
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
        BoxWithConstraints(modifier.fillMaxSize().background(t.colors.background)) {
            val density = LocalDensity.current
            val direction = LocalLayoutDirection.current
            val horizontal = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
            val edges = horizontal.asPaddingValues()
            val width = maxWidth - edges.calculateLeftPadding(direction) - edges.calculateRightPadding(direction)
            val layout = shellLayoutFor(width)
            val compact = layout.tier == ShellTier.Compact
            val bottom = layout.showsBottomBar ||
                (layout.tier == ShellTier.Medium && barStyle != VadeBarStyle.Fixed)
            val list = listPane.takeIf { selected == 0 }
            val split = list != null && layout.twoPane
            val drawerEnabled = compact && detailOpen && list != null
            val panelEnabled = layout.hasRightPanel && sidePane != null
            var drawer by rememberSaveable(detailKey, selected, drawerEnabled) { mutableStateOf(false) }
            var panel by rememberSaveable(selected, panelEnabled) { mutableStateOf(false) }
            val closeDrawer: () -> Unit = { drawer = false }
            BackLayer(enabled = panel && panelEnabled, onBack = { panel = false })
            BackLayer(enabled = drawer && drawerEnabled, onBack = closeDrawer)
            val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            val header = insets.asPaddingValues().calculateTopPadding() + headerHeight()
            val bottomInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Bottom)
            val bottomSafe = bottomInsets.asPaddingValues().calculateBottomPadding()
            val fixed = barStyle == VadeBarStyle.Fixed
            val gutter = if (fixed) t.metrics.zero else t.spacing.space12
            val showBar = bottom && !(detailOpen && !split) && WindowInsets.ime.getBottom(density) == 0
            val footer = bottomSafe + if (showBar) dockHeight() + gutter else t.metrics.zero
            val scrollPadding = PaddingValues(top = header, bottom = footer)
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
                        event.key == Key.Escape && canBack -> { dispatchBack(); true }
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
                Box(Modifier.fillMaxSize().then(underlying)) {
                    // Capture only the canvas, never the overlay that samples it.
                    Row(
                        Modifier.fillMaxSize().layerBackdrop(backdrop).background(t.colors.background)
                            .windowInsetsPadding(horizontal).consumeWindowInsets(bottomInsets),
                    ) {
                        if (!bottom) {
                            NavigationRail(
                                selected, choose, activityCount, proposalCount, reduced,
                                Modifier.width(layout.railWidth).fillMaxHeight().padding(scrollPadding),
                            )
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
                            Box(Modifier.width(layout.panelWidth).fillMaxHeight().padding(scrollPadding)) { sidePane() }
                        }
                    }
                    Box(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth()
                            .height(header + t.metrics.topFadeHeight).vadeHeaderGlass(backdrop),
                    )
                    Header(
                        title, subtitle, connected, connectionLabel, proposalCount,
                        titleMotion = arrival.layer(title = true), backdrop = backdrop, reduced = reduced,
                        onBack = if (onBack != null) dispatchBack else null,
                        onHome = if (selected != 0) ({ choose(0) }) else null,
                        onList = if (drawerEnabled) ({ drawer = true }) else null,
                        onSearch = onSearch, onNew = onNew, onProposals = onProposals,
                        approvalCount = approvalCount, onApprovals = onApprovals,
                        onPanel = if (panelEnabled) ({ panel = !panel }) else null, panelOpen = panel,
                        modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(insets)
                            .pointerInput(Unit) { detectTapGestures {} },
                    )
                    if (showBar) {
                        val margin = when {
                            fixed -> t.metrics.zero
                            width < t.metrics.drawerMaxWidth -> t.spacing.space12
                            else -> t.metrics.navGutter
                        }
                        Box(
                            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(horizontal)
                                .padding(bottom = bottomSafe + gutter).padding(horizontal = margin),
                        ) {
                            LiquidBottomTabs(
                                selected, choose, activityCount, proposalCount, backdrop, barStyle, reduced,
                                if (fixed) Modifier else Modifier.widthIn(max = t.metrics.navMaxWidth),
                            )
                        }
                    }
                }
                if (drawerEnabled) SessionDrawer(drawer, reduced, closeDrawer, list)
            }
        }
    }
}

@Composable
private fun VerticalRule(modifier: Modifier) {
    val t = VadeDesign.tokens
    Spacer(modifier.fillMaxHeight().width(t.metrics.strokeHairline).background(t.colors.border))
}
