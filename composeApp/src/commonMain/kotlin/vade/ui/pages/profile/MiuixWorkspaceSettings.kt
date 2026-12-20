package vade.ui.pages.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.RadioButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import vade.ui.buildconfig.VadeBuildConfig

/**
 * Local-only settings for the desktop/Web workspace. The surrounding VadeTheme
 * supplies the official Miuix theme. The route owner controls the preference
 * store and connection separately; this UI never reads or writes workspace
 * credentials and is not a replacement for Android's ProfilePage.
 */
@Composable
internal fun MiuixWorkspaceSettings(
    themeMode: VadeThemeMode,
    onThemeModeChange: (VadeThemeMode) -> Unit,
    preferenceSaveFailed: Boolean,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    var aboutExpanded by remember { mutableStateOf(false) }
    Box(
        modifier = modifier.padding(contentPadding).fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 680.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                Text(
                    text = "外观",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        .semantics { heading() },
                    style = MiuixTheme.textStyles.title4,
                )
                Column(Modifier.selectableGroup()) {
                    VadeThemeMode.entries.forEach { option ->
                        val selected = option == themeMode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { if (!selected) onThemeModeChange(option) },
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(option.label(), style = MiuixTheme.textStyles.main)
                        }
                    }
                }
                if (preferenceSaveFailed) {
                    Text(
                        text = "设置仅在本次生效，未能保存到本机。",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MiuixTheme.textStyles.body2,
                    )
                }
            }
            Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                Button(
                    onClick = { aboutExpanded = !aboutExpanded },
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 48.dp,
                    cornerRadius = 12.dp,
                ) {
                    Text(if (aboutExpanded) "收起关于 Vade" else "关于 Vade")
                }
                if (aboutExpanded) {
                    Column(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("版本 ${VadeBuildConfig.VERSION}")
                        Text("Apache-2.0")
                    }
                }
            }
        }
    }
}
