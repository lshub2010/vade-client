package vade.ui.pages.real

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import vade.ui.data.SESSION_LIST_MAX_PAGES
import vade.ui.data.SESSION_LIST_PAGE_LIMIT
import vade.ui.data.epochNowMs
import vade.ui.data.relativeLabel
import vade.ui.pages.sessions.GroupRecord
import vade.ui.pages.sessions.SessionGroupActions
import vade.ui.pages.sessions.SessionItem
import vade.ui.pages.sessions.SessionsSource
import vade.ui.pages.sessions.SessionsState
import vade.ui.pages.sessions.sessionsFailureOf
import vade.ui.pages.sessions.sessionsGroups
import vade.ui.protocol.GroupRow
import vade.ui.protocol.Optional
import vade.ui.protocol.SessionGroupAssignParams
import vade.ui.protocol.SessionGroupDeleteParams
import vade.ui.protocol.SessionGroupListParams
import vade.ui.protocol.SessionGroupUpdateParams
import vade.ui.protocol.SessionListParams
import vade.ui.protocol.SessionRow
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException

/**
 * 真 [SessionsSource]：`session/list` + `session/group.list` 投影成页面已经在画的
 * [SessionsState]；分组写动作（[SessionGroupActions]）落到 `session/group.*` 四个动词上。
 *
 * ## core 字段 → 状态字段（逐条，含不做的事）
 *
 * | core（`session/list`，RFC-0010 §5） | 状态（[SessionItem]） | 说明 |
 * |---|---|---|
 * | `session_id` | `id` | 空串行直接丢掉（画不出来，也不编 id） |
 * | `title`（`string\|null`） | `title` | `null`/空白 → 「（无标题）」，与旧投影同一句 |
 * | —— | `preview` | **恒空**：`session/list` 是轻列表，没有正文（正文归 `ui/attach`），不编摘要 |
 * | `updated_at` | `updatedAt` + `updatedLabel` | 标签用全仓唯一一份 [relativeLabel] |
 * | `unread`（`0\|1`） | `unreadCount` | 契约是 0/1，不是「未读数」，原样投影 |
 * | `pinned_at != null` | `pinned` | 契约里置顶是**时间戳在不在**，没有布尔字段 |
 * | `archived_at != null` | `archived` | 同上；归档行单独拉一页（见下） |
 * | `group_id`（`string\|null`） | `groupId` | `null` = 未分组，进兜底桶 |
 * | —— | `isDraft` | 只有 [newSession] 的本地占位行是 `true` |
 *
 * ## 归档行为什么单独拉一页
 *
 * `params.archived` 是**筛选反转**（`true` = 只要归档行），不是「让归档行出现」。页面没有
 * 归档筛选入口，但行上画了一枚归档徽标（`SessionsPage` 的 `ARCHIVED_LABEL`）—— 所以第二遍
 * 带 `archived = true` 拉**一页**（[SESSION_LIST_PAGE_LIMIT] 条）并入同一列表，徽标才有真
 * 对象。只拉一页是刻意的：归档区不是本页的主数据集，为它翻 20 页会拖慢首屏；超出部分
 * 由「归档视图」那一棒（需要自己的筛选与分页）承接。这一条写进报告，不假装拉全了。
 *
 * ## 不产出 [SessionsState.Unpaired]
 *
 * 「没有数据源」这个态在本棒构造不出来的源上不会出现：[RealSources] 只在**确实有一条真
 * 连接**时才被建（`fromEnvironment()` 对夹具 / 未配对返回 `null`，调用方继续用假源）。
 * 运行期凭据失效由 `AUTH_FAILED` / `BIND_UNAUTHORIZED` 走 `sessionsFailureOf` →
 * `Failed(retryable = true)`，横幅说「需要重连」——那正是协议客户端重连循环能修的事。
 * 重新配对入口（`onPair`）属于配对卡那一棒，等它回来再切 `Unpaired(lostRealData = true)`，
 * 现在切过去只会给一个按了没反应的按钮。
 */
