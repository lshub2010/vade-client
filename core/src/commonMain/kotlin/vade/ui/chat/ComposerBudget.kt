package vade.ui.chat

import vade.ui.protocol.vadeCodePointCount

/** C-05 counts Unicode code points, not Kotlin's UTF-16 units. Never split or truncate a draft. */
class ComposerBudget private constructor(val count: Int) {
    val overLimit get() = count > MAX
    val hint get() = if (overLimit) {
        "$count / $MAX · 请拆分为 ${1 + (count - 1) / MAX} 条或更多消息"
    } else "$count / $MAX"

    companion object {
        const val MAX = 32_000
        private const val WARN = MAX - 2_000

        /** Common typing path does no scan and creates no object. */
        internal fun forText(text: String): ComposerBudget? {
            if (text.length < WARN) return null
            val count = text.vadeCodePointCount()
            return if (count < WARN) null else ComposerBudget(count)
        }
    }
}
