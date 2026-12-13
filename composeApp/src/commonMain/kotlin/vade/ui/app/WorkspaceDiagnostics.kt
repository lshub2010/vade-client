package vade.ui.app

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow
import vade.ui.buildconfig.VadeBuildConfig
import vade.ui.data.RealSessionState
import vade.ui.data.epochNowMs

internal val LocalWorkspaceDiagnostics = staticCompositionLocalOf<WorkspaceDiagnostics?> { null }

internal enum class SaveOutcome { Saved, Requested, Cancelled, Exists, InvalidName, Failed }

internal fun interface DiagnosticSave {
    /** Only an explicit confirmation may call this; pass exactly the already inspected archive. */
    suspend fun save(archive: DiagnosticArchive): SaveOutcome
}

internal enum class DiagnosticState(val title: String) {
    DISCONNECTED("未连接"), CONNECTING("连接中"), CONNECTED("已连接"), RETRYING("正在重连"),
}

private fun RealSessionState.project(): DiagnosticState = when (this) {
    RealSessionState.Disconnected -> DiagnosticState.DISCONNECTED
    RealSessionState.Connecting -> DiagnosticState.CONNECTING
    RealSessionState.Connected -> DiagnosticState.CONNECTED
    is RealSessionState.Reconnecting -> DiagnosticState.RETRYING
}

internal data class LinkObservation(val timestampMs: Long, val state: DiagnosticState)
internal data class DiagnosticSnapshot(
    val mode: WorkspaceMode, val state: DiagnosticState, val events: List<LinkObservation>,
)

/**
 * FR-8.71. One observer per paired source on the UI dispatcher. Do not query the network or
 * subscribe to chat, task, file or logging streams. StateFlow can conflate rapid transitions:
 * report only lifecycle states actually observed, not an invented complete connection trace.
 */
internal class WorkspaceDiagnostics(
    val mode: WorkspaceMode,
    private val link: StateFlow<RealSessionState>,
    val destination: DiagnosticSave,
) {
    private val events = ArrayDeque<LinkObservation>()

    suspend fun observe() {
        link.collect { state ->
            if (events.size == MAX_OBSERVATIONS) events.removeFirst()
            events.addLast(LinkObservation(epochNowMs(), state.project()))
        }
    }

    /** Take a copy before doing any background work. Preview/export never record an event. */
    fun snapshot() = DiagnosticSnapshot(mode, link.value.project(), events.toList())
}

private const val MAX_OBSERVATIONS = 100
internal const val DIAGNOSTIC_NAME = "Vade-Diagnostics.zip"
internal const val DIAGNOSTIC_LIMIT = 16 * 1024

internal data class DiagnosticFile(val name: String, val content: String) {
    val size = content.encodeToByteArray().size
}

/** A closed, immutable projection. No generic application strings or exception text. */
internal class DiagnosticArchive private constructor(
    val state: DiagnosticState, val count: Int, val files: List<DiagnosticFile>,
) {
    private val zip = storedZip(files)
    val size get() = zip.size
    fun copyBytes(): ByteArray = zip.copyOf()

    companion object {
        @OptIn(kotlin.time.ExperimentalTime::class)
        fun prepare(
            snapshot: DiagnosticSnapshot,
            version: String = VadeBuildConfig.VERSION,
            buildTime: String = VadeBuildConfig.BUILD_TIME,
        ): DiagnosticArchive {
            val release = version.takeIf {
                it.length in 1..64 && it.matches(Regex("[0-9]+(?:[.][0-9]+){2}(?:-(?:alpha|beta|rc)(?:[.][0-9]+)?)?"))
            } ?: "unknown"
            // Desktop and Web have no Android versionCode. Their build stamp is generated in UTC.
            val stamp = buildTime.takeIf {
                it.length == 20 && it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")) &&
                    runCatching { kotlin.time.Instant.parse(it).toString() }.getOrNull() == it
            }?.filter { it in '0'..'9' } ?: "unknown"
            val platform = when (snapshot.mode) {
                WorkspaceMode.Desktop -> "Desktop"
                WorkspaceMode.Browser -> "Web"
            }
            val recent = snapshot.events.takeLast(MAX_OBSERVATIONS)
            val app = DiagnosticFile("app.txt", buildString {
                appendLine("Vade $release")
                appendLine("build_id_utc=$stamp")
                appendLine("platform=$platform")
                appendLine("connection_state=${snapshot.state.name}")
            })
            val timeline = DiagnosticFile("connections.csv", buildString {
                appendLine("timestamp_ms,event")
                for ((time, state) in recent) appendLine("${time.coerceAtLeast(0L)},${state.name}")
            })
            // The entire log is derived from the same finite window, never copied from a log file.
            val summary = DiagnosticFile("summary.log", buildString {
                appendLine("observed_events=${recent.size}")
                for (state in DiagnosticState.entries) {
                    appendLine("${state.name}=${recent.count { it.state == state }}")
                }
            })
            return DiagnosticArchive(snapshot.state, recent.size, listOf(app, timeline, summary))
        }
    }
}

/**
 * Three small, fixed ASCII files. ZIP method 0 (STORED) needs neither a Wasm codec nor a
 * Java dependency. No paths, extra fields, comments, current device time or host metadata.
 * The fixed buffer is also the hard size limit, far below the 5 MiB acceptance threshold.
 */
private fun storedZip(files: List<DiagnosticFile>): ByteArray {
    val output = ByteArray(DIAGNOSTIC_LIMIT)
    var cursor = 0
    fun u16(n: Int) {
        output[cursor++] = n.toByte()
        output[cursor++] = (n ushr 8).toByte()
    }
    fun u32(n: Int) { u16(n); u16(n ushr 16) }
    fun put(bytes: ByteArray) {
        bytes.copyInto(output, cursor)
        cursor += bytes.size
    }
    val directory = files.map { file ->
        val name = file.name.encodeToByteArray()
        val bytes = file.content.encodeToByteArray()
        val offset = cursor
        val crc = crc32(bytes)
        fun commonHeader() {
            u16(20) // version needed: 2.0
            u16(0); u16(0) // flags, STORED
            u16(0); u16(33) // DOS time and date: 1980-01-01
            u32(crc); u32(bytes.size); u32(bytes.size)
            u16(name.size); u16(0)
        }
        u32(0x04034b50)
        commonHeader()
        put(name); put(bytes)
        val centralEntry: () -> Unit = {
            u32(0x02014b50)
            u16(20)
            commonHeader()
            u16(0); u16(0); u16(0); u32(0)
            u32(offset)
            put(name)
        }
        centralEntry
    }
    val start = cursor
    directory.forEach { it() }
    val length = cursor - start
    u32(0x06054b50)
    u16(0); u16(0)
    u16(files.size); u16(files.size)
    u32(length); u32(start); u16(0)
    return output.copyOf(cursor)
}

private fun crc32(bytes: ByteArray): Int {
    var crc = -1
    for (byte in bytes) {
        crc = crc xor (byte.toInt() and 255)
        repeat(8) {
            crc = (crc ushr 1) xor if (crc and 1 != 0) 0xedb88320.toInt() else 0
        }
    }
    return crc.inv()
}
