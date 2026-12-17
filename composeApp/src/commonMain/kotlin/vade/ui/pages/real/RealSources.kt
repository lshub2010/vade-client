package vade.ui.pages.real

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import vade.ui.admin.AdminApi
import vade.ui.admin.AdminClient
import vade.ui.admin.AdminEndpointPrefs
import vade.ui.admin.AdminTokenStore
import vade.ui.admin.HttpAdminApi
import vade.ui.chat.AttachmentUploader
import vade.ui.chat.DraftStore
import vade.ui.app.WorkspaceNoiseFactory
import vade.ui.data.PairingRuntime
import vade.ui.data.AUTO_CONNECT_TIMEOUT_MS
import vade.ui.data.AutoConnectingSessionSource
import vade.ui.data.BlobByteSource
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.data.SessionSource
import vade.ui.data.isPermanentConnectFailure
import vade.ui.data.sessionSourceFromEnvironment
import vade.ui.pages.activity.ActivitySource
import vade.ui.pages.capabilities.CapabilitiesSource
import vade.ui.pages.memory.MemorySource
import vade.ui.pages.sessions.FailureKind
import vade.ui.pages.sessions.SessionsSource
import vade.ui.pages.sessions.SessionsState
import vade.ui.pages.skills.SkillsSource
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.platformHttpClient

/**
 * 第 8 棒 · 五个页面源的**统一构造入口**：把一条真连接装成页面认识的五条数据缝。
 *
 * ```
 * RealSources
 *  ├── session: RealSessionSource        ← 唯一的一条 WebSocket（不复制、不新建第二条）
 *  ├── sessions      → session/list + session/group.list（+ 三个分组写动作）
 *  ├── activity      → task/list
 *  ├── capabilities  → ui/modules（ModuleCatalog）
 *  ├── skills        → GET/PATCH /admin/api/skills   ← 管理面，另一条 HTTP 通道
 *  └── memory        → /admin/api/memory/…           ← 管理面
 * ```
 *
 * ## 连接只有一条
 *
 * 五个源共用**同一个** [RealSessionSource]：它不是「一个数据源」，而是这条连接的持有者
 * （transport、重连退避、事件流都在它身上）。每个源都通过 [RealCoreLink] 拿**当前**的
 * [VadeClient] —— 断线重连换 client 不换 source，所以这里绝不能缓存 client。
 *
 * ## 装配来源（三条路）
 *
 * - [fromEnvironment]：三端入口的唯一入口，复用 `sessionSourceFromEnvironment()` 那套
 *   开关（env / intent extras / URL query + 已配对的桥），**不重写第二份解析**；
 * - [of]：拿一条已经建好的 [SessionSource] 反查真源（测试 / 以后的组合根）；
 * - [rememberRealSources]：三端入口在组合里调用的那一行（remember 一次 + 销毁时关连接）。
 *
 * ## 为什么管理面是 `null` 也可能
 *
 * 管理面（`/admin/api/…`）不在数据面协议里，地址与 Bearer 只能由人绑定后落盘
 * （[AdminEndpointPrefs] / [AdminTokenStore]）。没有落盘记录时 [admin] 为 `null`，
 * 技能与记忆两个源会落到 **`Unauthorized`（未授权）** 而不是「空列表」——「没有凭据」
 * 与「core 说没有技能」是两件事，页面上也是两套文案。
 *
 * @param session 真连接（唯一一条）。
 * @param admin 管理面；`null` = 没有可用的管理面地址 / 令牌。
 * @param scope 源自己的协程作用域（能力页的清单观察者活在它上面）。
 */
