package vade.ui.protocol

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.onSubscription
import org.junit.Assume
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * **Smoke against a real core** — the evidence test for `shots/w1-proto/smoke.md`.
 *
 * With VADE_TEST_ROOT and VADE_TEST_PYTHON, run against an isolated loopback
 * process and exchange its short-lived credential via a private pipe. When no
 * fixture is configured this remains skipped, never a silent pass. Existing
 * explicit smoke fixtures still take precedence:
 *
 * ```
 * VADE_SMOKE_HOST=127.0.0.1
 * VADE_SMOKE_PORT=<port from smoke_core.py banner>
 * VADE_SMOKE_PAIR_CODE=<pair_code from banner>
 * ```
 *
 * Flow: real `POST /ui/session` (pair code → cookie) → real WS upgrade → `ui/attach`
 * (null session: core creates one) → `ui/submit` → collect live turn events →
 * `session/usage.get`. Everything asserted here is what a real core answered.
 */
class VadeClientSmokeTest {

    @Test
    fun oneTimeCredentialsStayOutOfDiagnosticStrings() {
        val secret = "sample-fixture-code"
        val auth = BrowserPairing(secret)
        val config = VadeClientConfig("127.0.0.1", 1, browserSession = auth)
        assertTrue(secret !in auth.toString() && secret !in config.toString())
    }

    @org.junit.Test(timeout = 90_000)
    fun attachSubmitAndLiveEventsAgainstARealCore() {
        val port = System.getenv("VADE_SMOKE_PORT")
        val code = System.getenv("VADE_SMOKE_PAIR_CODE")
        if (port != null || code != null) {
            require(!port.isNullOrBlank() && !code.isNullOrBlank()) { "Explicit smoke configuration incomplete" }
            exercise(System.getenv("VADE_SMOKE_HOST") ?: "127.0.0.1", port.toInt(), code)
            return
        }
        val python = System.getenv("VADE_TEST_PYTHON")
        val root = System.getenv("VADE_TEST_ROOT")
        Assume.assumeTrue("Configure an isolated Core fixture", python != null && root != null)
        val server = ProcessBuilder(python, "-B", "../tools/live-client-fixture.py", root, "--smoke")
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            val pipe = server.inputStream.bufferedReader()
            val localPort = pipe.lineSequence().first { it.startsWith("READY ") }.substringAfter(" ").toInt()
            val oneTime = checkNotNull(pipe.readLine())
            exercise("127.0.0.1", localPort, oneTime)
        } finally {
            server.outputStream.close()
            if (!server.waitFor(10, TimeUnit.SECONDS)) server.destroy()
            check(server.waitFor(5, TimeUnit.SECONDS) && server.exitValue() == 0) { "Smoke fixture did not exit cleanly" }
        }
    }

    private fun exercise(host: String, port: Int, pairCode: String) {
        runBlocking {
            val client = VadeClient(
                VadeClientConfig(
                    host = host,
                    port = port,
                    browserSession = BrowserPairing(pairCode, clientName = "w1-proto-smoke"),
                    requestTimeoutMs = 15_000,
                    reconnectBaseMs = 200,
                    keepaliveIntervalMs = 5_000,
                ),
            )

            val events = mutableListOf<VadeEvent>()
            val attachEvents = mutableListOf<SessionAttached>()
            // The create reply supplies the new session ID. Its early lifecycle frame
            // is only guaranteed on allEvents, not on the prior visible chat stream.
            val controlSubscribed = CompletableDeferred<Unit>()
            val controlJob = CoroutineScope(Dispatchers.Default).launch {
                client.allEvents
                    .onSubscription { controlSubscribed.complete(Unit) }
                    .collect { if (it is SessionAttached) synchronized(attachEvents) { attachEvents.add(it) } }
            }
            val subscribed = CompletableDeferred<Unit>()
            val collectJob = CoroutineScope(Dispatchers.Default).launch {
                client.events
                    .onSubscription { subscribed.complete(Unit) }
                    .collect { synchronized(events) { events.add(it) } }
            }
            try {
                controlSubscribed.await()
                subscribed.await()
                client.connect()
                assertTrue(client.awaitConnected(15_000), "connected over a real WS upgrade")

                // ---- ui/attach (fresh session: neither session_id nor last_seq) ----
                val attach = client.attach(AttachParams(null, null))
                println("SMOKE ui/attach -> $attach")
                // core mints session ids as uuid4().hex (core/vade/session/models.py new_id):
                assertTrue(attach.sessionId.length == 32 && attach.sessionId.all { it.isDigit() || it in 'a'..'f' }, "session id echo (32-hex, core's uuid4().hex)")
                val snapshot = assertNotNull(attach.snapshot, "a fresh session attach must answer with a snapshot")
                assertTrue(snapshot.fromSeq >= 0)
                println("SMOKE snapshot.from_seq=${snapshot.fromSeq} hasTasks=${snapshot.hasTasks}")

                // ---- ui/submit ----
                val clientMsgId = "smoke-${System.currentTimeMillis()}"
                val submit = client.uiSubmit(SubmitParams(attach.sessionId, clientMsgId, listOf(ContentPart.TextPart("冒烟：你好，Vade。"))))
                println("SMOKE ui/submit -> $submit")

                // ---- live event stream ----
                waitUntil(timeoutMs = 30_000) {
                    synchronized(events) { events.any { it is TurnCompleted || it is TurnFailed || it is TurnInterrupted } }
                }
                synchronized(events) {
                    events.forEach { println("SMOKE event seq=${it.seq} ${it::class.simpleName} ${summarize(it)}") }
                }
                assertTrue(events.any { it is TurnQueued }, "turn.queued observed")
                assertTrue(events.any { it is TurnDelta }, "turn.delta observed")
                waitUntil(timeoutMs = 5_000) {
                    synchronized(attachEvents) { attachEvents.any { it.sessionId == attach.sessionId } }
                }
                val attachedEvent = synchronized(attachEvents) {
                    attachEvents.single { it.sessionId == attach.sessionId }
                }
                assertEquals(true, attachedEvent.payload.snapshot, "fresh attach answers snapshot=true")

                // ---- session/usage.get ----
                val usage = client.sessionUsageGet(SessionUsageGetParams(attach.sessionId))
                println("SMOKE session/usage.get -> $usage")

                // ---- last_seq bookkeeping over the real stream ----
                assertTrue(client.lastSeq >= snapshot.fromSeq, "client.lastSeq advanced past the snapshot point")

            } finally {
                controlJob.cancel()
                collectJob.cancel()
                runCatching { client.close() }
            }
        }
    }

    private fun summarize(event: VadeEvent): String = when (event) {
        is TurnDelta -> "turn=${event.payload.turnId} part=${event.payload.partIndex} text=${event.payload.text.take(60)}"
        is TurnQueued -> "turn=${event.payload.turnId}"
        is TurnCompleted -> "turn=${event.payload.turnId} tokens=${event.payload.usage.totalTokens}"
        is TurnFailed -> "turn=${event.payload.turnId} code=${event.payload.code}"
        is SessionAttached -> "session=${event.payload.sessionId} snapshot=${event.payload.snapshot}"
        else -> ""
    }
}
