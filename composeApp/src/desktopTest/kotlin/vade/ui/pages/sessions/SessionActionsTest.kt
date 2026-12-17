package vade.ui.pages.sessions

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.*
import kotlinx.coroutines.*
import vade.ui.app.AppNavState
import vade.ui.chat.DraftStore
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.data.dataTestConfig
import vade.ui.data.sessionRow
import vade.ui.ds.theme.VadeTheme
import vade.ui.meta.SessionMenuItem
import vade.ui.pages.real.RealCoreLink
import vade.ui.pages.real.RealSessionsSource
import vade.ui.protocol.*
import vade.ui.protocol.waitUntil as awaitWire

private fun SessionsState.rows(): List<SessionItem> =
    (this as? SessionsState.Loaded)?.groups.orEmpty().flatMap { it.sessions }

/** All state is disposable. No network, pairing store, OS clipboard or real Core. */
@OptIn(ExperimentalTestApi::class)
class SessionActionsTest {
    private class Fixture {
        val factory = FakeTransportFactory()
        val real = RealSessionSource(dataTestConfig(timeoutMs = 12_000), factory)
        val source = RealSessionsSource(RealCoreLink(real))
        val wire get() = factory.transports.last()
        val live get() = source.sessions.value.rows().single()
        val deleted = mutableListOf<String>()

        suspend fun start() {
            real.connect()
            awaitWire { real.state.value == RealSessionState.Connected }
            readLive()
        }

        suspend fun readLive() = coroutineScope {
            val loading = async { source.refresh() }
            reply("session/group.list", """{"groups":[]}""")
            reply("session/list", """{"sessions":[${sessionRow("s", 12345, "中文")}]}""")
            loading.await()
            assertEquals("s", live.id)
            assertEquals(2, wire.record.size)
        }

        suspend fun reply(method: String, result: String): String {
            val frame = wire.awaitSent()
            val (name, params) = requestOf(frame)
            assertEquals(method, name)
            wire.push(responseFrame(idOf(frame), result))
            return params
        }

        fun edit(row: SessionItem = live) = assertNotNull(source.edit(row))
        suspend fun write(
            edit: RealSessionsSource.Edit,
            action: SessionMenuItem,
            title: String = "",
            visible: Boolean = true,
        ): Boolean = source.commit(edit, action, title, { visible }) { deleted += it }
    }

    private fun withFixture(test: suspend Fixture.() -> Unit) = runBlocking {
        val f = Fixture()
        try {
            f.start()
            f.test()
        } finally {
            f.source.retire()
            f.real.disconnect()
        }
    }

    @Test fun timeBucketsSpanActualFoldersWithoutBreakingOrder() {
        val now = 1_700_000_000_000L
        fun row(id: String, days: Int, pinned: Boolean = false) = SessionItem(
            id, id, pinned = pinned, updatedAt = now - days * 86_400_000L)
        val a = SessionGroup("a", "甲", sessions = listOf(row("1", 4), row("2", 9, true), row("3", 1)))
        val b = SessionGroup("b", "乙", sessions = listOf(row("4", 2, true), row("5", 0), row("6", 15)))
        val result = recentGroups(listOf(a, b), now)
        assertEquals(listOf("置顶", "今天", "昨天", "7 天内", "更早"), result.map { it.title })
        assertEquals(listOf("4", "2", "5", "3", "1", "6"), result.flatMap { g -> g.sessions.map { it.id } })
    }

    @Test fun renameIsTrimmedUnicodeBoundedAndNeverOptimistic() = withFixture {
        val edit = edit()
        edit.meta.onMenuItem("s", SessionMenuItem.Rename)
        val title = "🌊".repeat(200)
        assertFalse(write(edit, SessionMenuItem.Rename, "　"))
        assertFalse(write(edit, SessionMenuItem.Rename, title + "一"))
        assertEquals(2, wire.record.size)
        coroutineScope {
            val saving = async { write(edit, SessionMenuItem.Rename, "  $title ") }
            val frame = wire.awaitSent()
            assertEquals("session/rename" to """{"session_id":"s","title":"$title"}""", requestOf(frame))
            assertEquals("中文", live.title)
            wire.push(responseFrame(idOf(frame), """{"ok":true,"session":${sessionRow("s", 12345, title)}}"""))
            assertTrue(saving.await())
            assertEquals(title, live.title)
            assertEquals(title, source.catalog.value.rows().single().title)
        }
    }

