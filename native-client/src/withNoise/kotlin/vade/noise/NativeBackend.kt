package vade.noise

import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.url
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.vade_protocol.FfiHandshake
import uniffi.vade_protocol.FfiIdentity
import uniffi.vade_protocol.FfiTransport
import vade.ui.protocol.VadeTransport
import vade.ui.protocol.VadeTransportFactory
import vade.ui.protocol.platformHttpClient

internal val nativeBackend: NativeBackend? = object : NativeBackend {
    override fun generateSeed(): ByteArray = FfiIdentity.generate().use { it.toSecretHex().hexToByteArray() }

    override fun publicKey(seed: ByteArray): String =
        FfiIdentity.fromSecretHex(seed.toHexString()).use { it.publicKeyHex() }

    override fun factory(target: DeviceTarget, seed: () -> ByteArray): VadeTransportFactory =
        DeviceTransportFactory(target, seed)
}

// Only handshake envelopes live outside Rust; these are Core's transport/framing.py
// encode_handshake and decode_handshake. Encrypted records go to Rust unchanged.
private const val HEADER = 20
private const val MAX_MESSAGE = 65535
internal fun handshakeWire(message: ByteArray): ByteArray {
    require(message.size in 1..MAX_MESSAGE)
    return ByteBuffer.allocate(HEADER + message.size)
        .putInt(0x01010000).putInt(message.size).putInt(0).putLong(0).put(message).array()
}

internal fun handshakePayload(wire: ByteArray): ByteArray {
    require(wire.size in (HEADER + 1)..(HEADER + MAX_MESSAGE))
    val header = ByteBuffer.wrap(wire)
    require(header.int == 0x01010000 && header.int == wire.size - HEADER)
    require(header.int == 0 && header.long == 0L)
    return wire.copyOfRange(HEADER, wire.size)
}

internal class DeviceTransportFactory(
    private val target: DeviceTarget,
    private val seed: () -> ByteArray,
    // Production uses the platform trust store. JVM loopback tests supply an isolated test CA.
    private val http: io.ktor.client.HttpClient = platformHttpClient(false),
) : DeviceFactory {
    @Volatile private var retired = false
    @Volatile override var verifiedDraftPeers: DraftProof? = null
        private set
    override val isUsable: Boolean get() = !retired

    override suspend fun connect(): VadeTransport {
        check(!retired && deviceAddressAllowed(target.host, target.tls))
        val scheme = if (target.tls) "wss" else "ws"
        val socket = http.webSocketSession { url("$scheme://${target.host}:${target.port}/ws") }
        try {
            val transport = withTimeoutOrNull(8_000L) {
                val bytes = withContext(Dispatchers.IO) { seed() }
                lateinit var candidate: DraftProof
                val handshake = try {
                    FfiIdentity.fromSecretHex(bytes.toHexString()).use { local ->
                        // Only retain a digest; do not expose it until the pinned handshake finishes.
                        candidate = DraftProof.peers(local.publicKeyHex().hexToByteArray(), target.corePublicKey)
                        FfiHandshake("ik", "initiator", "module_initiated", local, target.corePublicKey, null)
                    }
                } finally {
                    bytes.fill(0)
                }
                handshake.use { hs ->
                    socket.send(Frame.Binary(true, handshakeWire(hs.write(byteArrayOf()))))
                    val frame = socket.incoming.receive() as? Frame.Binary ?: throw DeviceNotVerified()
                    hs.read(handshakePayload(frame.data))
                    check(hs.isFinished() && MessageDigest.isEqual(hs.remoteStatic(), target.corePublicKey))
                    synchronized(this@DeviceTransportFactory) {
                        check(!retired)
                        val previous = verifiedDraftPeers
                        if (previous != null && !previous.same(candidate)) throw DeviceNotVerified()
                        verifiedDraftPeers = candidate
                    }
                    DeviceTransport(socket, hs.intoTransport(), target.tls)
                }
            }
            return transport ?: throw DeviceNotVerified()
        } catch (cancel: CancellationException) {
            socket.cancel()
            throw cancel
        } catch (error: Throwable) {
            socket.cancel()
            if (error !is Exception) throw error
            throw DeviceNotVerified()
        }
    }

    override suspend fun dispose() {
        synchronized(this) {
            retired = true
            verifiedDraftPeers = null
        }
        http.close()
    }
}

private class DeviceTransport(
    private val socket: DefaultClientWebSocketSession,
    private val transport: FfiTransport,
    private val tls: Boolean,
) : VadeTransport {
    override val verifiedNativePeer: Boolean get() = tls && !closed.get()
    private val closed = AtomicBoolean(false)
    private val writer = Mutex()
    private var sent = 0
    private var bytes = 0L

    override val incoming: Flow<String> = flow {
        try {
            for (frame in socket.incoming) {
                check(frame is Frame.Binary && frame.data.size in HEADER..(HEADER + MAX_MESSAGE))
                // Always authenticate before routing, even for control frames.
                val payload = transport.openFrame(frame.data)
                when (frame.data[1].toInt()) {
                    2, 3 -> emit(payload.decodeToString(throwOnInvalidSequence = true))
                    4 -> seal(4u, byteArrayOf())
                    5 -> break
                    6 -> Unit // Rust already advanced the receive generation.
                    else -> error("Unexpected Noise record")
                }
            }
        } finally {
            close()
        }
    }

    override suspend fun send(frame: String) = seal(2u, frame.encodeToByteArray())

    // Serialise seal + enqueue as a unit. A cancelled or failed enqueue has
    // consumed a nonce: the old transport may never be reused.
    private suspend fun seal(type: UByte, data: ByteArray) = writer.withLock {
        check(!closed.get())
        try {
            if (sent >= 1 shl 20 || bytes + data.size > 1L shl 30) {
                socket.send(Frame.Binary(true, transport.beginRekey()))
                sent = 0
                bytes = 0
            }
            socket.send(Frame.Binary(true, transport.sealFrame(type, data)))
            sent += 1
            bytes += data.size
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        transport.close()
        withContext(NonCancellable) {
            try {
                withTimeoutOrNull(500) { socket.close() }
            } finally {
                socket.cancel()
            }
        }
    }
}
