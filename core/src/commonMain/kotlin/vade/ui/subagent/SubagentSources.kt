package vade.ui.subagent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import vade.ui.data.VadeErrorCategory
import vade.ui.data.loadErrorCategoryOf
import vade.ui.data.loadErrorCodeOf
import vade.ui.protocol.SubagentListParams
import vade.ui.protocol.SubagentRunView as ProtocolRunView
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

/*
 * 子代理读取的**数据层**：源接口、分页、真适配器、三态加载器。
 *
 * 从 `subagent/SubagentCard.kt` 拆出来的：那个文件原本是「皮肤年代的卡片 UI + 数据层」
 * 合体。卡片随皮肤层一起删除，数据层还要给 `data/ActivitySeams.kt`（活动页缝）使用。
 * 这里只保留与渲染无关的部分 —— 接口、错误分类、加载状态机，一个 Compose 组件都没有。
 */

/**
 * G · `subagent/list` 的窄口（RFC-0012 §6.1）。
 *
 * **为什么是 pull 不是事件流**：契约原文 ——「The run's LIFETIME truth is the
 * `subagent_runs` table — the events are increments, this is the pull」。`subagent.spawned`
 * / `subagent.status` / `subagent.result` 只是增量：拿增量拼列表，掉线/重连后就会留下永久
 * 空洞（事件没有 replay），而这正是本批要消灭的「零件齐但没人喂数据」。所以列表以本接口
 * 为唯一真相，事件留给「列表已到达后做增量刷新」的后续批次。
 *
 * [sessionId] = `null` 表示**跨会话**，这是契约允许的（`session_id` 省略 = across
 * sessions，且明确 **不是** shared execution）；每行自带 `parent_session_id`，客户端
 * 不做任何聚合，只把服务端原样返回的行画出来。
 */
interface SubagentSource {
    /** Throws on every failure — an empty list is never a stand-in for a failed read. */
    suspend fun list(sessionId: String?): SubagentPage
}

/**
 * One page of `subagent/list`. [nextCursor] is the contract's opaque keyset cursor,
 * passed through verbatim (clients MUST NOT parse it); non-null means the page was full
 * and more runs exist.
 */
data class SubagentPage(
    val runs: List<SubagentRunView>,
    val nextCursor: String? = null,
)

/**
 * The real [SubagentSource]: one typed RPC against [VadeClient], mapped 1:1 onto the UI
 * snapshot type. Pure adapter — owns no connection and no state.
 *
 * ## Invariants re-checked on the reply
 * The codec already requires `runs` + `run_id` / `parent_session_id` / `label` /
 * `state` / `created_at` / `duration_ms`; two contract rules are re-checked here because
 * violating them would paint a wrong page:
 *  1. a **scoped** read must only contain runs whose `parent_session_id` is the requested
 *     session (the param is a filter, not a hint) → `PROTOCOL_MISMATCH`;
 *  2. `run_id` must be the contract's `run_<32hex>` → `PROTOCOL_MISMATCH` (malformed ids
 *     are exactly what `subagent/get` refuses with INVALID_ARGUMENT, so a list carrying
 *     one is a broken core, not a run).
 *
 * A blank (but non-null) `session_id` is refused BEFORE any frame is built
 * (`INVALID_ARGUMENT`), same discipline as `UsageSourceReal`.
 */
class SubagentSourceReal(private val client: VadeClient) : SubagentSource {

    override suspend fun list(sessionId: String?): SubagentPage {
        if (sessionId != null && sessionId.isBlank()) {
            throw VadeException(
                VadeErrorCodes.INVALID_ARGUMENT,
                "params.session_id must be non-blank when present",
            )
        }
        val result = client.subagentList(
            SubagentListParams(sessionId = sessionId, limit = PAGE_LIMIT),
        )
        for (run in result.runs) {
            if (!RUN_ID.matches(run.runId)) {
                throw VadeException(
                    VadeErrorCodes.PROTOCOL_MISMATCH,
                    "subagent/list returned run_id=\"${run.runId}\" (contract: run_<32hex>)",
                )
            }
            if (sessionId != null && run.parentSessionId != sessionId) {
                throw VadeException(
                    VadeErrorCodes.PROTOCOL_MISMATCH,
                    "subagent/list filtered on session_id=\"$sessionId\" but returned " +
                        "run ${run.runId} of parent_session_id=\"${run.parentSessionId}\"",
                )
            }
        }
        return SubagentPage(result.runs.map { it.toRunView() }, result.nextCursor)
    }

    private companion object {
        /** Server default is 50; pinning it keeps the page size out of the UI. */
        const val PAGE_LIMIT = 50

        val RUN_ID = Regex("run_[0-9a-fA-F]{32}")
    }
}

/**
 * Protocol row → UI snapshot, field for field. Nothing is defaulted: an absent optional
 * stays `null` and the card renders「暂无数据」, never a fabricated value.
 */
fun ProtocolRunView.toRunView(): SubagentRunView = SubagentRunView(
    runId = runId,
    parentSessionId = parentSessionId,
    parentTurnId = parentTurnId,
    childSessionId = childSessionId,
    label = label,
    state = SubagentState.fromRaw(state),
    createdAt = createdAt,
    finishedAt = finishedAt,
    resultDigest = resultDigest,
    resultChars = resultChars,
    errorCode = errorCode,
    resultPreview = resultPreview,
    durationMs = durationMs,
)