class RealSessionsSource internal constructor(
    private val link: RealCoreLink,
) : SessionsSource, SessionGroupActions {

    private val _state = MutableStateFlow<SessionsState>(SessionsState.Loading)
    override val sessions: StateFlow<SessionsState> = _state.asStateFlow()

    /** 真源：页面不画「假数据」横幅。 */
    override val isFake: Boolean get() = false

    /** 最近一次读到的分组记录 / 会话行：写动作在它们上面就地改，然后 [publish]。 */
    private var records: List<GroupRecord> = emptyList()
    private var rows: List<SessionItem> = emptyList()

    override suspend fun refresh() {
        // stale-while-revalidate：屏上已有行时不闪空（与假源 / 旧 loader 同一条口径）。
        if (_state.value !is SessionsState.Loaded) _state.value = SessionsState.Loading
        try {
            _state.value = read()
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            // 失败保留旧行是不可能的：Failed 状态本身不带数据（状态类型不能改），
            // 但**绝不**把失败画成 Empty —— 空与失败是两件事。
            _state.value = sessionsFailureOf(t)
        }
    }

    /**
     * 新建会话：`ui/attach(session_id = null)`（core 铸 id），**立刻**把占位行放进列表，
     * 再用一次列表读把 core 的真标题 / 时间换进来。
     *
     * 三步的理由：
     *  1. 建会话与事件订阅是同一个动作（那次 attach 已为该会话注册 sink）；
     *  2. 不等 refresh —— 第 6 棒踩过的坑是「写完之后界面还是旧的，得再点一次刷新」；
     *  3. 随后的读是 best-effort：失败就保留占位行（`isDraft = true`，界面不谎称它已被
     *     core 收录），绝不能因为一次读失败把刚建好的会话从屏上抹掉。
     */
    override suspend fun newSession() {
        createAndResolve()
    }

    /** Route by the id minted for this request, not by newest title, timestamp or isDraft. */
    internal suspend fun createAndResolve(): String? {
        return try {
            link.client() // 先确保连上：createSession 走的是 ui/attach，需要一条活连接
            val id = link.real.createSession()
            if (id.isNotBlank()) {
                val now = epochNowMs()
                rows = rows.filterNot { it.id == id } + SessionItem(
                    id = id,
                    title = NEW_SESSION_TITLE,
                    preview = "",
                    updatedLabel = relativeLabel(updatedAtMs = now, nowMs = now),
                    updatedAt = now,
                    isDraft = true,
                )
                publish()
            }
            val created = rows.firstOrNull { it.id == id }
            refreshQuietly()
            // A just-attached empty session can be absent from a lagging lightweight list.
            // Keep the authoritative attach id locally without claiming a fabricated row.
            if (created != null && rows.none { it.id == id }) {
                rows = rows + created
                publish()
            }
            created?.id
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            _state.value = sessionsFailureOf(t)
            null
        }
    }

    // ------------------------------------------------------------------ SessionGroupActions

    /** `session/group.assign`；[groupId] 为 `null` = 移出分组（线上是显式 JSON null）。 */
    override suspend fun moveSession(sessionId: String, groupId: String?) {
        val client = link.client()
        val result = client.sessionGroupAssign(
            SessionGroupAssignParams(
                sessionId = sessionId,
                groupId = groupId?.let { Optional.of(it) } ?: Optional.Null,
            ),
        )
        // 写动作后立即更新：用 core 回显的 membership（不是我们发出去的那个值）。
        applyRow(sessionId) { it.copy(groupId = result.groupId) }
    }

    /** `session/group.update(name=…)`。 */
    override suspend fun renameGroup(groupId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return // 名字不能被清空（core 侧也是 INVALID_ARGUMENT）
        val client = link.client()
        val result = client.sessionGroupUpdate(
            SessionGroupUpdateParams(groupId = groupId, name = trimmed),
        )
        applyGroup(result.group)
    }

    /** `session/group.update(icon=…)`；`null` = 清除图标（`Optional.Null`，不是省略）。 */
    override suspend fun setGroupIcon(groupId: String, iconName: String?) {
        val client = link.client()
        val result = client.sessionGroupUpdate(
            SessionGroupUpdateParams(
                groupId = groupId,
                icon = iconName?.let { Optional.of(it) } ?: Optional.Null,
            ),
        )
        applyGroup(result.group)
    }

    /** `session/group.update(color=…)`；`null` = 清除强调色。 */
    override suspend fun setGroupColor(groupId: String, colorHex: String?) {
        val client = link.client()
        val result = client.sessionGroupUpdate(
            SessionGroupUpdateParams(
                groupId = groupId,
                color = colorHex?.let { Optional.of(it) } ?: Optional.Null,
            ),
        )
        applyGroup(result.group)
    }

    /**
     * `session/group.delete` —— **只删组不删会话**：core 在同一个事务里把成员移回未分组
     * （回包 `unassigned` 是条数）。本地同样把 `groupId` 置 `null`，行一条不少。
     */
    override suspend fun deleteGroup(groupId: String) {
        val client = link.client()
        client.sessionGroupDelete(SessionGroupDeleteParams(groupId = groupId))
        records = records.filterNot { it.id == groupId }
        rows = rows.map { row -> if (row.groupId == groupId) row.copy(groupId = null) else row }
        publish()
    }

    // ------------------------------------------------------------------ 读

    /** 一次完整读：分组记录 + 未归档行（分页到到底）+ 归档行（一页）。 */
    private suspend fun read(): SessionsState {
        val client = link.client()
        val now = epochNowMs()
        val loadedRecords = client.sessionGroupList(SessionGroupListParams()).groups.map { entry ->
            GroupRecord(
                id = entry.group.groupId,
                title = entry.group.name,
                iconName = entry.group.icon,
                colorHex = entry.group.color,
            )
        }
        val unarchived = readRows(client, archived = false, now = now)
        val archived = archivedRowsQuietly(client, now)
        records = loadedRecords
        rows = unarchived + archived
        return publishState()
    }

    /**
     * `session/list` 分页到到底（`next_cursor` 缺失或不再前进就停）。
     *
     * 翻页上限复用 `RealSessionSource` 的同一对常量（[SESSION_LIST_PAGE_LIMIT] /
     * [SESSION_LIST_MAX_PAGES]）：不终止的游标必须明确报 `PROTOCOL_MISMATCH`，
     * 不能悄悄截断成「就这么多」。
     */
    private suspend fun readRows(
        client: VadeClient,
        archived: Boolean,
        now: Long,
    ): List<SessionItem> {
        val out = mutableListOf<SessionItem>()
        var cursor = 0
        var pages = 0
        while (true) {
            val page = client.sessionList(
                SessionListParams(
                    limit = SESSION_LIST_PAGE_LIMIT,
                    cursor = cursor,
                    archived = archived,
                ),
            )
            out += page.sessions.mapNotNull { it.toItem(now) }
            val next = page.nextCursor ?: break
            if (next <= cursor) break
            cursor = next
            pages += 1
            if (pages >= SESSION_LIST_MAX_PAGES) {
                throw VadeException(
                    VadeErrorCodes.PROTOCOL_MISMATCH,
                    "session/list pagination did not terminate (archived=$archived)",
                )
            }
        }
        return out
    }

    /**
     * 归档行：只拉一页，且**失败不算整页失败**。
     *
     * 归档区是徽标的补充数据，不是主列表：老 core 若对 `archived = true` 回 NOT_FOUND
     * （未知筛选值），不该让整个会话列表变成一张错误横幅。
     */
    private suspend fun archivedRowsQuietly(
        client: VadeClient,
        now: Long,
    ): List<SessionItem> = try {
        val page = client.sessionList(
            SessionListParams(limit = SESSION_LIST_PAGE_LIMIT, cursor = 0, archived = true),
        )
        page.sessions.mapNotNull { it.toItem(now) }
    } catch (t: Throwable) {
        t.rethrowIfCancelled()
        emptyList()
    }

    /** `SessionRow` → [SessionItem]（`null` = 画不出来的一行，直接丢）。 */
    private fun SessionRow.toItem(nowMs: Long): SessionItem? {
        if (sessionId.isBlank()) return null
        return SessionItem(
            id = sessionId,
            title = title?.takeIf { it.isNotBlank() } ?: UNTITLED_SESSION,
            // 轻列表没有正文：宁可不画摘要那一行，也不编一句话。
            preview = "",
            updatedLabel = relativeLabel(updatedAtMs = updatedAt, nowMs = nowMs),
            updatedAt = updatedAt,
            unreadCount = unread,
            pinned = pinnedAt != null,
            archived = archivedAt != null,
            groupId = groupId,
            isDraft = false,
        )
    }

    // ------------------------------------------------------------------ 状态发布

    /**
     * 写完一行的立即发布：找不到那一行就什么都不做（不凭空插一行）。
     *
     * **不改** `_state` 为 Loading / Failed —— 写动作成功之后屏上必须还是列表，
     * 只是那一行变了。
     */
    private fun applyRow(sessionId: String, transform: (SessionItem) -> SessionItem) {
        val index = rows.indexOfFirst { it.id == sessionId }
        if (index < 0) return
        rows = rows.toMutableList().also { it[index] = transform(it[index]) }
        publish()
    }

    /** 写完一个分组的立即发布：用 core 回显的 `group` 行（不是我们发出去的值）。 */
    private fun applyGroup(group: GroupRow) {
        val index = records.indexOfFirst { it.id == group.groupId }
        if (index < 0) return
        records = records.toMutableList().also {
            it[index] = it[index].copy(
                title = group.name,
                iconName = group.icon,
                colorHex = group.color,
            )
        }
        publish()
    }

    private fun publish() {
        _state.value = publishState()
    }

    /** 缓存 → [SessionsState]：0 行是 [SessionsState.Empty]（读到了、答案就是空）。 */
    private fun publishState(): SessionsState =
        if (rows.isEmpty()) {
            SessionsState.Empty
        } else {
            SessionsState.Loaded(sessionsGroups(records, rows))
        }

    /** 新建之后的 best-effort 重读：失败保留占位行，不把页面打成 Failed。 */
    private suspend fun refreshQuietly() {
        try {
            _state.value = read()
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            // 读失败但写成功了：屏上是那条占位行（isDraft），比一张错误横幅更接近真相。
        }
    }

    private companion object {
        /** core 的 `title` 为 null 时的行标题（与旧投影 `sessionRowToSummary` 同一句）。 */
        const val UNTITLED_SESSION: String = "（无标题）"

        /** 本地占位行的标题；随后的 best-effort 重读会被 core 的真标题替换。 */
        const val NEW_SESSION_TITLE: String = "新会话"
    }
}
