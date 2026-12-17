package vade.ui.app

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import vade.ui.pages.profile.PreferenceBackend

internal enum class DockPane(val label: String) {
    Sessions("会话列表"), Chat("对话"), Artifacts("产物"), Skills("技能"), Tasks("任务链"),
    Terminal("终端"), Capabilities("能力"), Activity("活动"), Memory("记忆"), Settings("设置"),
    Context("会话详情"),
}

internal data class DockLayout(
    val columns: List<List<DockPane>>,
    val widths: List<Int>,
    val heights: Map<DockPane, Int> = emptyMap(),
) {
    val visible: List<DockPane> get() = columns.flatten()

    companion object {
        val Default = DockLayout(
            listOf(listOf(DockPane.Sessions), listOf(DockPane.Chat), listOf(DockPane.Tasks, DockPane.Artifacts)),
            listOf(25, 48, 30), mapOf(DockPane.Tasks to 60, DockPane.Artifacts to 40),
        )
        val TaskFocus = DockLayout(
            listOf(listOf(DockPane.Sessions, DockPane.Artifacts), listOf(DockPane.Chat), listOf(DockPane.Tasks, DockPane.Terminal)),
            listOf(24, 45, 31),
        )
        val EmptyChat = DockLayout(listOf(emptyList(), listOf(DockPane.Chat), emptyList()), Default.widths)
    }
}

/** Fixed IDs and weights only. Unknown or malformed data cannot restore user content or empty the workbench. */
internal object DockLayoutCodec {
    fun encode(layout: DockLayout): String =
        listOf(
            layout.columns.joinToString("/") { col -> col.joinToString(",") { it.name } },
            layout.widths.joinToString(","),
            DockPane.entries.mapNotNull { id -> layout.heights[id]?.let { "${id.name}:$it" } }.joinToString(","),
        ).joinToString("|")

    fun decode(raw: String?): DockLayout {
        if (raw == null || raw.length > 1000) return DockLayout.Default
        val parts = raw.split('|')
        if (parts.size != 3) return DockLayout.Default
        val seen = mutableSetOf<DockPane>()
        fun pane(name: String) = DockPane.entries.firstOrNull { it.name == name }
        val columns = parts[0].split('/').map { col -> col.split(',').mapNotNull(::pane).filter(seen::add) }
        if (columns.size != 3 || seen.isEmpty()) return DockLayout.Default
        val widths = parts[1].split(',').mapNotNull { it.toIntOrNull()?.coerceIn(14, 96) }
            .takeIf { it.size == 3 } ?: DockLayout.Default.widths
        val heights = parts[2].split(',').mapNotNull { token ->
            val id = pane(token.substringBefore(':')) ?: return@mapNotNull null
            val size = token.substringAfter(':', "").toIntOrNull()?.coerceIn(15, 1000) ?: return@mapNotNull null
            id to size
        }.toMap()
        return DockLayout(columns, widths, heights)
    }
}

internal class DesktopDockState(private val backend: PreferenceBackend) {
    private var configured by mutableStateOf(DockLayoutCodec.decode(backend.read(Key)))
    private var listFolded by mutableStateOf(false)
    private var returnFromList: DockPane? = null
    private var contextFolded by mutableStateOf(false)
    private var returnFromContext: DockPane? = null
    private var temporaryContext = false

    // Ctrl+B is a temporary view, not "close pane". Keep the configured slot and its
    // weights even if the user resizes or rearranges other panes while the list is folded.
    val layout by derivedStateOf {
        if (!listFolded && !contextFolded) configured else configured.copy(
            columns = configured.columns.map { column ->
                column.filterNot { (listFolded && it == DockPane.Sessions) || (contextFolded && it == DockPane.Context) }
            },
        )
    }
    var selected by mutableStateOf(DockPane.Chat.takeIf { it in layout.visible } ?: layout.visible.first())
        private set
    var maximized by mutableStateOf<DockPane?>(null)
        private set
    var focusRequest by mutableIntStateOf(0)
        private set

    fun activate(pane: DockPane) {
        if (pane in layout.visible && selected != pane) selected = pane
    }

    fun toggleList(columns: Boolean) {
        val sessions = DockPane.Sessions
        if (!columns || maximized != null) {
            if (selected == sessions) {
                val previous = returnFromList?.takeIf { it != sessions && it in layout.visible }
                returnFromList = null
                val next = previous ?: DockPane.Chat.takeIf { it in layout.visible }
                    ?: layout.visible.firstOrNull { it != sessions } ?: return
                focusConfigured(next)
            } else {
                returnFromList = selected
                reveal(sessions)
            }
            return
        }

        returnFromList = null
        if (listFolded) {
            listFolded = false
        } else if (sessions !in layout.visible) {
            reveal(sessions) // explicitly closed, not folded
        } else if (layout.visible.size > 1) {
            listFolded = true
            if (selected == sessions) {
                focusConfigured(DockPane.Chat.takeIf { it in layout.visible } ?: layout.visible.first())
            }
        }
    }

