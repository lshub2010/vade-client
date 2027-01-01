package vade.ui.admin

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readLineStrict
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class NodeStreamEnd { UNAVAILABLE, STALE, REJECTED, DISCONNECTED }

/**
 * C-08: events are invalidation hints, never authoritative rows. No endpoint, tool,
 * payload, id or previous process cursor is copied to application state. In particular
 * a resync frame has no id and must not be dropped as a duplicate of a preceding id.
 */
internal suspend fun consumeNodeChanges(input: ByteReadChannel, invalidate: () -> Unit) {
    var changed = false
    while (true) {
        // Core emits one JSON line per event. Oversize or malformed data terminates
        // this subscription; the next connection starts with a fresh snapshot.
        val line = input.readLineStrict(65_536) ?: return
        when {
            line.isEmpty() -> {
                if (changed) invalidate()
                changed = false
            }
            line.startsWith("data:") -> {
                val data = AdminJson.parseToJsonElement(line.substring(5).trimStart()) as? JsonObject
                val type = (data?.get("type") as? JsonPrimitive)?.takeIf { it.isString }?.content
                check(type != null)
                if (type == "resync" || type == "node.upsert" || type == "node.remove") changed = true
            }
        }
    }
}

/** Independent, pinned, read-only stream client. No request replay or credential fallback. */
internal suspend fun nodeChanges(
    stream: HttpClient, url: String, token: String,
    current: () -> Boolean,
    connected: suspend () -> Unit, invalidate: suspend () -> Unit,
): NodeStreamEnd = coroutineScope {
    val reader = async {
        stream.prepareGet(url) {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Accept, "text/event-stream")
            header(HttpHeaders.CacheControl, "no-store")
        }.execute { reply ->
            if (!current()) return@execute NodeStreamEnd.STALE
            when (reply.status.value) {
                401, 403 -> return@execute NodeStreamEnd.REJECTED
                200 -> Unit
                else -> return@execute NodeStreamEnd.UNAVAILABLE
            }
            val type = reply.contentType()
            if (type?.contentType != "text" || type.contentSubtype != "event-stream")
                return@execute NodeStreamEnd.UNAVAILABLE

            val input = reply.bodyAsChannel()
            connected() // Fresh snapshot after every open, including grant renewal.
            coroutineScope {
                val pending = Channel<Unit>(Channel.CONFLATED)
                val reload = launch {
                    for (ignored in pending) {
                        if (!current()) break
                        invalidate()
                        delay(150) // Coalesce a burst from several modules, including our own PATCH.
                    }
                }
                try {
                    consumeNodeChanges(input) { pending.trySend(Unit) }
                } finally {
                    pending.close()
                    reload.join()
                }
            }
            if (current()) NodeStreamEnd.DISCONNECTED else NodeStreamEnd.STALE
        }
    }
    // A quiet server may not send its next heartbeat for 15 seconds. Stop using
    // an expired or retired grant promptly instead of waiting for inbound traffic.
    while (!reader.isCompleted) {
        delay(500)
        if (!current()) {
            reader.cancelAndJoin()
            return@coroutineScope NodeStreamEnd.STALE
        }
    }
    reader.await()
}
