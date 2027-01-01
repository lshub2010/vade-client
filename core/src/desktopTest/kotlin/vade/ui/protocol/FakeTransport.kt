package vade.ui.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.longOrNull

/**
 * In-memory [VadeTransport]: frames the test pushes go to the client, frames the client
 * sends are recorded for assertions. `incoming` is a channel flow so [close] COMPLETES
 * the flow — that is exactly how a real websocket EOF ends the reader loop and starts
 * reconnect.
 */
class FakeTransport : VadeTransport {

    private val incomingChannel = Channel<String>(Channel.UNLIMITED)
    private val sentChannel = Channel<String>(Channel.UNLIMITED)

    val sentFlow = sentChannel.receiveAsFlow()

    /** Every frame the client sent, kept for the whole test (drain-safe counting). */
    // waitUntil { record.any { … } } iterates while send() appends on another coroutine.
    // A synchronizedList locks individual calls but not the iterator; use a stable snapshot.
    val record: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    override val incoming = incomingChannel.receiveAsFlow()

    @Volatile
    var closedCount: Int = 0
        private set

    /** Core → client. */
    fun push(frame: String) {
        incomingChannel.trySend(frame)
    }

    /** Client → core: await the next frame the client sent (with a test deadline). */
    suspend fun awaitSent(timeoutMs: Long = 5000): String = withTimeout(timeoutMs) { sentChannel.receive() }

    /** Non-suspending read for drain-style assertions ([record] keeps everything anyway). */
    fun drainSent(): List<String> {
        val out = mutableListOf<String>()
        while (true) {
            out.add(sentChannel.tryReceive().getOrNull() ?: break)
        }
        return out
    }

    /** Optional test latch for deterministic contention of the client's send lock. */
    @Volatile
    var beforeSend: (suspend (String) -> Unit)? = null

    override suspend fun send(frame: String) {
        beforeSend?.invoke(frame)
        if (closedCount > 0) throw IOException("transport is closed")
        record.add(frame)
        sentChannel.trySend(frame)
    }

    override suspend fun close() {
        closedCount += 1
        incomingChannel.close()
    }
}

/**
 * [VadeTransportFactory] that hands out [FakeTransport]s and can fail the first N
 * connect attempts (reconnect tests).
 */
class FakeTransportFactory(
    private val failFirstN: Int = 0,
) : VadeTransportFactory {

    // CopyOnWriteArrayList：这两个列表在协程里被写、在 `waitUntil` 里被遍历。
    // 普通 ArrayList 会在「边写边读」时抛 ConcurrentModificationException ——
    // CI 上实测撞到过（RealChatTurnGatewayTest.everyCallRunsOnTheSingleConnection…）。
    // 读多写少、元素量小，写时复制正好。
    val transports: MutableList<FakeTransport> = java.util.concurrent.CopyOnWriteArrayList()
    val connectAttempts: MutableList<Int> = java.util.concurrent.CopyOnWriteArrayList()

    /** Gate a specific attempt until the test releases it (connect attempt N = 1-based). */
    val attemptGates = mutableMapOf<Int, CompletableDeferred<Unit>>()

    fun gateAttempt(n: Int): CompletableDeferred<Unit> =
        attemptGates.getOrPut(n) { CompletableDeferred() }

    private var created = 0

    override suspend fun connect(): VadeTransport {
        created += 1
        connectAttempts.add(created)
        attemptGates[created]?.await()
        if (created <= failFirstN) throw IOException("simulated connect failure #$created")
        val transport = FakeTransport()
        transports.add(transport)
        return transport
    }
}

/** Polls until [cond] holds or the deadline passes — timing robustness without sleeps-of-faith. */
suspend fun waitUntil(timeoutMs: Long = 5000, cond: () -> Boolean) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!cond()) {
        if (System.currentTimeMillis() > deadline) {
            error("condition not met within ${timeoutMs}ms")
        }
        delay(10)
    }
}

