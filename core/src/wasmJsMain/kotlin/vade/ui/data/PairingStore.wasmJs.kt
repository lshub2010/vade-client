package vade.ui.data

/**
 * The browser retains the HttpOnly session. No body-token opt-in and no copy of
 * a credential in localStorage. Reload loses the independent page proof.
 */
private val wasmPairingStore: PairingStore = InMemoryPairingStore()

actual fun platformPairingStore(): PairingStore = wasmPairingStore
