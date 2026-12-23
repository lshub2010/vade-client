package vade.ui.app

import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import vade.ui.ds.components.GlassBackdropHost
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import vade.ui.admin.AdminEndpointPrefs
import vade.ui.admin.AdminTokenStore
import vade.ui.admin.parseAdminEndpoint
import vade.ui.data.*
import vade.ui.ds.components.GlassButton
import vade.ui.pages.chat.LocalWorkspaceOutboxes
import vade.ui.pages.chat.WorkspaceOutboxes
import vade.ui.ds.components.GlassCard
import vade.ui.navigation.LocalRouteQueuePending
import vade.ui.pages.sessions.LocalPendingSession
import vade.ui.ds.theme.VadeTheme
import vade.ui.ds.tokens.VadeDesign
import vade.ui.pages.profile.AdminBinding
import vade.ui.pages.profile.ProfileAccount
import vade.ui.pages.real.RealSources
import vade.ui.protocol.TlsTrustMode

internal val LocalWorkspaceSession = staticCompositionLocalOf<RealSessionSource?> { null }

/** The browser only targets its own origin; URL parameters never supply a credential. */
internal data class EntryEndpoint(val host: String, val port: Int, val tls: Boolean) {
    val address get() = (if (tls) "https://" else "http://") + host + ":" + port
    fun raw() = RawSourceStrings(SourceConfig.REAL, host, port.toString(), tls = tls)
}

internal fun parseEntryEndpoint(address: String, browserOrigin: EntryEndpoint? = null): EntryEndpoint? {
    // The admin URL parser is reused for its strict host/path validation, never for
    // its default port (8444 instead of 8443) or scheme (HTTP instead of HTTPS).
    val trimmed = address.trim()
    val url = if ("://" in trimmed) trimmed else "https://$trimmed"
    val authority = url.substringAfter("://")
    if (authority.any { it in "/?#@" }) return null
    val hasPort = ':' in authority.substringAfterLast(']')
    val endpoint = parseAdminEndpoint(if (hasPort) url else "$url:${SourceConfig.DEFAULT_PORT}") ?: return null
    val target = EntryEndpoint(endpoint.host.lowercase(), endpoint.port, endpoint.isSecure)
    if (!target.tls && !target.isLoopback) return null
    if (browserOrigin != null && target != browserOrigin) return null
    return target
}

internal fun canRestoreEntry(stored: StoredPairing, browserOrigin: EntryEndpoint?): Boolean {
    if (stored.trustMode != TlsTrustMode.SystemChain) return false
    val target = EntryEndpoint(stored.host.lowercase(), stored.port, stored.tls)
    return parseEntryEndpoint(target.address, browserOrigin) == target
}

internal fun connectionNotice(state: PairingRuntimeState.Unpaired): String? = when {
    state.storedCredentialKept -> "暂时无法连接。上次的配对还在，可以使用已有凭据重试。"
    state.credentialRejected -> "上次的配对已失效，请从 Core 获取新码。"
    state.codeRejected -> "配对码无效、已使用或已过期，请获取新码。"
    state.disconnected -> "已断开连接。远端会话仍留在原来的 Core。"
    else -> null
}

private fun pairingFailure(kind: PairingFailureKind) = when (kind) {
    PairingFailureKind.BadCode -> "配对码无效、已使用或已过期，请获取新码。"
    PairingFailureKind.CertificateUntrusted -> "证书验证失败。请检查服务地址和证书。"
    PairingFailureKind.BrowserCookieMissing -> "浏览器没有取得可用的会话凭据，请核对同源代理和 Core 设置后获取新码。"
    PairingFailureKind.BadConfig -> "地址或端口无效，远程连接必须使用 HTTPS。"
    PairingFailureKind.NotAvailableHere -> "当前平台无法兑换配对码。"
    PairingFailureKind.Network, PairingFailureKind.ServerDown -> "无法连接 Core，请核对地址和服务状态后重试。"
}

internal val LocalConnectionManager = staticCompositionLocalOf<(() -> Unit)?> { null }
internal val LocalProfileAccount = staticCompositionLocalOf { ProfileAccount() }

