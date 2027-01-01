package vade.android.features.chat

import vade.ui.chat.AttachmentState

internal enum class EnterAction { Pass, Consume, Submit }

/**
 * An IME can commit its composing region on Enter DOWN. A clean UP on its own is
 * never authorization to submit; only the same unchanged shortcut may do that.
 */
internal class ComposerEnter {
    private class Press(val time: Long, val device: Int, val claimed: Boolean) {
        var armed = claimed
    }
    private var press: Press? = null

    fun invalidate() { press?.armed = false }

    fun key(
        time: Long, device: Int, down: Boolean, repeated: Boolean,
        shortcut: Boolean, composing: Boolean, cancelled: Boolean,
    ): EnterAction {
        val allowed = shortcut && !composing && !cancelled
        val held = press?.takeIf { it.time == time && it.device == device }
        if (down && !repeated && held == null) {
            press = Press(time, device, allowed)
            return if (allowed) EnterAction.Consume else EnterAction.Pass
        }
        if (held == null) return EnterAction.Pass
        if (!allowed) held.armed = false
        if (!down) press = null
        return when {
            !held.claimed -> EnterAction.Pass
            down || !held.armed -> EnterAction.Consume
            else -> EnterAction.Submit
        }
    }
}

internal data class ComposerUploads(val blocked: Boolean, val progress: String?)

internal fun composerUploads(
    staged: List<AttachmentState>, checking: Int, editing: Boolean,
): ComposerUploads {
    val files = if (editing) emptyList() else staged
    val done = files.count { it == AttachmentState.Uploaded }
    val total = files.size + checking.coerceAtLeast(0)
    val active = checking > 0 || files.any { it == AttachmentState.Uploading || it == AttachmentState.Validating }
    return ComposerUploads(done < total, if (active) "$done/$total" else null)
}
