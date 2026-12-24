package vade.android.features.chat

import androidx.compose.ui.unit.Dp
import vade.android.design.tokens.VadeTokens

/** Keep the 48dp action row and one padded line in short IME windows; the pending
 * answer lives beside the editor, so it never takes another row out of this budget. */
internal fun VadeTokens.composerLimit(available: Dp, lineHeight: Dp): Dp {
    val editor = maxOf(metrics.touchTargetMin, lineHeight + spacing.space12 * 2)
    val insets = (spacing.space8 + spacing.space4) * 2
    val minimum = editor + metrics.touchTargetMin + insets
    return maxOf(minimum, available * .52f).coerceAtMost(available)
}

internal data class ComposerTools(
    val inlineSpeech: Boolean,
    val showModelName: Boolean,
    val scrollTools: Boolean,
)

private fun VadeTokens.modelNameMinimum(scale: Float) =
    spacing.space12 * 2 + metrics.iconSm + spacing.space8 + spacing.space32 * scale.coerceAtLeast(1f)

/** Reserve the model label and all fixed buttons before spending spare width on gaps. */
internal fun VadeTokens.composerGap(width: Dp, fontScale: Float, tools: ComposerTools, stopAndSend: Boolean): Dp {
    val gaps = 3 + (if (tools.inlineSpeech) 1 else 0) + (if (stopAndSend) 1 else 0)
    val model = if (tools.showModelName) modelNameMinimum(fontScale) else metrics.touchTargetMin
    val spare = width - model - metrics.touchTargetMin * gaps
    return when {
        spare >= spacing.space8 * gaps -> spacing.space8
        spare >= spacing.space4 * gaps -> spacing.space4
        else -> metrics.zero
    }
}

/** Measure the *inner* width, not the screen. The send and stop slots never scroll;
 * only tools can scroll on exceptionally small split panes. */
internal fun VadeTokens.composerTools(
    width: Dp, fontScale: Float, hasSpeech: Boolean, stopAndSend: Boolean,
): ComposerTools {
    val target = metrics.touchTargetMin
    // Attachment, overflow, and either one or two trailing actions.
    val remainder = width - target * (if (stopAndSend) 4 else 3)
    val scale = fontScale.coerceAtLeast(1f)
    val inlineSpeech = hasSpeech && remainder >= target + metrics.modelPillMinWidth * scale
    val modelWidth = if (inlineSpeech) remainder - target else remainder
    // Kyant pill padding, chevron and gap plus space for at least a short name.
    val nameMinimum = modelNameMinimum(scale)
    return ComposerTools(inlineSpeech, modelWidth >= nameMinimum, modelWidth < target)
}
