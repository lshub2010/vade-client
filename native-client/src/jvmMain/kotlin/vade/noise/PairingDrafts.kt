package vade.noise

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vade.ui.chat.DraftStore
import vade.ui.platform.PreferenceStore

/**
 * A single authenticated factory, not an account name, a URL, or PairingStores.cached.
 * Creation, prepare(), store edits and retirement run on main. Debounce also runs there
 * so its callback cannot race a send/clear. The serial IO lane outlives the composition.
 */
internal class PairingDrafts(
    private val current: () -> Boolean,
    private val open: () -> DraftCipher?,
    main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val io: CoroutineDispatcher = draftIo,
) {
    private val active = AtomicBoolean(true)
    private val debounce = CoroutineScope(SupervisorJob() + main)
    private val writer = CoroutineScope(SupervisorJob() + io)
    private val warmed = mutableMapOf<String, String?>()
    private val memoryOnly = mutableSetOf<String>()
    private var detached = false
    private val vault by lazy { tryOrNull { open() } }

    private fun live(): Boolean = active.get() && current()

    private val preferences = object : PreferenceStore {
        override fun read(key: String): String? = if (!detached && live()) warmed[key] else null

        override fun write(key: String, value: String?) {
            if (detached || !live() || !warmed.containsKey(key)) return
            warmed[key] = value
            if (key in memoryOnly) return
            writer.launch {
                if (live()) tryOrNull { vault?.write(key, value, ::live) }
            }
        }
    }

    val store = DraftStore(store = preferences, scope = debounce, sealedFileRows = preferences)

    /** No chat is created from a blank placeholder that a later disk read would overwrite. */
    suspend fun prepare(session: String): Boolean {
        if (detached || !live()) return false
        // Keep in step with DraftStore.key. Never query the legacy preferences store.
        val keys = listOf("vade.draft.$session", DraftStore.filesKey(session)).filterNot(warmed::containsKey)
        if (keys.isEmpty()) return true
        // Read each independently. A corrupt or unavailable attachment row must
        // not replace valid text, and vice versa.
        val loaded = withContext(io) {
            keys.map { key ->
                if (!live()) return@map null
                val cipher = vault ?: return@map null
                tryOrNull { Loaded(cipher.read(key)) }
            }
        }
        if (detached || !live()) return false
        keys.forEachIndexed { index, key ->
            if (!warmed.containsKey(key)) {
                val result = loaded[index]
                if (result == null) memoryOnly.add(key)
                warmed[key] = result?.value
            }
        }
        return true
    }

    /** Never call DraftStore.clearAll(): a legacy or differently owned draft is not ours. */
    fun retire() {
        active.set(false)
        detach()
        writer.cancel()
    }

    /** Normal UI shutdown may flush an edit to the SAME, still authenticated owner. */
    fun finish() {
        if (detached) return
        if (live()) store.flush()
        detach()
        // Already dispatched writes still check factory identity again on the IO lane.
    }

    private fun detach() {
        detached = true
        debounce.cancel()
        store.forgetMemory()
        warmed.clear()
        memoryOnly.clear()
    }

    private class Loaded(val value: String?)

    private inline fun <T> tryOrNull(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Storage failure must never fall back to a public namespace or plaintext.
        null
    }

    companion object {
        private val draftIo = Dispatchers.IO.limitedParallelism(1)
        fun memory() = PairingDrafts({ true }, { null })

        /** Capture exactly once. An unknown identity cannot start writing to a later login. */
        fun forFactory(
            activeFactory: () -> Boolean,
            verifiedProof: () -> DraftProof?,
            open: (DraftProof) -> DraftCipher,
            main: CoroutineDispatcher = Dispatchers.Main.immediate,
            io: CoroutineDispatcher = draftIo,
        ): PairingDrafts {
            val captured = if (activeFactory()) verifiedProof() else null
            return PairingDrafts(
                current = { activeFactory() && (captured == null || captured.same(verifiedProof())) },
                open = { captured?.let(open) }, main = main, io = io,
            )
        }
    }
}
