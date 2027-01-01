package vade.ui.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownArrowEndAction
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.window.WindowListPopup
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextButtonColors
import top.yukonga.miuix.kmp.theme.MiuixTheme

// Miuix's default vertical padding can make a single line taller than minHeight.
// Keep the intrinsic height for large type and multiline labels.
internal val WorkspaceButtonPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)

@Composable
internal fun WorkspaceButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: TextButtonColors = ButtonDefaults.textButtonColors(),
) {
    TextButton(
        text = text, onClick = onClick, enabled = enabled, modifier = modifier,
        colors = colors, textStyle = MiuixTheme.textStyles.body2,
        minHeight = 44.dp, minWidth = 64.dp, cornerRadius = 14.dp,
        insideMargin = WorkspaceButtonPadding,
    )
}

@Composable
internal fun WorkspaceTabs(
    tabs: List<String>,
    selectedTabIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
    minWidth: Dp = 72.dp,
) {
    val palette = MiuixTheme.colorScheme
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val height = 20.dp + 24.dp * scale
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Include the Miuix contour's 5 dp inset on each side and the gaps between tabs.
        val required = 10.dp + minWidth * scale * tabs.size + 4.dp * (tabs.size - 1)
        if (maxWidth >= required) {
            TabRowWithContour(
                tabs = tabs, selectedTabIndex = selectedTabIndex, onTabSelected = onTabSelected,
                minWidth = minWidth * scale, height = height, cornerRadius = 10.dp, itemSpacing = 4.dp,
                colors = TabRowDefaults.tabRowColors(
                    backgroundColor = palette.secondaryVariant,
                    selectedBackgroundColor = palette.background,
                    selectedContentColor = palette.primary,
                    contentColor = palette.onSecondaryVariant,
                ),
            )
        } else {
            var expanded by remember(tabs) { mutableStateOf(false) }
            BackLayer(enabled = expanded, onBack = { expanded = false })
            Button(
                onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().miuixKeyboardFocusRing(),
                minHeight = height, cornerRadius = 14.dp, insideMargin = WorkspaceButtonPadding,
            ) {
                Text(tabs[selectedTabIndex], modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body2)
                DropdownArrowEndAction(palette.onSecondaryVariant)
            }
            WindowListPopup(show = expanded, enableWindowDim = false, onDismissRequest = { expanded = false }) {
                ListPopupColumn {
                    tabs.forEachIndexed { index, label ->
                        DropdownImpl(label, tabs.size, index == selectedTabIndex, index) {
                            expanded = false
                            onTabSelected(it)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkspaceActions(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}
