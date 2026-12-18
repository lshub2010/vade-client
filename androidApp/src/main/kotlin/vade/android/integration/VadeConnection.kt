package vade.android.integration

import vade.noise.PairingDrafts

import vade.noise.DeviceFactory
import vade.noise.DeviceNotVerified
import vade.noise.DeviceTarget
import vade.noise.deviceAddressAllowed
import vade.noise.deviceFp
import vade.noise.nativeBackend
import vade.noise.parsePublicKey
import android.content.Context
import android.net.Uri
import vade.ui.data.RealSessionSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminClient
import vade.ui.admin.AndroidAdminOwner
import vade.ui.admin.HttpAdminApi
import vade.ui.admin.AndroidAdminState
import vade.ui.chat.AttachmentUploader
import vade.ui.chat.PendingAttachment
import vade.ui.chat.UploadFailedException
import vade.ui.data.PairingAttempt
import vade.ui.data.PairingRestoreOutcome
import vade.ui.data.PairingRuntime
import vade.ui.data.PairingRuntimeState
import vade.ui.data.PairingStores
import vade.ui.data.RawSourceStrings
import vade.ui.data.RealSessionState
import vade.ui.data.SessionRevocation
import vade.ui.data.pairingFailureKindOf
import vade.ui.data.sessionSourceFrom
import vade.ui.pages.real.RealSources
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeTransportFactory

/**
 * One composition owner, one connection. PairingRuntime owns the credential & transport
 * factory; a RealSources instance owns only the active connection and its observers.
 * Never substitute a fixture source, including during cold start, unpair and auth failure.
 */
