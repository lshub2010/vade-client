@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package vade.ui.protocol

import kotlin.JsFun
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets

/**
 * wasmJs actual of [platformHttpClient] — **浏览器自己校验 TLS**。
 *
 * [allowInsecureTls] 被刻意忽略：`fetch` / `WebSocket` 不接受自签证书相关的任何开关
 * （浏览器没有 `hostnameVerifier` 这类东西），一个「信任此证书」的选项在这里只可能是
 * 假承诺。自签 core 的浏览器端用法是先在系统/浏览器里信任那张证书，或者挂一条真证书
 * 的反代。
 *
 * 引擎走自动发现（wasm 目标 classpath 上只有 `ktor-client-js` 一个引擎），所以两个分支
 * 本来就是同一个客户端 —— 这里只写一次，参数留着是为了满足 expect 的形状。
 */
actual fun platformHttpClient(allowInsecureTls: Boolean): HttpClient =
    HttpClient { install(WebSockets) }

internal actual val platformOwnsSessionCookie: Boolean = true

internal actual fun sameOriginSessionProof(config: VadeClientConfig): String? =
    if (config.tls) sessionProof("https://${config.host}:${config.port}") else null

@JsFun("""(origin) => {
    try {
        if (location.protocol !== 'https:' || new URL(origin).origin !== location.origin) return null;
        const prefix = '__Host-ac_csrf=';
        const values = document.cookie.split(';').map(x => x.trim()).filter(x => x.startsWith(prefix));
        if (values.length !== 1) return null;
        const value = values[0].slice(prefix.length);
        return /^[A-Za-z0-9_-]{16,256}$/.test(value) ? value : null;
    } catch (_) { return null; }
}""")
private external fun sessionProof(origin: String): String?