    @Test fun pinUnpinArchiveRestoreMaintainOneFocusedRow() = withFixture {
        coroutineScope {
            for (pin in listOf(true, false)) {
                val request = async { write(edit(), SessionMenuItem.TogglePin) }
                val time = if (pin) "42" else "null"
                assertEquals("""{"session_id":"s","pinned":$pin}""",
                    reply("session/pin", """{"ok":true,"pinned_at":$time}"""))
                assertTrue(request.await())
                assertEquals(pin, live.pinned)
            }
            val read = async { source.loadArchive() }
            reply("session/list", """{"sessions":[]}""")
            read.await()
            for (archive in listOf(true, false)) {
                val current = source.catalog.value.rows().single()
                val request = async { write(edit(current), SessionMenuItem.ToggleArchive) }
                val time = if (archive) "42" else "null"
                assertEquals("""{"session_id":"s","archived":$archive}""",
                    reply("session/archive", """{"ok":true,"archived_at":$time}"""))
                assertTrue(request.await())
                assertEquals(archive, source.sessions.value.rows().isEmpty())
                assertEquals(!archive, source.archive.value.rows().isEmpty())
                assertEquals("s", source.catalog.value.rows().single().id)
                assertFalse(source.catalog.value.rows().single().closed)
            }
            assertTrue(wire.record.none { requestOf(it).first in setOf("session/close", "ui/attach") })
        }
    }

    @Test fun separateArchivePaginationCanFailAndRetryWithoutDroppingLiveOrPublishingPartial() = withFixture {
        val old = sessionRow("old", 5, archived = true)
        val older = sessionRow("older", 2, archived = true)
        coroutineScope {
            val first = async { source.loadArchive() }
            reply("session/list", """{"sessions":[$old],"next_cursor":0}""")
            first.await()
            assertIs<SessionsState.Failed>(source.archive.value)
            assertEquals("s", live.id)
            val retry = async { source.loadArchive() }
            assertEquals("""{"limit":50,"cursor":0,"archived":true}""",
                reply("session/list", """{"sessions":[$old],"next_cursor":1}"""))
            assertTrue(source.archive.value.rows().isEmpty())
            assertEquals("""{"limit":50,"cursor":1,"archived":true}""",
                reply("session/list", """{"sessions":[$older],"next_cursor":null}"""))
            retry.await()
            assertEquals(listOf("old", "older"), source.archive.value.rows().map { it.id })
            assertEquals("s", live.id)
            assertEquals(3, source.catalog.value.rows().size)
            val failedRead = async { source.loadArchive() }
            val frame = wire.awaitSent()
            wire.push(errorFrame(idOf(frame), VadeErrorCodes.TIMEOUT, "private diagnostic"))
            failedRead.await()
            assertEquals(2, source.archive.value.rows().size)
            assertFalse(assertNotNull(source.archiveWarning).contains("private"))
        }
    }

    @Test fun confirmationIsSingleUseAndBoundToOriginalFocus() = withFixture {
        val edit = edit()
        source.markLocal(live, edit.owner)
        assertFalse(write(edit, SessionMenuItem.Delete))
        edit.meta.requestDelete("s")
        edit.meta.cancelDelete()
        assertFalse(write(edit, SessionMenuItem.Delete))
        edit.meta.requestDelete("s")
        assertFalse(write(edit, SessionMenuItem.Delete, visible = false))
        assertEquals(2, wire.record.size)
        coroutineScope {
            val deleting = async { write(edit, SessionMenuItem.Delete) }
            val frame = wire.awaitSent()
            assertEquals("session/delete" to """{"session_id":"s"}""", requestOf(frame))
            assertFalse(write(edit, SessionMenuItem.Delete))
            assertEquals("s", live.id)
            assertTrue(deleted.isEmpty())
            wire.push(responseFrame(idOf(frame), """{"ok":true}"""))
            assertTrue(deleting.await())
            assertIs<SessionsState.Empty>(source.sessions.value)
            assertIs<SessionsState.Empty>(source.catalog.value)
            assertEquals(listOf("s"), deleted)
            assertTrue(source.localUnread.isEmpty())
            assertEquals(3, wire.record.size)
        }
    }

