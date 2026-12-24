package vade.android.features.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.window.WindowListPopup
import vade.android.design.glass.VadeLiquidTextButton
import vade.android.design.tokens.VadeDesign
import vade.ui.navigation.GuardInboundRoute

/** Action menus are not selection lists: announce actions as buttons, never radio items. */
@Composable
internal fun ChatMenu(show: Boolean, dismiss: () -> Unit, content: @Composable () -> Unit) {
    GuardInboundRoute { show }
    WindowListPopup(show = show, onDismissRequest = dismiss) {
        ListPopupColumn(content = content)
    }
}

@Composable
internal fun ChatMenuAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    BasicComponent(
        modifier = Modifier.semantics { if (!enabled) disabled() },
        role = Role.Button,
        title = label,
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
internal fun ChatButton(
    label: String, enabled: Boolean = true, primary: Boolean = false, selected: Boolean? = null,
    onClick: () -> Unit,
) {
    VadeLiquidTextButton(label, onClick, enabled = enabled, primary = primary, selected = selected)
}

/** Leave actions accessible above the IME and scroll long prompts/URLs independently. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatDialog(
    title: String,
    dismiss: () -> Unit,
    show: Boolean = true,
    body: @Composable ColumnScope.() -> Unit,
    actions: @Composable () -> Unit,
) {
    GuardInboundRoute { show }
    val t = VadeDesign.tokens
    WindowDialog(
        show = show,
        title = title,
        titleColor = t.colors.textPrimary,
        backgroundColor = t.colors.surface,
        onDismissRequest = dismiss,
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(t.spacing.space16)) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(t.spacing.space8),
                content = body,
            )
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(t.spacing.space8, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(t.spacing.space8),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) { actions() }
        }
    }
}
