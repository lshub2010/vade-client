package vade.ui.pages.real

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import vade.ui.meta.MetaEditor
import vade.ui.meta.MetaSession
import vade.ui.meta.SessionMenuItem
import vade.ui.meta.SessionMetaState
import vade.ui.meta.forReal
import vade.ui.protocol.SessionRenameParams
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
 * | `archived_at != null` | `archived` | 同上；按需独立分页 |
 * | `group_id`（`string\|null`） | `groupId` | `null` = 未分组，进兜底桶 |
 * | —— | `isDraft` | 只有 [newSession] 的本地占位行是 `true` |
 *
 * The regular and archived lists never share a visible page. A separate
 * catalogue keeps a detail already in focus alive while switching filters.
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

    private val lock = Mutex()
    private val _archive = MutableStateFlow<SessionsState>(SessionsState.Loading)
    internal val archive = _archive.asStateFlow()
    private val _catalog = MutableStateFlow<SessionsState>(SessionsState.Loading)
    internal val catalog = _catalog.asStateFlow()
    internal enum class View(val label: String) { Recent("最近"), Groups("分组"), Archive("已归档") }
    internal var view by mutableStateOf(View.Recent)
    internal var warning by mutableStateOf<String?>(null)
        private set
    internal var archiveWarning by mutableStateOf<String?>(null)
        private set
    internal var localUnread by mutableStateOf(emptySet<String>())
        private set
    internal var loadedOwner by mutableStateOf<VadeClient.CatalogOwner?>(null)
        private set
    private var archiveLoaded = false
    private var verifiedArchive = emptySet<String>()
    private var ended = false

    /** No user identity or credentials on a row. Never carry a local flag over a reconnect. */
    internal fun connectionChanged(owner: VadeClient.CatalogOwner?) {
        if (owner !== loadedOwner) {
            localUnread = emptySet()
            verifiedArchive = emptySet()
            loadedOwner = null
        }
    }

    internal fun retire() {
        ended = true
        connectionChanged(null)
        rows = emptyList()
        records = emptyList()
        _state.value = SessionsState.Unpaired(true)
        _archive.value = _state.value
        _catalog.value = _state.value
    }

    private fun current(owner: VadeClient.CatalogOwner): Boolean =
        !ended && link.real.client?.ownsCatalog(owner) == true

    internal fun currentRow(row: SessionItem, owner: VadeClient.CatalogOwner): Boolean =
        owner === loadedOwner && current(owner) && !row.isDraft &&
            (!row.archived || row.id in verifiedArchive) && rows.singleOrNull { it.id == row.id } == row

    internal fun markLocal(row: SessionItem, owner: VadeClient.CatalogOwner) {
        if (!currentRow(row, owner)) return
        localUnread = if (row.id in localUnread) localUnread - row.id else localUnread + row.id
    }

    private fun owner(client: VadeClient): VadeClient.CatalogOwner =
        client.catalogOwner.value?.takeIf(::current)
            ?: throw VadeException(VadeErrorCodes.ORIGIN_MISMATCH, "会话连接已更换。")

    override suspend fun refresh() = refreshLive()

    internal suspend fun refreshLive(ifMissing: Boolean = false): Unit = lock.withLock {
        if (ended || (ifMissing && loadedOwner?.let(::current) == true)) return@withLock
        if (_state.value !is SessionsState.Loaded) _state.value = SessionsState.Loading
        try {
            read(link.client())
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            if (ended) return@withLock
            if (_state.value is SessionsState.Loaded) {
                warning = "刷新失败，仍显示上次读取的会话。"
            } else {
                _state.value = sessionsFailureOf(t)
                if (rows.isEmpty()) _catalog.value = _state.value
            }
        }
    }

    internal suspend fun loadArchive(): Unit = lock.withLock {
        if (ended) return@withLock
        if (!archiveLoaded) _archive.value = SessionsState.Loading
        try {
            val client = link.client()
            val token = owner(client)
            if (loadedOwner !== token) read(client)
            val page = readRows(client, token, archived = true, now = epochNowMs())
            if (!current(token)) return@withLock
            val returned = page.mapTo(mutableSetOf()) { it.id }
            rows = rows.filter { !it.archived && it.id !in returned } + page
            verifiedArchive = returned
            archiveLoaded = true
            archiveWarning = null
            publish()
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            if (ended) return@withLock
            if (archiveLoaded) archiveWarning = "归档刷新失败，仍显示上次读取的会话。"
            else _archive.value = sessionsFailureOf(t)
        }
    }

    /** One reviewed row on one connection. Never pass RPC text through to the UI. */
    internal class Edit(
        val row: SessionItem,
        val owner: VadeClient.CatalogOwner,
        client: VadeClient,
    ) {
        var mayWrite: (() -> Boolean)? = null
        private val session = MetaSession(row.id, row.title, row.preview, row.updatedLabel, row.pinned, row.archived, row.groupId)
        val meta = SessionMetaState.forReal(client, row.id, listOf(session), owner = owner,
            mayWrite = { mayWrite?.invoke() == true })
        var consumed = false
        var error by mutableStateOf<String?>(null)
        var busy by mutableStateOf(false)
    }

    internal fun edit(row: SessionItem): Edit? {
        val token = loadedOwner ?: return null
        val client = link.real.client ?: return null
        if (!currentRow(row, token)) return null
        return Edit(row, token, client)
    }

    /** The editor may be optimistic in private; the list and detail publish only a verified success. */
    internal suspend fun commit(
        edit: Edit,
        action: SessionMenuItem,
        title: String = "",
        stillVisible: () -> Boolean,
        onDeleted: (String) -> Unit,
    ): Boolean {
        val row = edit.row
        if (edit.consumed || !currentRow(row, edit.owner) || edit.owner.readOnly.value || !stillVisible()) return false
        val meta = edit.meta
        when (action) {
            SessionMenuItem.Delete -> if (meta.editor !is MetaEditor.ConfirmDeleteSession) return false
            SessionMenuItem.Rename -> if (meta.editor !is MetaEditor.RenameSession || !SessionRenameParams.validTitle(title)) return false
            SessionMenuItem.TogglePin, SessionMenuItem.ToggleArchive -> if (meta.editor != null) return false
            else -> return false
        }
        if (!lock.tryLock()) {
            edit.error = "列表正在刷新，请稍后再试。"
            return false
        }
        edit.consumed = true
        edit.busy = true
        edit.mayWrite = { currentRow(row, edit.owner) && stillVisible() }
        try {
            when (action) {
                SessionMenuItem.Delete -> meta.confirmDelete()
                SessionMenuItem.Rename -> meta.commitRename(title.trim())
                else -> meta.onMenuItem(row.id, action)
            }
            if (!current(edit.owner)) return false
            val failure = meta.actionError
            if (failure != null) {
                edit.error = when (failure.code) {
                    VadeErrorCodes.READ_ONLY_SESSION -> "当前连接只读，不能编辑会话。"
                    VadeErrorCodes.PERMISSION_DENIED -> "没有编辑会话的权限。"
                    VadeErrorCodes.NOT_FOUND -> "找不到这条会话，请刷新。"
                    VadeErrorCodes.ORIGIN_MISMATCH -> "会话已变更，或有待处理内容。请关闭后重新确认。"
                    VadeErrorCodes.INVALID_ARGUMENT -> "操作被拒绝，请检查名称或等待正在运行的任务结束。"
                    else -> "未能确认操作结果，请先刷新核对。"
                }
                return false
            }
            when (action) {
                SessionMenuItem.Delete -> {
                    rows = rows.filterNot { it.id == row.id }
                    localUnread = localUnread - row.id
                    verifiedArchive = verifiedArchive - row.id
                    publish()
                    onDeleted(row.id)
                }
                SessionMenuItem.Rename -> applyRow(row.id) { it.copy(title = title.trim()) }
                SessionMenuItem.TogglePin -> applyRow(row.id) { it.copy(pinned = !row.pinned) }
                SessionMenuItem.ToggleArchive -> {
                    verifiedArchive = if (row.archived) verifiedArchive - row.id else verifiedArchive + row.id
                    applyRow(row.id) { it.copy(archived = !row.archived) }
                }
                else -> return false
            }
            return true
        } finally {
            edit.mayWrite = null
            edit.busy = false
            lock.unlock()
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
    internal suspend fun createAndResolve(workspaceOrigin: Boolean = false): String? = lock.withLock {
        if (ended) return@withLock null
        try {
            val client = link.client()
            val token = owner(client)
            if (token.readOnly.value) return@withLock null
            val id = link.real.createSession(workspaceOrigin)
            if (!current(token)) return@withLock null
            view = View.Recent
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
            refreshQuietly(client)
            if (!current(token)) return@withLock null
            // A just-attached empty session can be absent from a lagging lightweight list.
            // Keep the authoritative attach id locally without claiming a fabricated row.
            if (created != null && rows.none { it.id == id }) {
                rows = rows + created
                publish()
            }
            created?.id
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            if (!ended) warning = if ((t as? VadeException)?.code == VadeErrorCodes.READ_ONLY_SESSION)
                "当前连接只读，不能新建会话。" else "未能确认新建结果，请刷新核对。"
            null
        }
    }

    // ------------------------------------------------------------------ SessionGroupActions

    private suspend fun groupWrite(block: suspend (VadeClient, VadeClient.CatalogOwner) -> Unit) {
        val token = checkNotNull(loadedOwner) { "请重新读取分组。" }
        lock.withLock {
            val client = checkNotNull(link.real.client?.takeIf { current(token) }) { "请重新连接。" }
            block(client, token)
        }
    }

    /** `session/group.assign`；[groupId] 为 `null` = 移出分组（线上是显式 JSON null）。 */
    override suspend fun moveSession(sessionId: String, groupId: String?) = groupWrite { client, token ->
        val result = client.sessionGroupAssign(
            SessionGroupAssignParams(
                sessionId = sessionId,
                groupId = groupId?.let { Optional.of(it) } ?: Optional.Null,
            ), token,
        )
        if (!current(token)) return@groupWrite
        // 写动作后立即更新：用 core 回显的 membership（不是我们发出去的那个值）。
        applyRow(sessionId) { it.copy(groupId = result.groupId) }
    }

    /** `session/group.update(name=…)`。 */
    override suspend fun renameGroup(groupId: String, title: String) = groupWrite { client, token ->
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return@groupWrite
        val result = client.sessionGroupUpdate(
            SessionGroupUpdateParams(groupId = groupId, name = trimmed), token,
        )
        if (!current(token)) return@groupWrite
        applyGroup(result.group)
    }

    /** `session/group.update(icon=…)`；`null` = 清除图标（`Optional.Null`，不是省略）。 */
    override suspend fun setGroupIcon(groupId: String, iconName: String?) = groupWrite { client, token ->
        val result = client.sessionGroupUpdate(
            SessionGroupUpdateParams(
                groupId = groupId,
                icon = iconName?.let { Optional.of(it) } ?: Optional.Null,
            ), token,
        )
        if (!current(token)) return@groupWrite
        applyGroup(result.group)
    }

    /** `session/group.update(color=…)`；`null` = 清除强调色。 */
    override suspend fun setGroupColor(groupId: String, colorHex: String?) = groupWrite { client, token ->
        val result = client.sessionGroupUpdate(
            SessionGroupUpdateParams(
                groupId = groupId,
                color = colorHex?.let { Optional.of(it) } ?: Optional.Null,
            ), token,
        )
        if (!current(token)) return@groupWrite
        applyGroup(result.group)
    }

    /**
     * `session/group.delete` —— **只删组不删会话**：core 在同一个事务里把成员移回未分组
     * （回包 `unassigned` 是条数）。本地同样把 `groupId` 置 `null`，行一条不少。
     */
    override suspend fun deleteGroup(groupId: String) = groupWrite { client, token ->
        val result = client.sessionGroupDelete(SessionGroupDeleteParams(groupId = groupId), token)
        check(result.ok && current(token)) { "请刷新分组核对结果。" }
        records = records.filterNot { it.id == groupId }
        rows = rows.map { row -> if (row.groupId == groupId) row.copy(groupId = null) else row }
        publish()
    }

    // ------------------------------------------------------------------ 读

    /** Refresh live sessions only. Archive and full-text search opt into a second paged read. */
    private suspend fun read(client: VadeClient) {
        val token = owner(client)
        val now = epochNowMs()
        val loadedRecords = client.sessionGroupList(SessionGroupListParams()).groups.map { entry ->
            GroupRecord(
                id = entry.group.groupId,
                title = entry.group.name,
                iconName = entry.group.icon,
                colorHex = entry.group.color,
            )
        }
        val live = readRows(client, token, archived = false, now = now)
        if (!current(token)) return
        connectionChanged(token)
        loadedOwner = token
        val returned = live.mapTo(mutableSetOf()) { it.id }
        verifiedArchive = verifiedArchive - returned
        rows = live + rows.filter { it.archived && it.id !in returned }
        records = loadedRecords
        warning = null
        publish()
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
        token: VadeClient.CatalogOwner,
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
            if (!current(token)) throw VadeException(VadeErrorCodes.ORIGIN_MISMATCH, "会话连接已更换。")
            if (page.sessions.size > SESSION_LIST_PAGE_LIMIT || page.sessions.any { (it.archivedAt != null) != archived })
                throw VadeException(VadeErrorCodes.PROTOCOL_MISMATCH, "会话筛选结果无效。")
            out += page.sessions.mapNotNull { it.toItem(now) }
            val next = page.nextCursor ?: break
            if (next <= cursor) throw VadeException(VadeErrorCodes.PROTOCOL_MISMATCH, "会话分页重复。")
            cursor = next
            pages += 1
            if (pages >= SESSION_LIST_MAX_PAGES) {
                throw VadeException(
                    VadeErrorCodes.PROTOCOL_MISMATCH,
                    "session/list pagination did not terminate (archived=$archived)",
                )
            }
        }
        return out.distinctBy { it.id }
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
            closed = state == "closed" || link.real.client?.closedSessions?.value?.contains(sessionId) == true,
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
    /** A live close updates the visible list in place, without another attach or scroll reset. */
    internal fun observeClosed(ids: Set<String>) {
        if (!rows.any { !it.closed && it.id in ids }) return
        rows = rows.map { if (it.id in ids) it.copy(closed = true) else it }
        publish()
    }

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
        if (ended) return
        fun project(items: List<SessionItem>) = if (items.isEmpty()) SessionsState.Empty
            else SessionsState.Loaded(sessionsGroups(records, items))
        // One unfiltered catalogue for focus and search only. Neither visible page
        // depends on a partial result from the other, even when a read fails.
        _catalog.value = project(rows)
        _state.value = project(rows.filterNot { it.archived })
        if (archiveLoaded) _archive.value = project(rows.filter { it.archived })
    }

    private suspend fun refreshQuietly(client: VadeClient) {
        try {
            read(client)
        } catch (t: Throwable) {
            t.rethrowIfCancelled()
            warning = "新会话已创建，列表刷新失败。"
        }
    }

    private companion object {
        /** core 的 `title` 为 null 时的行标题（与旧投影 `sessionRowToSummary` 同一句）。 */
        const val UNTITLED_SESSION: String = "（无标题）"

        /** 本地占位行的标题；随后的 best-effort 重读会被 core 的真标题替换。 */
        const val NEW_SESSION_TITLE: String = "新会话"
    }
}