class RealSources internal constructor(
    val session: RealSessionSource,
    private val admin: AdminApi?,
    private val scope: CoroutineScope,
    /**
     * 第 11 棒 · 附件字节来源。`PendingAttachment` 只带 name/mime/size，字节由 shell 读
     * （文件选择器 / 平台 IO）。Desktop/Web 由 WorkspaceHost 绑定选择器；其它宿主默认 [NoPickerByteSource] 会让上传
     * 在出网前明确失败（`选文件需后续棒次`），而不是编造字节。将来接选择器时，只需在
     * 构造真源的地方传一个真实现 —— 本类以下一行都不用改。
     */
    private val blobBytes: BlobByteSource = NoPickerByteSource,
) {

    // ChatState is short-lived; the authenticated factory outlives page/tab changes.
    // A session ID alone is not a user identity. Never read or write the legacy
    // unscoped preferences for real conversations (including Web localStorage).
    private val sealedDrafts = (PairingRuntime.pairedFactory as? WorkspaceNoiseFactory)
        ?.takeIf { it.verifiedNoise && session.usesFactory(it) }?.sealedDrafts()
    internal val drafts = sealedDrafts?.store ?: DraftStore()
    internal val needsDraftRead get() = sealedDrafts != null
    internal suspend fun prepareDrafts(id: String) = sealedDrafts?.prepare(id) ?: true

    private val link = RealCoreLink(session)

    /** 会话列表 + 分组（读 + `SessionGroupActions` 写）。 */
    val sessions: SessionsSource = RealSessionsSource(link)

    /** 活动时间线（`task/list`）。 */
    val activity: ActivitySource = RealActivitySource(link)

    /** 能力 / 模块清单（`ui/modules`）。 */
    val capabilities: CapabilitiesSource = RealCapabilitiesSource(link, scope)

    /** 技能（管理面）。 */
    val skills: SkillsSource = RealSkillsSource(admin)

    /** 记忆（管理面）。 */
    val memory: MemorySource = RealMemorySource(admin)

    /**
     * 第 11 棒 · 附件上传的**真通道**（`/ui/blob*` 六条路由，见
     * [RealAttachmentUploader]）。凭据来自 `ui/blob.token`（[RealSessionSource.blobToken]，
     * 与适配器包共用同一个闸门），地址就是 `/ws` 那条监听器。
     *
     * 三件容易接错的事，这里一次接对：
     *  - **base URL 不另配**：[RealAttachmentUploader.baseUrlOf] 只由 `config.tls` 决定
     *    scheme，端口/主机一字不改 —— `/ui/blob*` 和 `/ws` 是同一个 ASGI app；
     *  - **TLS 信任档位跟着走**：`platformHttpClient(config.allowInsecureTls)`，否则
     *    「WS 能连、上传永远失败」会在用户确认过自签证书的 core 上稳定复现；
     *  - **一个 app 一份 client**（lazy，[close] 关）：每次会话页重建都 new 一个
     *    `HttpClient` 会把连接池和 keep-alive 全丢掉。
     */
    val uploader: AttachmentUploader get() = lazyUploader.value

    private val lazyChannel = lazy {
        KtorBlobChannel(
            baseUrl = RealAttachmentUploader.baseUrlOf(session.config),
            credentials = BlobCredentials { session.blobToken() },
            http = platformHttpClient(session.config.allowInsecureTls),
        )
    }

    private val lazyUploader = lazy { uploaderFor(blobBytes) }

    internal fun uploaderFor(bytes: BlobByteSource): AttachmentUploader =
        RealAttachmentUploader(bytes, lazyChannel.value)

    /**
     * 关掉这条真源：先停本类的观察协程，再把连接关掉。
     *
     * `disconnect()` 是 suspend，而组合销毁（`DisposableEffect.onDispose`）不是 —— 所以
     * 用一个**独立**的一次性作用域去关，绝不在已被取消的 [scope] 里 launch（那会让
     * disconnect 永远不执行，旧 client 的 runner 按退避无限重连 —— 正是第 7 棒删旧 UI
     * 时被清掉的那条 `UiState.dispose()` 的职责）。
     */
    fun close() {
        (sessions as? RealSessionsSource)?.retire()
        sealedDrafts?.finish() ?: drafts.forgetMemory()
        scope.cancel()
        // 第 11 棒 · 上传通道的 HttpClient 归本类所有（只在真的用过上传时才建出来）。
        if (lazyChannel.isInitialized()) lazyChannel.value.close()
        closeScope.launch {
            try {
                session.disconnect()
            } catch (_: Throwable) {
                // 关连接失败没有下一步可做：进程/页面正在销毁，这里只剩「别把异常抛进
                // 无人接管的协程」这一件事。
            }
        }
    }

    companion object {

        /**
         * 三端入口的装配点：环境 / extras / query 说「用真源」或「已经配对过」时返回真源，
         * 否则 `null`（调用方保持现有的假源演示路径，逐字节不变）。
         *
         * 解析与连接形状全部复用 [sessionSourceFromEnvironment]：这里只负责把它的结果
         * 反查成 [RealSessionSource]，不重写第二份开关逻辑（两份解析必然漂移）。
         */
        fun fromEnvironment(): RealSources? = of(sessionSourceFromEnvironment())

        /**
         * [source] → [RealSources]；不是真源（夹具 / 未配对空源）时返回 `null`。
         *
         * 生产形态是 `AutoConnectingSessionSource` 包住 [RealSessionSource]（它负责
         * 「首次读取才连接」的懒连接语义）；两者都能反查到同一条真连接，所以这里两种都认。
         *
         * **关于 `source.delegate`**：它是 `internal`，`SourceConfig` 的注释写着
         * 「Test/diagnostic access」。这里用它而不是「在 SourceConfig 里再拆一份配置
         * 重新构造一个 RealSessionSource」——后者会让同一个 core 出现**两条装配**，
         * 连接参数/凭据/重连策略迟早漂移，而且第二条连接是白开的。
         * 越界代价只有一处、且是编译期可见的（`internal` 出了模块就编不过），
         * 比「两份装配」的运行时漂移便宜得多。
         */
        fun of(
            source: SessionSource,
            admin: AdminApi? = adminApiFromPrefs(),
        ): RealSources? {
            val real = when (source) {
                is RealSessionSource -> source
                is AutoConnectingSessionSource -> source.delegate
                else -> null
            } ?: return null
            return RealSources(
                session = real,
                admin = admin,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            )
        }

        /**
         * 落盘的管理面凭据 → [AdminApi]；没有地址（从未绑定过管理面）时 `null`。
         *
         * token 按**端点**取（[AdminTokenStore.accessTokenFor]）：换绑到另一台 core 之后
         * 旧 token 不会发给新地址（那正是 `AdminTokenStore` 的地址绑定纪律）。token 为
         * `null` 时仍然返回 client —— 每个请求都会被 `AdminClient` 判成 `Unauthorized`，
         * 那是「没有凭据」的明确态，比在这里猜一个「空列表」诚实。
         */
        fun adminApiFromPrefs(): AdminApi? {
            val endpoint = runCatching { AdminEndpointPrefs.endpoint() }.getOrNull() ?: return null
            val baseUrl = endpoint.baseUrl
            return HttpAdminApi(
                AdminClient(
                    baseUrl = baseUrl,
                    tokenProvider = { runCatching { AdminTokenStore.accessTokenFor(baseUrl) }.getOrNull() },
                ),
            )
        }
    }
}