    @Test fun serverDenialKeepsTitleDraftAndSelectionAndStopsFurtherWrites() = withFixture {
        val nav = AppNavState().apply { openSession("s") }
        val drafts = DraftStore().also { it.save("s", "请保留") }
        val edit = edit()
        edit.meta.requestDelete("s")
        coroutineScope {
            val deleting = async {
                source.commit(edit, SessionMenuItem.Delete, stillVisible = { true }) {
                    nav.forgetDeleted(it)
                    drafts.forgetDeletedSession(it)
                }
            }
            val frame = wire.awaitSent()
            wire.push(errorFrame(idOf(frame), VadeErrorCodes.READ_ONLY_SESSION, "private credential", """{"reason":"read_only"}"""))
            assertFalse(deleting.await())
        }
        assertTrue(assertNotNull(edit.error).contains("只读"))
        assertFalse(edit.error.orEmpty().contains("private"))
        assertEquals("中文", live.title)
        assertEquals("s", nav.selectedItemId)
        assertEquals("请保留", drafts.load("s"))
        assertFalse(write(this.edit(), SessionMenuItem.TogglePin))
        assertEquals(3, wire.record.size)
    }

    @Test fun staleSelectionOrNewPendingDataDuringSendContentionNeverDeletes() = withFixture {
        val client = assertNotNull(real.client)
        for (changeSelection in listOf(true, false)) {
            val held = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var visible = true
            var pending = false
            val edit = edit()
            edit.meta.requestDelete("s")
            wire.beforeSend = { frame ->
                if (requestOf(frame).first == "session/pin") {
                    held.complete(Unit)
                    release.await()
                }
            }
            try {
                withTimeout(5000) {
                    val count = wire.record.size
                    val prior = async { client.sessionPin(SessionPinParams("other", true), edit.owner) }
                    held.await()
                    val deleting = async(start = CoroutineStart.UNDISPATCHED) {
                        source.commit(edit, SessionMenuItem.Delete, stillVisible = { visible && !pending }) {
                            deleted += it
                        }
                    }
                    assertTrue(edit.busy)
                    assertFalse(deleting.isCompleted)
                    // The confirmation already passed the initial guard. The actual
                    // socket handoff has not happened while the previous send holds its lock.
                    if (changeSelection) visible = false else pending = true
                    release.complete(Unit)
                    reply("session/pin", """{"ok":true,"pinned_at":42}""")
                    prior.await()
                    assertFalse(deleting.await())
                    assertEquals(count + 1, wire.record.size)
                    assertEquals("s", live.id)
                    assertTrue(deleted.isEmpty())
                    assertNotNull(edit.error)
                    assertFalse(edit.owner.readOnly.value)
                    assertFalse(write(edit, SessionMenuItem.Delete))
                }
            } finally {
                release.complete(Unit)
                wire.beforeSend = null
            }
        }
    }