/** The three states of one `subagent/list` read. There is no fourth, silent "empty". */
sealed interface SubagentLoadState {
    /** A `subagent/list` is in flight (also the panel's pre-first-request phase). */
    data object Loading : SubagentLoadState

    /** The contract reply is on screen. */
    data class Ready(val page: SubagentPage) : SubagentLoadState

    /** The read failed; [error] carries the C-04 bucket and the retry affordance text. */
    data class Failed(val error: SubagentLoadError) : SubagentLoadState
}

/** One failed subagent read, classified for the UI. Never converted into an empty Ready. */
data class SubagentLoadError(
    val category: VadeErrorCategory,
    val code: String?,
    val detail: String,
) {
    /** 分类文案 + code + 详情 — one line, always carries the category word. */
    val label: String
        get() = if (code.isNullOrBlank()) "${category.label}：$detail" else "${category.label}（$code）：$detail"

    /** What the retry button promises for this bucket. */
    val retryLabel: String
        get() = when (category) {
            VadeErrorCategory.Retryable -> "重试"
            VadeErrorCategory.NeedsReconnect -> "重连后重试"
            VadeErrorCategory.NeedsUserAction -> "修正后重试"
            VadeErrorCategory.Fatal -> "重试（通常无效）"
        }

    /** Why it failed and what the user can do — never a bare stack trace. */
    val hint: String
        get() = when (category) {
            VadeErrorCategory.Retryable ->
                "请求超时或服务繁忙；重试会重新拉取 subagent/list，已显示的运行不会残留。"
            VadeErrorCategory.NeedsReconnect ->
                "连接已断开或会话视图已失效；请恢复连接（重连 / 重新 attach）后再重试。"
            VadeErrorCategory.NeedsUserAction ->
                "参数或权限被拒绝；请按提示修正后再试（同一请求原样重试通常无效）。"
            VadeErrorCategory.Fatal ->
                "客户端与服务端版本或安全状态不一致；更新客户端或重新配对后才能恢复。"
        }
}

internal fun subagentLoadErrorOf(t: Throwable): SubagentLoadError = SubagentLoadError(
    category = loadErrorCategoryOf(t),
    code = loadErrorCodeOf(t),
    detail = t.message ?: t::class.simpleName ?: "unknown error",
)

/** Short state word for the panel header / tests: 加载中 / 已加载 / 加载失败. */
fun subagentStateLabel(state: SubagentLoadState): String = when (state) {
    SubagentLoadState.Loading -> "加载中"
    is SubagentLoadState.Ready -> "已加载"
    is SubagentLoadState.Failed -> "加载失败"
}

/**
 * Drives one `subagent/list` at a time with the same discipline as `UsageLoader`:
 *  - three states, an outcome is always Loading → Ready or Loading → Failed;
 *  - Failed is observable, never laundered into an empty Ready;
 *  - generation guard: a reply/failure from an older scope is dropped before any state
 *    write, so switching 全部会话 ↔ 某会话 fast can never show the wrong slice;
 *  - [retry] re-issues the last scope (no-op before the first [load]);
 *  - [dispose] stops all writes.
 */
class SubagentLoader(
    private val source: SubagentSource,
    private val scope: CoroutineScope,
) {
    /** The latest attempt's state. Starts [SubagentLoadState.Loading]: nothing answered yet. */
    var state: SubagentLoadState by mutableStateOf<SubagentLoadState>(SubagentLoadState.Loading)
        private set

    /** The scope of the current state: `null` = 全部会话 (no request before the first [load]). */
    var sessionId: String? by mutableStateOf<String?>(null)
        private set

    @Volatile
    private var generation = 0L

    @Volatile
    private var disposed = false

    @Volatile
    private var everLoaded = false

    /** (Re)loads [sessionId] (`null` = 跨会话). */
    fun load(sessionId: String?) {
        if (disposed) return
        generation += 1
        val gen = generation
        this.sessionId = sessionId
        everLoaded = true
        state = SubagentLoadState.Loading
        scope.launch {
            val next = try {
                SubagentLoadState.Ready(source.list(sessionId))
            } catch (e: CancellationException) {
                // A timeout IS a CancellationException subclass — rethrowing it here used to
                // leave the panel in Loading forever (no Failed, no retry) on a weak network.
                // Split by the CURRENT job's liveness: our own scope dying → real cancel, no
                // state write; job alive → the cancellation came from the request → a
                // retryable failure with the same classification as any other Throwable.
                currentCoroutineContext().ensureActive()
                SubagentLoadState.Failed(subagentLoadErrorOf(e))
            } catch (t: Throwable) {
                SubagentLoadState.Failed(subagentLoadErrorOf(t))
            }
            if (disposed || gen != generation) return@launch // stale slice: drop silently
            state = next
        }
    }

    /** The Failed card's retry entry: re-issue the last scope (no-op before any load). */
    fun retry() {
        if (!everLoaded) return
        load(sessionId)
    }

    /** Stops all further writes; idempotent. */
    fun dispose() {
        disposed = true
    }
}