class VadeConnection internal constructor(
    private val scope: CoroutineScope,
    val attachments: AndroidAttachmentBytes,
    private val vault: DeviceVault,
    private val draftVault: AndroidDraftVault,
    internal val adminOwner: AndroidAdminOwner,
    private val debug: Boolean = false,
) {
    var sources: RealSources? by mutableStateOf(null)
        private set
    internal val history = ConnectionHistory()
    internal val transport: TransportMark get() {
        val state = PairingRuntime.state as? PairingRuntimeState.Paired
        return transportMark(connected, usingDeviceKey, state?.tls == true,
            state?.trustMode == vade.ui.protocol.TlsTrustMode.SystemChain)
    }
    var connectionState: RealSessionState by mutableStateOf(RealSessionState.Disconnected)
        private set
    val connected: Boolean get() = connectionState == RealSessionState.Connected &&
        sources != null && observedFactory === PairingRuntime.pairedFactory && observedFactory?.isUsable == true
    val client: VadeClient? get() = if (connected) sources?.session?.client else null
    val endpoint: String? get() = PairingRuntime.pairedEndpoint?.takeIf {
        sources != null && observedFactory === PairingRuntime.pairedFactory
    }
    val canRetryStored: Boolean get() =
        (PairingRuntime.state as? PairingRuntimeState.Unpaired)?.storedCredentialKept == true
    var notice: String? by mutableStateOf(null)
        private set
    internal var restoredAtLaunch = false
        private set
    var busy: Boolean by mutableStateOf(false)
        private set
    internal var adminState: AndroidAdminState by mutableStateOf(adminOwner.state.value)
        private set
    private var adminJob: Job? = null
    var adminClient: AdminClient? by mutableStateOf(null)
        private set
    var admin: AdminApi? by mutableStateOf(null)
        private set
    private val adminRoute = CurrentAdmin { admin }
    private var uploadRoute: AndroidUploader? by mutableStateOf(null)
    val uploader: AttachmentUploader? get() = uploadRoute
    // Only a separately enrolled UI on this exact committed native attachment may approve.
    // A successful IK handshake / blob token is NOT evidence of approval authority.
    fun canApproveSession(sessionId: String): Boolean = client?.currentApprovalLease(sessionId) != null
    val devicePairingAvailable: Boolean get() = nativeBackend != null
    var devicePublicKey: String? by mutableStateOf(null)
        private set
    val deviceFingerprint: String? get() = devicePublicKey?.let(::deviceFp)
    val usingDeviceKey: Boolean get() = connected && observedFactory is DeviceFactory

    fun prepareDeviceKey() = perform {
        val backend = nativeBackend
        if (backend == null) {
            notice = "此版本未包含原生设备协议，请安装支持 Noise 的版本。"
            return@perform
        }
        try {
            devicePublicKey = withContext(Dispatchers.IO) {
                val seed = vault.read(allowCreate = true)
                try { backend.publicKey(seed) } finally { seed.fill(0) }
            }
            notice = "请让 Core 管理员先登记本机公钥，再输入 Core 的 X25519 公钥。"
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: LinkageError) {
            notice = "无法加载此设备的原生协议库。"
        } catch (_: Exception) {
            notice = "无法读取 Android 密钥库，未替换原有设备身份。"
        }
    }

    fun pairDevice(host: String, port: String, corePublicKey: String, tls: Boolean) = perform {
        val input = pairingInput(host, port, tls)
        val pin = parsePublicKey(corePublicKey)
        val backend = nativeBackend
        val name = input?.host
        if (backend == null || devicePublicKey == null) {
            notice = "请先获取本机公钥并在 Core 登记。"
            return@perform
        }
        if (name == null || !deviceAddressAllowed(name, tls) || (!tls && !cleartextAllowed(name, debug))) {
            notice = "请检查主机和端口。除本机回环和调试版模拟器外，设备连接必须使用 HTTPS。"
            return@perform
        }
        if (pin == null || pin.toHexString() == devicePublicKey) {
            notice = "请填写 Core 的 X25519 公钥（64 位十六进制），不要填写本机公钥或配对码。"
            return@perform
        }
        val target = DeviceTarget(name, requireNotNull(input.port).toInt(), tls, pin)
        val factory = backend.factory(target) { vault.read() }
        try {
            // The old pairing remains intact until the *pinned* peer completes IK.
            val verified = withTimeoutOrNull(PAIR_TIMEOUT_MS) {
                factory.connect().close()
                true
            } == true
            if (!verified) {
                notice = "设备连接超时，请检查网络、Core 公钥及登记状态。"
                return@perform
            }
            val previous = PairingRuntime.unpair()
            PairingStores.clear()
            PairingRuntime.install(factory, target.host, target.port, tls)
            synchronize(PairingRuntime.state)
            if (previous is SessionRevocation.Failed) {
                notice = "已切换设备连接，旧浏览器会话未能确认撤销。"
            }
        } catch (_: DeviceNotVerified) {
            notice = "Core 未完成设备验证，请核对 Core 公钥，确认本机公钥已获授权。"
        } finally {
            if (factory !== PairingRuntime.pairedFactory) withContext(NonCancellable) { factory.dispose() }
        }
    }

    private fun transferRoute(): AndroidUploader = uploadRoute?.takeIf { connected }
        ?: throw UploadFailedException("请先连接 Core。")
    suspend fun requireAttachmentAccess() = transferRoute().requireAttachmentAccess()
    internal fun attachmentRoute(source: RealSessionSource): AttachmentRoute? {
        if (sources?.session !== source || !connected) return null
        val route = uploadRoute ?: return null
        val openedClient = client ?: return null
        val socketOwner = openedClient.catalogOwner.value ?: return null
        val onSameSocket = openedClient.routeConnectionCheck() ?: return null
        return AttachmentRoute(route, openedClient, socketOwner) {
            connected && sources?.session === source && uploadRoute === route &&
                client === openedClient && onSameSocket()
        }.takeIf { it.isCurrent() }
    }

    internal fun uploadedThumbnailRoute(source: RealSessionSource): AttachmentRoute? =
        if (usingDeviceKey && source.config.tls && !source.config.allowInsecureTls) attachmentRoute(source) else null

    /** Captured socket and uploader; the generation is a UI invalidation signal, not a grant. */
    internal class AttachmentRoute(
        private val route: AndroidUploader,
        private val client: VadeClient,
        private val owner: VadeClient.CatalogOwner,
        private val current: () -> Boolean,
    ) {
        val socketGeneration get() = client.catalogOwner

        fun isCurrent(observed: VadeClient.CatalogOwner? = socketGeneration.value): Boolean =
            observed === owner && socketGeneration.value === owner && current()

        suspend fun save(
            context: Context, spec: BlobDownloadSpec, partIsCurrent: () -> Boolean,
            choose: suspend (String) -> Uri?,
        ): Boolean = route.save(context, spec, choose) {
            withContext(Dispatchers.Main.immediate) { isCurrent() && partIsCurrent() }
        }

        fun freshThumbnail(id: String, request: PendingAttachment, fileId: String): FreshUploadThumbnail? =
            if (isCurrent()) route.freshThumbnail(id, request, fileId) else null

        suspend fun uploadedThumbnail(receipt: FreshUploadThumbnail, previewIsCurrent: () -> Boolean): UploadedThumbnail =
            route.uploadedThumbnail(receipt) { isCurrent() && previewIsCurrent() }

        suspend fun thumbnail(fileId: String, previewIsCurrent: () -> Boolean): ByteArray =
            route.thumbnail(fileId) {
                withContext(Dispatchers.Main.immediate) { isCurrent() && previewIsCurrent() }
            }
    }

    internal var workspace by mutableStateOf(vade.android.features.sessions.SessionWorkspace())
        private set
    internal var drafts by mutableStateOf(PairingDrafts.memory())
        private set
    internal val conversations = vade.android.features.chat.ConversationMemory()
    private var observedFactory: VadeTransportFactory? = null
    private var stateJob: Job? = null
    private var operation: Job? = null
    private var closed = false

    /** Independent from the data plane and its change/cancellation lifecycle. */
    internal fun resumeAdmin(expected: AdminClient) {
        if (!closed && adminClient === expected && !expected.hasToken)
            scope.launch { adminOwner.resumeFor(expected) }
    }

    private fun startAdmin() {
        adminOwner.activate()
        adminJob = scope.launch {
            launch { adminOwner.restore() }
            adminOwner.state.collect { status ->
                if (!closed) {
                    adminState = status
                    if (adminClient !== status.client) {
                        adminClient = status.client
                        admin = status.client?.let(::HttpAdminApi)
                    }
                }
            }
        }
    }

    internal fun start() {
        PairingRuntime.noteBooted()
        startAdmin()
        perform {
            // An exported Activity's Intent extras are not authorization to switch servers,
            // consume a code, or replace a stored pairing. Only restore the user's own store.
            restore(PairingRuntime.restoreStoredCredential(emptySource()) { verifiedRestore(it, debug) })
            restoredAtLaunch = sources != null
        }
    }

    fun clearNotice() {
        notice = null
    }

    fun pair(host: String, port: String, code: String, tls: Boolean) {
        if (busy || closed) return
        val input = pairingInput(host, port, tls)
        if (input == null || code.isBlank()) {
            notice = if (input == null) "请分别填写主机和端口（1–65535），不要带路径。" else "请输入配对码。"
            return
        }
        if (!tls && !cleartextAllowed(input.host.orEmpty(), debug)) {
            clearNotice()
            notice = "此地址禁止明文连接，请开启 HTTPS 或使用本机回环地址。"
            return
        }
        perform {
            val result = withTimeoutOrNull(PAIR_TIMEOUT_MS) {
                PairingRuntime.switchCore(input, code)
            }
            if (result == null) {
                notice = "配对超时，未确认连接。请检查 Core 后再试；配对码可能已被使用。"
                return@perform
            }
            when (val attempt = result.attempt) {
                is PairingAttempt.Connected -> {
                    synchronize(PairingRuntime.state)
                    if (result.revocation is SessionRevocation.Failed) {
                        notice = "已切换 Core，旧会话未能确认撤销。请在旧 Core 检查。"
                    }
                }
                is PairingAttempt.Rejected -> {
                    notice = pairingFailureText(attempt.kind)
                }
            }
        }
    }

    fun retry() = perform {
        if (PairingRuntime.state is PairingRuntimeState.Paired) {
            // Recreate the connection from the existing factory, not the consumed pairing code.
            synchronize(PairingRuntime.state, force = true)
        } else {
            restore(PairingRuntime.retryStoredCredential { verifiedRestore(it, debug) })
        }
    }

    fun disconnect() = perform {
        if (PairingRuntime.state is PairingRuntimeState.Paired) {
            val device = PairingRuntime.pairedFactory is DeviceFactory
            val revoked = PairingRuntime.unpair()
            if (device) notice = "已断开设备连接。要撤销此设备的授权，请在 Core 移除登记。"
            if (revoked is SessionRevocation.Failed) {
                notice = "本机已断开，但未确认服务器撤销旧会话。"
            }
        } else if (canRetryStored) {
            PairingRuntime.noteCredentialRejected()
            notice = "已移除本机保存的配对。"
        }
        synchronize(PairingRuntime.state)
    }

    private fun perform(block: suspend () -> Unit) {
        if (busy || closed) return
        busy = true
        clearNotice()
        operation = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Exception text can carry network details, pairing codes or provider URIs.
                notice = pairingFailureText(pairingFailureKindOf(error))
            } finally {
                busy = false
            }
        }
    }

    private fun restore(result: PairingRestoreOutcome) {
        when (result) {
            is PairingRestoreOutcome.Restored -> synchronize(PairingRuntime.state)
            is PairingRestoreOutcome.Rejected -> notice = "已保存的配对失效，请使用新配对码。"
            is PairingRestoreOutcome.Unreachable -> notice = if (result.cause is StoredTransportBlocked)
                "已阻止旧连接，未发送凭据。请使用系统信任的 HTTPS 证书重新配对，或移除旧配对。"
            else "暂时连不上 Core。配对已保留，可稍后重连。"
            PairingRestoreOutcome.NoCredential -> Unit
        }
    }

    internal fun synchronize(state: PairingRuntimeState, force: Boolean = false) {
        if (closed || state !== PairingRuntime.state) return
        val paired = state as? PairingRuntimeState.Paired
        if (!force && observedFactory === paired?.factory) return
        val replaced = observedFactory != null && observedFactory !== paired?.factory
        if (observedFactory !== paired?.factory) {
            drafts.retire()
            drafts = paired?.let(draftVault::bind) ?: PairingDrafts.memory()
        }
        discardSources()
        if (replaced) {
            history.clear()
            workspace = vade.android.features.sessions.SessionWorkspace()
            conversations.clear()
            attachments.clear()
        }
        if (paired == null) {
            if (state is PairingRuntimeState.Unpaired && state.credentialRejected && notice == null) {
                notice = "Core 已拒绝当前凭据，请重新配对。"
            }
            return
        }
        val fresh = RealSources.of(sessionSourceFrom(emptySource()), adminRoute) ?: return
        observedFactory = paired.factory
        sources = fresh
        uploadRoute = AndroidUploader(fresh.session, attachments)
        stateJob = scope.launch {
            try {
                fresh.session.connect()
                fresh.session.state.collect { live ->
                    if (fresh === sources) {
                        connectionState = live
                        history.record(live)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (fresh === sources) {
                    connectionState = RealSessionState.Disconnected
                    history.record(connectionState)
                    notice = pairingFailureText(pairingFailureKindOf(error))
                }
            }
        }
    }

    private fun discardSources() {
        restoredAtLaunch = false
        stateJob?.cancel()
        stateJob = null
        connectionState = RealSessionState.Disconnected
        uploadRoute?.close()
        uploadRoute = null
        sources?.close()
        sources = null
        observedFactory = null
    }

    internal fun close() {
        closed = true
        operation?.cancel()
        drafts.finish()
        discardSources()
        adminJob?.cancel()
        adminOwner.close()
        adminClient = null
        admin = null
        conversations.clear()
        attachments.clear()
    }

    private companion object {
        const val PAIR_TIMEOUT_MS = 25_000L
        fun emptySource() = RawSourceStrings(null, null, null)
    }
}

@Composable
fun rememberVadeConnection(): VadeConnection {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val connection = remember(context, scope) {
        VadeConnection(scope, AndroidAttachmentBytes(context.contentResolver), DeviceVault(context),
            AndroidDraftVault(context),
            AndroidAdminOwner(context),
            debug = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }
    DisposableEffect(connection) {
        connection.start()
        onDispose { connection.close() }
    }
    val pairing = PairingRuntime.state
    LaunchedEffect(connection, pairing) { connection.synchronize(pairing) }
    return connection
}