    @Test fun genericDenialDoesNotLatchAndExplicitReadOnlyIsOwnedByOneGeneration() = withFixture {
        val old = edit().owner
        coroutineScope {
            val denied = async { write(edit(), SessionMenuItem.TogglePin) }
            val first = wire.awaitSent()
            assertEquals("session/pin", requestOf(first).first)
            wire.push(errorFrame(idOf(first), VadeErrorCodes.PERMISSION_DENIED, "one action denied"))
            assertFalse(denied.await())
            assertFalse(old.readOnly.value)
            assertFalse(live.pinned)
            val closed = async { write(edit(), SessionMenuItem.TogglePin) }
            val second = wire.awaitSent()
            wire.push(errorFrame(idOf(second), VadeErrorCodes.READ_ONLY_SESSION, "one transcript denied",
                """{"reason":"session_closed"}"""))
            assertFalse(closed.await())
            assertFalse(old.readOnly.value)
            val readonly = async { write(edit(), SessionMenuItem.TogglePin) }
            val third = wire.awaitSent()
            wire.push(errorFrame(idOf(third), VadeErrorCodes.READ_ONLY_SESSION, "connection denied",
                """{"reason":"read_only"}"""))
            assertFalse(readonly.await())
            assertTrue(old.readOnly.value)
            assertFalse(write(edit(), SessionMenuItem.TogglePin))
            assertEquals(5, wire.record.size)
        }
        wire.close()
        awaitWire { factory.transports.size == 2 && real.client?.catalogOwner?.value?.let { it !== old } == true }
        val owner = assertNotNull(real.client?.catalogOwner?.value)
        assertFalse(owner.readOnly.value)
        source.connectionChanged(owner)
        readLive()
        coroutineScope {
            val pin = async { write(edit(), SessionMenuItem.TogglePin) }
            reply("session/pin", """{"ok":true,"pinned_at":42}""")
            assertTrue(pin.await())
        }
        assertTrue(live.pinned)
        assertTrue(old.readOnly.value)
        assertFalse(owner.readOnly.value)
    }

    @Test fun reconnectAndLogoutRetireReviewsAndLocalUnread() = withFixture {
        val old = edit()
        source.markLocal(live, old.owner)
        assertEquals(setOf("s"), source.localUnread)
        assertEquals(0, live.unreadCount)
        source.markLocal(live, old.owner)
        assertTrue(source.localUnread.isEmpty())
        source.markLocal(live, old.owner)
        old.meta.requestDelete("s")
        wire.close()
        awaitWire { factory.transports.size == 2 && real.client?.catalogOwner?.value?.let { it !== old.owner } == true }
        source.connectionChanged(real.client?.catalogOwner?.value)
        assertTrue(source.localUnread.isEmpty())
        assertFalse(write(old, SessionMenuItem.Delete))
        assertFailsWith<VadeException> { real.client!!.sessionDelete(SessionDeleteParams("s"), old.owner) }
        assertTrue(wire.record.isEmpty())
        source.retire()
        assertIs<SessionsState.Unpaired>(source.sessions.value)
        assertIs<SessionsState.Unpaired>(source.catalog.value)
        assertIs<SessionsState.Unpaired>(source.archive.value)
        assertFalse(write(old, SessionMenuItem.Delete))
        assertTrue(wire.record.isEmpty())
    }

    @Test fun rowButtonDeleteCancelThenServerDenialIsVisibleAndCannotBeRepeated() = withFixture {
        val client = assertNotNull(real.client)
        val owner = assertNotNull(client.catalogOwner.value)
        runComposeUiTest {
            setContent {
                val denied = owner.readOnly.collectAsState()
                val controls = androidx.compose.runtime.remember { SessionControls(source, owner, denied) { true } }
                VadeTheme(darkTheme = false) {
                    CompositionLocalProvider(LocalSessionControls provides controls) {
                        SessionsPage(source, showHeader = false, autoRefresh = false)
                        SessionActionPopup(controls, hasPending = { false }, onDeleted = { error("unexpected deletion") })
                    }
                }
            }
            fun click(text: String) = onNode(hasText(text) and hasClickAction() and isEnabled()).performClick()
            fun open() = onNodeWithContentDescription("会话操作：中文").performClick()
            open()
            click("删除会话")
            click("取消")
            assertEquals(2, wire.record.size)
            open()
            click("删除会话")
            click("确认永久删除")
            waitUntil(timeoutMillis = 5_000) { wire.record.size == 3 }
            val frame = wire.record.last()
            assertEquals("session/delete", requestOf(frame).first)
            wire.push(errorFrame(idOf(frame), VadeErrorCodes.READ_ONLY_SESSION, "private detail", """{"reason":"read_only"}"""))
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("当前连接只读，不能编辑会话。").fetchSemanticsNodes().isNotEmpty()
            }
            click("关闭")
            open()
            onNodeWithText("删除会话").assertDoesNotExist()
            onNodeWithText("重命名").assertDoesNotExist()
            click("标为未读（本次连接）")
            assertEquals(3, wire.record.size)
        }
    }
}