/**
 * 三端入口在组合里调用的那一行：**只建一次**（remember），销毁时关连接。
 *
 * 为什么必须是 composable 而不是在入口里裸调 `RealSources.fromEnvironment()`：那个函数
 * 每次调用都会新建一条 `RealSessionSource` + 一个 `VadeClient`，落在 `setContent {}` 里
 * 就是「任何重组都把连接掐了重开」（`EntrySourceRememberPinTest` 钉住的那类事故）。
 */
@Composable
fun rememberRealSources(): RealSources? {
    val sources = remember { RealSources.fromEnvironment() }
    DisposableEffect(sources) {
        onDispose { sources?.close() }
    }
    return sources
}

/** 关连接用的一次性作用域（见 [RealSources.close]）。 */
private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * 五个源共用的「拿到一条**已连上**的 client」窄口。
 *
 * 为什么不让各源自己 `session.connect()`：连接等待有明确的三条纪律，写五遍必然漂移 ——
 *  1. 永远等**当前** client（重连换 client 不换 source），绝不缓存；
 *  2. 等待有上限（[AUTO_CONNECT_TIMEOUT_MS]），core 没起不能挂死页面；
 *  3. 失败要带**真实原因**：码错 / 过期 / 401 这类**永久失败**立刻把原异常抛出去
 *     （分类由 `sessionsFailureOf` 做），传输层错误超时后报 UNAVAILABLE 并附上最后一次
 *     失败的原话 —— 不编「core 没起 / 端口不对」。
 */
internal class RealCoreLink(private val session: RealSessionSource) {

    /** 真源本身（能力页要读它的 `moduleCatalog` 通道、会话页要它的 `createSession`）。 */
    val real: RealSessionSource get() = session

    /**
     * 连上并返回当前 client；连不上时抛 [VadeException]（原码优先）。
     *
     * 调用方一律把它包在 try/catch 里，用 `sessionsFailureOf` 分类 —— 本类不写第二套分类。
     */
    suspend fun client(): VadeClient {
        session.connect() // 幂等：协议客户端自己管重连循环
        val reached = withTimeoutOrNull(AUTO_CONNECT_TIMEOUT_MS) {
            session.state.first { state ->
                state is RealSessionState.Connected ||
                    (state is RealSessionState.Reconnecting &&
                        isPermanentConnectFailure(session.lastConnectFailure))
            }
        }
        if (reached is RealSessionState.Connected) {
            return session.client ?: throw VadeException(
                VadeErrorCodes.UNAVAILABLE,
                "source reports Connected but holds no client",
            )
        }
        val cause = session.lastConnectFailure
        // 永久失败（码错 / 过期 / 401 / 身份或协议不匹配）：原码原话抛出去，不空等。
        if (reached != null && cause != null) throw cause
        val config = session.config
        val lastWords = cause?.message?.takeIf { it.isNotBlank() }?.let { "；最后一次失败：$it" }.orEmpty()
        throw VadeException(
            VadeErrorCodes.UNAVAILABLE,
            "core at ${config.host}:${config.port} not reachable within " +
                "${AUTO_CONNECT_TIMEOUT_MS}ms (auto-connect)$lastWords",
        )
    }
}

/**
 * `sessionsFailureOf` 的结论 → 一行给人看的 message。
 *
 * 分类**只有一份**（`sessionsFailureOf` 里的 `-32601` / `NOT_FOUND + unknown method` 判定）；
 * 这里只负责把「不支持」这件事说清楚 —— 各页面的 `Failed` 类型没有 `kind` 字段，
 * 若不前缀，「不支持」会被读成「出错」，用户会一直点重试。
 */
internal fun realFailureMessage(failure: SessionsState.Failed): String =
    if (failure.kind == FailureKind.Unsupported) {
        "该 core 不支持此方法：${failure.message}"
    } else {
        failure.message
    }

/**
 * `Throwable` 是不是「cancel 掉了」——**必须原样重抛**，绝不能落成一条失败状态。
 *
 * 页面切走 / 换筛选会取消上一次 refresh：把它画成 `Failed` 会让「快速连点筛选」出现
 * 一闪而过的错误横幅。
 */
internal fun Throwable.rethrowIfCancelled() {
    if (this is CancellationException) throw this
}