    // D89: a second shortcut dismisses the context panel. Don't close an entire
    // column: it can also hold tasks, artifacts or the user's local console.
    fun toggleContext(columns: Boolean) {
        val panel = DockPane.Context
        val open = panel in layout.visible &&
            (if (maximized != null) maximized == panel else columns || selected == panel)
        if (!open) {
            returnFromContext = selected
            contextFolded = false
            if (panel !in configured.visible) {
                temporaryContext = true
                configured = configured.copy(columns = configured.columns.mapIndexed { index, panes ->
                    if (index == configured.columns.lastIndex) panes + panel else panes
                })
            }
            focusConfigured(panel)
            return
        }
        if (layout.visible.size == 1) return
        if (temporaryContext) {
            configured = configured.withoutContext()
            temporaryContext = false
        } else contextFolded = true
        if (selected == panel) {
            val next = returnFromContext?.takeIf { it in layout.visible }
                ?: DockPane.Chat.takeIf { it in layout.visible } ?: layout.visible.first()
            focusConfigured(next)
        }
        returnFromContext = null
    }

    fun reveal(pane: DockPane) {
        if (pane == DockPane.Sessions) listFolded = false
        if (pane == DockPane.Context) contextFolded = false
        if (pane !in layout.visible) {
            val destination = when (pane) {
                DockPane.Sessions -> 0
                DockPane.Chat -> 1
                else -> 2
            }
            move(pane, destination)
        }
        focusConfigured(pane)
    }

    /** Passive navigation can show a configured pane, but may never add or persist one. */
    fun focusConfigured(pane: DockPane): Boolean {
        if (pane !in layout.visible) return false
        selected = pane
        focusRequest++
        if (maximized != null) maximized = pane
        return true
    }

    fun move(pane: DockPane, column: Int) {
        if (column !in layout.columns.indices) return
        if (pane == DockPane.Sessions) listFolded = false
        if (pane == DockPane.Context) {
            contextFolded = false
            temporaryContext = false
        }
        val next = configured.columns.map { it - pane }.toMutableList()
        next[column] = next[column] + pane
        update(configured.copy(columns = next))
        selected = pane
    }

    fun shift(pane: DockPane, delta: Int): Boolean {
        val col = layout.columns.indexOfFirst { pane in it }
        if (col < 0) return false
        val from = layout.columns[col].indexOf(pane)
        val to = from + delta
        if (to !in layout.columns[col].indices) return false
        swap(pane, layout.columns[col][to])
        return true
    }

    fun swap(pane: DockPane, with: DockPane) {
        if (pane == with || pane !in layout.visible || with !in layout.visible) return
        if (pane == DockPane.Context || with == DockPane.Context) temporaryContext = false
        val cols = configured.columns.map { row -> row.map { when (it) { pane -> with; with -> pane; else -> it } } }
        update(configured.copy(columns = cols))
        selected = pane
    }

    fun close(pane: DockPane) {
        if (layout.visible.size <= 1 || pane !in layout.visible) return
        if (pane == DockPane.Context) {
            temporaryContext = false
            returnFromContext = null
        }
        val columns = configured.columns.map { row -> row.filterNot { it == pane } }
        update(configured.copy(columns = columns))
        if (selected == pane) selected = layout.visible.first()
        if (maximized == pane) maximized = null
    }

    fun maximize(pane: DockPane) {
        if (maximized == pane) maximized = null
        else { reveal(pane); maximized = pane }
    }

    fun preset(value: DockLayout) {
        listFolded = false
        returnFromList = null
        temporaryContext = false
        contextFolded = false
        returnFromContext = null
        update(value)
        maximized = null
        selected = DockPane.Chat.takeIf { it in value.visible } ?: value.visible.first()
    }

    fun resizeColumns(
        left: Int, right: Int, delta: Int, persist: Boolean,
        measured: List<Int> = layout.widths, minimumLeft: Int = 14, minimumRight: Int = 14,
    ) {
        val w = measured.toMutableList()
        val low = minimumLeft - w[left]
        val high = w[right] - minimumRight
        if (low > high) return
        val change = delta.coerceIn(low, high)
        w[left] += change
        w[right] -= change
        update(configured.copy(widths = w), persist)
    }

    fun resizeVertical(
        top: DockPane, bottom: DockPane, delta: Int, persist: Boolean,
        measured: Map<DockPane, Int> = layout.heights, minimumTop: Int = 15, minimumBottom: Int = 15,
    ) {
        val above = measured[top] ?: 50
        val below = measured[bottom] ?: 50
        val low = minimumTop - above
        val high = below - minimumBottom
        if (low > high) return
        val change = delta.coerceIn(low, high)
        update(configured.copy(heights = layout.heights + measured + mapOf(top to above + change, bottom to below - change)), persist)
    }

    private fun DockLayout.withoutContext() = copy(columns = columns.map { it - DockPane.Context })

    fun persist() {
        // A shortcut alone does not opt into restoring a new pane on startup.
        // Moving it or closing every other pane is an explicit layout change.
        if (configured.visible.size == 1) temporaryContext = false
        val saved = if (temporaryContext) configured.withoutContext() else configured
        backend.write(Key, DockLayoutCodec.encode(saved))
    }

    private fun update(value: DockLayout, persist: Boolean = true) {
        if (configured != value) configured = value
        if (persist) persist()
    }

    companion object { const val Key = "vade.desktop.dock.layout.v1" }
}

/** Preserve the stored ratios unless a visible pane would not fit its controls. */
internal fun fitDockWeights(weights: List<Int>, minima: List<Int>): List<Int> {
    require(weights.size == minima.size)
    val result = weights.toMutableList()
    for (i in result.indices) {
        for (other in weights.indices.sortedByDescending { result[it] - minima[it] }) {
            val missing = (minima[i] - result[i]).coerceAtLeast(0)
            if (missing == 0) break
            val give = (result[other] - minima[other]).coerceIn(0, missing)
            result[i] += give
            result[other] -= give
        }
    }
    return result
}
