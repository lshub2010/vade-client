package vade.ui.protocol

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets

/**
 * Android trusts only the configured system roots and the requested host name.
 * A stale "approved insecure" flag is NOT a server certificate pin. Fail before
 * constructing a client rather than sending an old credential to an unverified peer.
 */
actual fun platformHttpClient(allowInsecureTls: Boolean): HttpClient {
    require(!allowInsecureTls) { "Android requires verified TLS" }
    return HttpClient(OkHttp) {
        install(WebSockets)
        followRedirects = false
    }
}

internal actual val platformOwnsSessionCookie: Boolean = false

internal actual fun sameOriginSessionProof(config: VadeClientConfig): String? = null
