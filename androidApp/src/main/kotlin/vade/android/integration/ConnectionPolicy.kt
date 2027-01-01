package vade.android.integration

import vade.ui.protocol.VadeClientConfig
import vade.ui.protocol.KtorTransportFactory
import vade.ui.admin.parseAdminEndpoint
import vade.ui.data.PairingFailureKind
import vade.ui.data.RawSourceStrings
import vade.ui.data.SourceConfig

/** Pairing is explicit: do not interpret a pasted path, userinfo or code as an endpoint. */
internal fun pairingInput(host: String, port: String, tls: Boolean): RawSourceStrings? {
    val name = host.trim()
    val number = port.trim()
    if (name.isEmpty() || number.isEmpty() || number.any { it !in '0'..'9' }) return null
    val value = number.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val endpoint = parseAdminEndpoint("${if (tls) "https" else "http"}://$name:$value") ?: return null
    if (!endpoint.host.equals(name, ignoreCase = true) || endpoint.port != value) return null
    return RawSourceStrings(SourceConfig.REAL, endpoint.host, value.toString(), tls = tls)
}

internal fun pairingFailureText(kind: PairingFailureKind): String = when (kind) {
    PairingFailureKind.BadCode -> "配对码无效、已使用或已过期。请从 Core 获取新码。"
    PairingFailureKind.ServerDown -> "Core 未接受连接，请确认服务已启动、地址和端口正确。"
    PairingFailureKind.Network -> "无法连接 Core，请检查网络、地址和端口后重试。"
    PairingFailureKind.BadConfig -> "地址或端口无效；远程连接请使用 HTTPS。"
    PairingFailureKind.NotAvailableHere -> "此版本无法完成配对，请升级应用。"
    PairingFailureKind.CertificateUntrusted -> "无法验证 Core 的证书。请使用主机名匹配、系统信任的证书。此版本不接受未固定的自签证书。"
    PairingFailureKind.BrowserCookieMissing -> "Core 未返回可用的会话凭据。请确认服务版本和配对设置。"
}

// Mirror Android's network_security_config.xml so blocked traffic gets an actionable
// message before a pairing code is submitted, not an ambiguous transport error.
internal fun cleartextAllowed(host: String, debug: Boolean = false): Boolean =
    host == "localhost" || host == "127.0.0.1" || debug && (host == "10.0.2.2" || host == "10.0.3.2")

internal class StoredTransportBlocked : IllegalStateException("Stored transport no longer allowed")

/** The same gate runs on boot and retry, before Ktor can send an existing cookie. */
internal fun verifiedRestore(config: VadeClientConfig, debug: Boolean): KtorTransportFactory {
    if (config.allowInsecureTls || (!config.tls && !cleartextAllowed(config.host, debug)) ||
        pairingInput(config.host, config.port.toString(), config.tls) == null) throw StoredTransportBlocked()
    return KtorTransportFactory(config)
}