/** Event-frame helper mirroring core's `ConnectionSink.send`: method "event", params envelope. */
fun eventFrame(
    type: String,
    seq: Long,
    payload: String = "{}",
    coalesce: Boolean = false,
    sessionId: String? = null,
): String = buildString {
    append("""{"jsonrpc":"2.0","method":"event","params":{"type":"$type","seq":$seq""")
    if (sessionId != null) append(""","session_id":"$sessionId"""")
    append(""","payload":$payload""")
    if (coalesce) append(""","x-vade":{"coalesce":true}""")
    append("}}")
}

/** Response frame helper for a recorded request id. */
fun responseFrame(id: Long, result: String): String =
    """{"jsonrpc":"2.0","id":$id,"result":$result}"""

/** Error frame helper following rpc.json §envelope.error. */
fun errorFrame(id: Long, code: String, message: String, data: String? = null): String =
    """{"jsonrpc":"2.0","id":$id,"error":{"code":"$code","message":"$message","data":$data}}"""

/** Extracts the request method + params object text of the first captured client frame. */
fun requestOf(frame: String): Pair<String, String> {
    val obj = VadeJson.default.parseToJsonElement(frame) as kotlinx.serialization.json.JsonObject
    val method = (obj["method"] as kotlinx.serialization.json.JsonPrimitive).content
    return method to (obj["params"]?.toString() ?: "{}")
}

/** The `id` the client allocated on a captured request frame. */
fun idOf(frame: String): Long {
    val obj = VadeJson.default.parseToJsonElement(frame) as kotlinx.serialization.json.JsonObject
    return (obj["id"] as kotlinx.serialization.json.JsonPrimitive).longOrNull ?: -1L
}

/** Minimal client for behavior tests: tiny timeouts, keepalive off unless asked. */
fun testClient(factory: FakeTransportFactory, mutate: (VadeClientConfig) -> VadeClientConfig = { it }): VadeClient {
    val config = VadeClientConfig(
        host = "127.0.0.1",
        port = 1,
        browserSession = null,
        requestTimeoutMs = 2000,
        reconnectBaseMs = 5,
        reconnectCapMs = 40,
        keepaliveIntervalMs = null,
        json = VadeJson.default,
    )
    return VadeClient(mutate(config), factory)
}

/**
 * Same config shape as [testClient] for factories that are not [FakeTransportFactory] —
 * e.g. [TimeoutSendTransportFactory]. Overload resolution keeps the original call sites
 * byte-identical (the more specific parameter wins for a [FakeTransportFactory] argument).
 */
fun testClient(factory: VadeTransportFactory, mutate: (VadeClientConfig) -> VadeClientConfig = { it }): VadeClient {
    val config = VadeClientConfig(
        host = "127.0.0.1",
        port = 1,
        browserSession = null,
        requestTimeoutMs = 2000,
        reconnectBaseMs = 5,
        reconnectCapMs = 40,
        keepaliveIntervalMs = null,
        json = VadeJson.default,
    )
    return VadeClient(mutate(config), factory)
}

/**
 * A GENUINE [TimeoutCancellationException] — the class has no public constructor, so the
 * only honest way to hold one is to let a real 1 ms `withTimeout` throw it. This is the
 * exact shape a request timeout surfaces as (kotlinx.coroutines converts it to
 * `CancellationException` subclasses, and Ktor's request-timeout / dead-session failures do
 * the same), which is why the UI loaders' `catch (CancellationException)` branches must
 * distinguish it from a real scope cancellation.
 */
fun harvestedTimeoutCancellationException(): CancellationException = runBlocking {
    try {
        withTimeout(1) { awaitCancellation() }
        error("unreachable: withTimeout(1) must throw")
    } catch (c: CancellationException) {
        c
    }
}

/**
 * [VadeTransport] whose `send` calls inside [throwAttempts] throw a genuine
 * [TimeoutCancellationException] (or a plain [CancellationException] with [plainCeMessage] —
 * the Ktor "session died mid-request" shape) before delegating to an inner [FakeTransport].
 *
 * This reproduces the raw-CE path the production transport can produce: the protocol layer
 * converts its OWN `withTimeout` timeouts into `VadeException(TIMEOUT)`, but a send-time
 * cancellation from Ktor reaches the loaders UNCONVERTED — exactly the input the
 * timeout-as-cancellation defect swallowed. [sendAttempts] counts every `send` call,
 * thrown ones included, so a test can prove a retry REALLY re-issued the request (1 → 2).
 */
class TimeoutSendTransport(
    private val throwAttempts: IntRange = 1..1,
    private val plainCeMessage: String? = null,
    /** Throw this much later — lets a compose test push the failure after the first frame. */
    private val throwDelayMs: Long = 0,
) : VadeTransport {

    private val inner = FakeTransport()
    private val sends = java.util.concurrent.atomic.AtomicInteger()
    private val timeoutCe: CancellationException = harvestedTimeoutCancellationException()

    /** Every `send` call so far, thrown attempts included — the retry counter. */
    val sendAttempts: Int get() = sends.get()

    /** The inner [FakeTransport]'s recorded frames (only non-throwing sends land here). */
    val record: MutableList<String> get() = inner.record

    /** Core → client, straight to the inner [FakeTransport] (answers a retried request). */
    fun push(frame: String) = inner.push(frame)

    override val incoming get() = inner.incoming

    override suspend fun send(frame: String) {
        val n = sends.incrementAndGet()
        if (n in throwAttempts) {
            if (throwDelayMs > 0) delay(throwDelayMs)
            throw plainCeMessage?.let { CancellationException(it) } ?: timeoutCe
        }
        inner.send(frame)
    }

    override suspend fun close() = inner.close()
}

/** [VadeTransportFactory] handing out one shared [TimeoutSendTransport]. */
class TimeoutSendTransportFactory(
    throwAttempts: IntRange = 1..1,
    plainCeMessage: String? = null,
    throwDelayMs: Long = 0,
) : VadeTransportFactory {
    val transport = TimeoutSendTransport(throwAttempts, plainCeMessage, throwDelayMs)
    override suspend fun connect(): VadeTransport = transport
}
