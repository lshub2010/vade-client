package vade.android.integration

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import vade.ui.data.RealSessionState

/** Only verified, currently active transports qualify. Admin device enrollment is not
 * a statement about how that device's chat traffic is transported. */
internal enum class TransportMark(val label: String, val detail: String) {
    Offline("未连接", "当前没有可验证的会话连接。"),
    Noise("设备密钥 · 端到端加密", "本机与已验证的 Core 之间的会话消息使用 Noise 加密。保护范围不含静态存储、附件的数据通道或 Core 与模型之间的通信。"),
    Tls("浏览器会话 · 仅 TLS", "只加密到服务器的传输，不是端到端加密，不含静态存储。"),
    Unverified("仅 TLS · 证书未验证", "连接跳过了证书验证，无法确认服务器身份。不是端到端加密，不含静态存储。"),
    Plain("浏览器会话 · 明文 HTTP", "消息和凭据以明文传输。仅适合可信本地环境，建议使用 HTTPS。"),
}

internal fun transportMark(connected: Boolean, native: Boolean, tls: Boolean, verified: Boolean): TransportMark = when {
    !connected -> TransportMark.Offline
    native -> TransportMark.Noise
    !tls -> TransportMark.Plain
    !verified -> TransportMark.Unverified
    else -> TransportMark.Tls
}

/** Closed vocabulary only: arbitrary exception strings, urls, logcat and request bodies
 * cannot enter the diagnostic history. No device or user identifiers are exported. */
internal enum class LinkEvent { CONNECTING, CONNECTED, RETRYING, DISCONNECTED }
internal class ConnectionHistory {
    private val events = ArrayDeque<Pair<Long, LinkEvent>>()

    fun record(state: RealSessionState, now: Long = System.currentTimeMillis()) {
        val event = when (state) {
            RealSessionState.Connected -> LinkEvent.CONNECTED
            RealSessionState.Connecting -> LinkEvent.CONNECTING
            is RealSessionState.Reconnecting -> LinkEvent.RETRYING
            RealSessionState.Disconnected -> LinkEvent.DISCONNECTED
        }
        if (events.size == 100) events.removeFirst()
        events.addLast(now to event)
    }

    fun snapshot() = events.toList()
    fun clear() = events.clear()
}

internal fun diagnosticZip(
    build: Int, version: String, android: Int, transport: TransportMark, events: List<Pair<Long, LinkEvent>>,
): ByteArray {
    val safeVersion = version.take(64).takeIf { it.matches(Regex("[0-9]+(?:[.][0-9]+)*(?:-(?:alpha|beta|rc)(?:[.][0-9]+)?)?")) } ?: "unknown"
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        fun entry(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        entry("app.txt", "Vade $safeVersion ($build)\nAndroid API $android\n${transport.label}\n")
        entry("connections.csv", buildString {
            appendLine("timestamp_ms,event")
            events.takeLast(100).forEach { (time, state) -> appendLine("$time,${state.name}") }
        })
    }
    return bytes.toByteArray()
}