internal fun activeAdminBinding(): AdminBinding {
    val endpoint = runCatching { AdminEndpointPrefs.endpoint()?.baseUrl }.getOrNull() ?: return AdminBinding.Unbound
    val saved = runCatching { AdminTokenStore.load() }.getOrNull()
    return if (saved != null && saved.endpoint == endpoint && !saved.isExpired(epochNowMs() / 1000L)) {
        AdminBinding.Bound(endpoint, saved.deviceId)
    } else AdminBinding.EndpointOnly(endpoint)
}

/**
 * The product entry never falls back to a writable fixture. Only explicit demo mode
 * reaches VadeApp with no source. Keep the gate above the Web font-generation key:
 * replacing typefaces must not consume a one-time code twice or recreate the socket.
 */
@Composable
internal fun ConnectionGate(
    demo: Boolean,
    browserOrigin: EntryEndpoint? = null,
    desktopLaunch: (() -> RawSourceStrings)? = null,
    diagnosticSave: DiagnosticSave? = null,
    deviceVault: WorkspaceDeviceVault? = null,
    admin: WorkspaceAdmin? = null,
    navigation: vade.ui.pages.modules.NavigationRequest? = null,
    allowLegacyAdmin: Boolean = true,
    content: @Composable (RealSources?) -> Unit,
) {
    if (demo) {
        content(null)
        return
    }
    DisposableEffect(admin) { onDispose { admin?.close() } }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<String?>(null) }
    var manage by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(browserOrigin?.address ?: "https://127.0.0.1:8443") }
    var code by remember { mutableStateOf("") }
    var deviceMode by remember(deviceVault) { mutableStateOf(false) }
    val state = PairingRuntime.state
    val paired = state as? PairingRuntimeState.Paired
    val disconnectFirst = paired != null &&
        (browserOrigin != null || paired.factory.requiresDisconnectBeforePairing)
    val data = remember(paired?.factory, admin, allowLegacyAdmin) {
        paired?.let {
            val source = sessionSourceFrom(RawSourceStrings(null, null, null))
            // Workspace owners never fall back to the old unencrypted preference store.
            if (admin == null && allowLegacyAdmin) {
                RealSources.of(source)
            } else {
                RealSources.of(source, admin = null)
            }
        }
    }
    DisposableEffect(data) { onDispose { data?.close() } }
    val outboxes = remember(data, paired) {
        if (data == null || paired == null || !paired.tls || data.session.config.allowInsecureTls) null
        else WorkspaceOutboxes { owner ->
            val source = data.session
            val config = source.config
            PairingRuntime.state === paired && paired.factory.isUsable && source.usesFactory(paired.factory) &&
                source.client === owner && config.tls && config.trustMode == paired.trustMode &&
                config.host == paired.host && config.port == paired.port
        }
    }
    DisposableEffect(outboxes) { onDispose { outboxes?.clear() } }
    // The history belongs to this exact live source, not a hostname or a saved profile.
    // Observe above the screen/theme subtree; a new pairing starts an empty window.
    val mode = LocalWorkspaceMode.current
    val diagnostics = remember(data, mode, diagnosticSave) {
        if (data != null && mode != null && diagnosticSave != null) {
            WorkspaceDiagnostics(mode, data.session.connectionState, diagnosticSave)
        } else null
    }
    LaunchedEffect(diagnostics) { diagnostics?.observe() }
    val target = parseEntryEndpoint(address, browserOrigin)
    // Discard the previous flow's value on a Core switch, even for the same host.
    val currentProtection = if (paired != null && data != null) key(data) {
        val link by data.session.connectionState.collectAsState()
        currentWorkspaceProtection(paired, data.session.config, link)
    } else null
    suspend fun restore() {
        val stored = PairingStores.load() ?: return
        // Reject legacy trust-all and stale cross-origin records before doing any I/O.
        if (!canRestoreEntry(stored, browserOrigin)) {
            notice = "旧配对的地址或证书策略不符合当前要求，请重新配对。"
            return
        }
        address = EntryEndpoint(stored.host, stored.port, stored.tls).address
        PairingRuntime.retryStoredCredential()
    }
    suspend fun pair(destination: EntryEndpoint, entered: String) {
        val outcome = withTimeoutOrNull(20_000L) {
            PairingRuntime.switchCore(destination.raw(), entered)
        }
        code = ""
        when (val attempt = outcome?.attempt) {
            null -> notice = "配对超时，结果未确认。若原配对码已使用，请获取新码。"
            is PairingAttempt.Rejected -> notice = pairingFailure(attempt.kind)
            is PairingAttempt.Connected -> {
                if (outcome.revocation is SessionRevocation.Failed) {
                    manage = true
                    notice = "新 Core 已配对，但旧会话未确认撤销。请到旧 Core 核对。"
                } else manage = false
            }
        }
    }
    suspend fun perform(block: suspend () -> Unit) {
        try {
            notice = null
            block()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            notice = "未能确认连接，请检查网络与本机配对记录。"
        } finally {
            busy = false
        }
    }
    fun launch(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        confirmDisconnect = false
        scope.launch { perform(block) }
    }
    LaunchedEffect(Unit) {
        PairingRuntime.noteBooted()
        perform {
            if (PairingRuntime.state is PairingRuntimeState.Paired) return@perform
            val raw = desktopLaunch?.invoke()?.takeIf { it.source?.trim()?.lowercase() == SourceConfig.REAL }
            if (raw == null) {
                restore()
            } else {
                // The explicit desktop startup channel is kept for controlled runs.
                // Never send a credential to a substituted default after invalid input.
                val spec = runCatching { SourceConfig.parse(raw) as SourceSpec.Real }.getOrNull()
                if (spec == null) {
                    notice = "启动参数中的端口无效，请重新填写地址。"
                    return@perform
                }
                val local = EntryEndpoint(spec.host, spec.port, spec.tls).isLoopback
                address = EntryEndpoint(spec.host, spec.port, spec.tls || !local).address
                val validated = parseEntryEndpoint(address)
                if (validated == null || !validated.host.equals(spec.host, ignoreCase = true) || validated.port != spec.port) {
                    notice = "启动参数中的主机无效，请核对地址。"
                } else if (spec.pairCode != null) {
                    pair(validated, requireNotNull(spec.pairCode))
                } else if (PairingStores.load()?.let { canRestoreEntry(it, validated) } == true) {
                    restore()
                }
            }
        }
    }
    if (paired != null && data != null && !manage && !busy) {
        val pendingTextForSession = remember(outboxes) {
            { id: String -> outboxes?.hasPending(id) == true }
        }
        CompositionLocalProvider(
            LocalWorkspaceDiagnostics provides diagnostics,
            LocalWorkspaceAdmin provides admin,
            LocalWorkspaceSession provides data.session,
            // One paired in-memory queue owner for navigation and destructive session confirmation.
            LocalRouteQueuePending provides pendingTextForSession,
            LocalPendingSession provides pendingTextForSession,
            LocalWorkspaceOutboxes provides outboxes,
            LocalWorkspaceProtection provides currentProtection,
            LocalConnectionManager provides {
                address = EntryEndpoint(paired.host, paired.port, paired.tls).address
                code = ""
                deviceMode = false
                notice = null
                confirmDisconnect = false
                manage = true
            },
        ) {
            key(data) { content(data) }
        }
        return
    }
    // A pre-login hint must never become a deferred action against a new pairing.
    if (!busy || navigation?.cold == false) SideEffect {
        if (navigation?.discard() == true) notice = "当前没有可用的工作区，请连接后重新打开链接。"
    }
    VadeTheme {
        val colors = VadeDesign.colors
        val miuix = LocalMiuixWorkspace.current
        val inputRadius = if (miuix) 14.dp else TextFieldDefaults.CornerRadius
        val inputMargin = if (miuix) DpSize(14.dp, 10.dp) else TextFieldDefaults.InsideMargin
        val inputColors = if (miuix) TextFieldDefaults.textFieldColors(
            labelColor = MiuixTheme.colorScheme.onSecondaryVariant,
        ) else TextFieldDefaults.textFieldColors()
        GlassBackdropHost(rememberLayerBackdrop(), Modifier.fillMaxSize(), background = { if (!miuix) WorkspaceBackdrop() }) {
            WorkspaceWelcome {
                Text(
                    if (paired == null) "连接到 Core" else "管理连接",
                    style = VadeDesign.typography.title, color = colors.onSurface,
                )
                Text(
                    when {
                        disconnectFirst -> "此站点共用浏览器会话。要重新配对，请先断开当前连接，再输入新的一次性配对码。"
                        deviceMode -> "使用预先登记的本机公钥登录。远程连接仍须使用可信的 HTTPS。"
                        paired != null -> "已配对 ${paired.host}:${paired.port}。新配对完成后才会切换，管理面绑定独立保留。"
                        browserOrigin != null -> "使用当前站点的 Core。请确认页面来自你信任的服务，再输入一次性配对码。"
                        else -> "输入你信任的 Core 地址和一次性配对码。远程连接必须使用 HTTPS。"
                    },
                    style = VadeDesign.typography.body, color = colors.textSecondary,
                )
                if (outboxes != null && outboxes.count > 0) {
                    Text(
                        "还有 ${outboxes.count} 条文本未确认送达。切换或移除配对会清空本机待发内容，请先返回会话核对。",
                        style = VadeDesign.typography.body, color = colors.danger,
                    )
                }
                currentProtection?.let { WorkspaceProtectionDetail(it) }
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    contentPadding = if (miuix) PaddingValues(0.dp) else PaddingValues(20.dp),
                ) {
                    TextField(address, { address = it; notice = null; code = ""; confirmDisconnect = false },
                        enabled = !busy && browserOrigin == null, label = "Core 地址", singleLine = true,
                        cornerRadius = inputRadius, insideMargin = inputMargin, colors = inputColors,
                        modifier = Modifier.fillMaxWidth())
                    if (deviceVault != null && browserOrigin == null && !disconnectFirst) {
                        Spacer(Modifier.height(8.dp))
                        GlassButton(
                            onClick = { deviceMode = !deviceMode; code = ""; notice = null; confirmDisconnect = false },
                            enabled = !busy, modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (deviceMode) "改用一次性配对码" else "使用设备密钥 · 支持附件上传") }
                    }
                    if (deviceMode && deviceVault != null && !disconnectFirst) {
                        Spacer(Modifier.height(12.dp))
                        WorkspaceDeviceForm(deviceVault, target, busy, ::launch) { result ->
                            deviceMode = false
                            manage = result is SessionRevocation.Failed
                            if (manage) notice = "设备已连接，但旧会话未确认撤销。请到旧 Core 核对。"
                        }
                    }
                    if (!deviceMode && !disconnectFirst) target?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it.pairingHint(), style = VadeDesign.typography.caption,
                            color = if (it.tls) colors.textSecondary else colors.danger)
                    }
                    if (!disconnectFirst && !deviceMode) {
                        Spacer(Modifier.height(12.dp))
                        TextField(code, { code = it; notice = null; confirmDisconnect = false },
                            enabled = !busy && target != null, label = "一次性配对码", singleLine = true,
                            cornerRadius = inputRadius, insideMargin = inputMargin, colors = inputColors,
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.height(12.dp))
                    val info = when {
                        busy -> "正在核对配对状态…"
                        notice != null -> notice
                        target == null && browserOrigin != null -> "请通过 HTTPS 或本机地址访问同源 Core。"
                        target == null -> "请填写主机和端口，不要附加路径。仅本机回环地址允许使用 HTTP。"
                        state is PairingRuntimeState.Unpaired -> connectionNotice(state)
                        else -> null
                    }
                    if (info != null) {
                        Text(info, color = colors.textSecondary, style = VadeDesign.typography.caption)
                        Spacer(Modifier.height(12.dp))
                    }
                    if (!disconnectFirst && !deviceMode) {
                        GlassButton(
                            onClick = { if (target != null && code.isNotBlank()) launch { pair(target, code) } },
                            enabled = !busy && target != null && code.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (paired == null) "配对并连接" else "切换到新连接") }
                    }
                    if (!deviceMode && state is PairingRuntimeState.Unpaired && state.storedCredentialKept) {
                        Spacer(Modifier.height(8.dp))
                        GlassButton(onClick = { launch { restore() } }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("使用已保存的配对重连")
                        }
                    }
                }
                if (paired != null) {
                    GlassButton(onClick = { manage = false; deviceMode = false; code = "" }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("返回当前连接")
                    }
                    GlassButton(
                        onClick = {
                            if (!confirmDisconnect) confirmDisconnect = true else launch {
                                val result = PairingRuntime.unpair()
                                if (result is SessionRevocation.Failed) notice = "本机配对已移除，旧会话未确认撤销。"
                                code = ""
                                deviceMode = false
                                manage = false
                            }
                        },
                        enabled = !busy, dangerous = true, modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (confirmDisconnect) "确认断开并移除本机配对" else "断开并移除配对") }
                }
            }
        }
    }
}
