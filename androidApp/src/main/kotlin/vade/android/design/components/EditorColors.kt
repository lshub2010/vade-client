package vade.android.design.components

import androidx.compose.runtime.Composable
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import vade.android.design.tokens.VadeDesign

/** Opaque in every phone skin, including Glass. The stock focus stroke is not an optical rim. */
@Composable
internal fun phoneEditorColors() = TextFieldDefaults.textFieldColors(
    backgroundColor = VadeDesign.colors.surfaceElevated,
    labelColor = VadeDesign.colors.textSecondary,
    borderColor = VadeDesign.colors.accent,
)
