package vade.ui.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowListPopup
import vade.ui.icon.VadeIcon
import vade.ui.icon.VadeIcons
import vade.ui.pages.chat.workspaceFocusRing

/** Official Miuix surface and buttons, floated as one capsule instead of a filled rail. */
@Composable
internal fun MiuixFloatingDestinations(selectedTab: Int, onSelectTab: (Int) -> Unit) {
    val colors = MiuixTheme.colorScheme
    Surface(shape = CircleShape, color = colors.surface, shadowElevation = 6.dp) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                .selectableGroup().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            VadeAppTabs.forEachIndexed { index, tab ->
                val current = index == selectedTab
                val ink = if (current) colors.onSecondaryVariant else colors.onSurfaceSecondary
                IconButton(
                    onClick = { onSelectTab(index) }, minWidth = 48.dp, minHeight = 48.dp,
                    cornerRadius = 24.dp,
                    backgroundColor = if (current) colors.secondaryVariant else Color.Transparent,
                    modifier = Modifier.width(48.dp).miuixKeyboardFocusRing().semantics { selected = current },
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        VadeIcon(tab.icon, null, size = 17.dp, tint = ink)
                        Text(tab.title, style = MiuixTheme.textStyles.footnote1, color = ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** One disclosure in the existing narrow top bar; no permanent second rail or header. */
@Composable
internal fun MiuixDestinationDisclosure(selectedTab: Int, onSelectTab: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val trigger = remember { FocusRequester() }
    val selectedItem = remember { FocusRequester() }
    val colors = MiuixTheme.colorScheme
    BackLayer(enabled = expanded, onBack = { expanded = false })
    Box {
        IconButton(
            onClick = { expanded = !expanded }, minWidth = 44.dp, minHeight = 44.dp,
            modifier = Modifier.focusRequester(trigger).miuixKeyboardFocusRing(visible = !expanded).semantics {
                stateDescription = if (expanded) "已展开" else "已收起"
            },
        ) { VadeIcon(VadeIcons.Grid, "切换功能", size = 21.dp, tint = colors.onSurface) }

        WindowListPopup(
            show = expanded, enableWindowDim = false, minWidth = 176.dp,
            onDismissRequest = { expanded = false },
            onDismissFinished = { trigger.requestFocus() },
        ) {
            ListPopupColumn {
                VadeAppTabs.forEachIndexed { index, tab ->
                    val current = index == selectedTab
                    TextButton(
                        text = tab.title,
                        onClick = { expanded = false; onSelectTab(index) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
                            .then(if (current) Modifier.focusRequester(selectedItem) else Modifier)
                            .workspaceFocusRing().semantics { selected = current },
                        minHeight = 44.dp, cornerRadius = 9.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                        colors = ButtonDefaults.textButtonColors(
                            color = if (current) colors.secondaryVariant else Color.Transparent,
                            textColor = if (current) colors.onSecondaryVariant else colors.onSurface,
                        ),
                    )
                }
            }
            LaunchedEffect(expanded, selectedTab) {
                if (expanded) selectedItem.requestFocus()
            }
        }
    }
}
