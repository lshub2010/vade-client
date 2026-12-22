package vade.ui.pages.activity

import kotlin.test.*
import kotlinx.coroutines.*
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.data.dataTestConfig
import vade.ui.data.json
import vade.ui.pages.real.RealActivitySource
import vade.ui.pages.real.RealCoreLink
import vade.ui.protocol.*

/** Real protocol and connection ownership, deterministic in-memory server frames; no calls to external services. */
class ActivityAccessTest {
    @Test fun elapsedTicksWithoutRpcsAndCannotOverflowOrReverse() {
        assertEquals(5_100L, addElapsed(4_000L, 1_100L))
        assertEquals(4_000L, addElapsed(4_000L, -1L))
        assertEquals(Long.MAX_VALUE, addElapsed(Long.MAX_VALUE - 1, 1_200))
    }

    @Test fun previewBoundsCountScalarValuesRatherThanSurrogates() {
        assertTrue(vade.ui.pages.real.validRunPreview("🚅".repeat(500)))
        assertFalse(vade.ui.pages.real.validRunPreview("a".repeat(501)))
        assertFalse(vade.ui.pages.real.validRunPreview("\uD800"))
        assertFalse(vade.ui.pages.real.validRunPreview("\uDC00"))
    }

    private class Fixture {
        val factory = FakeTransportFactory()
        val session = RealSessionSource(dataTestConfig(timeoutMs = 4_000), factory)
        val source = RealActivitySource(RealCoreLink(session))
        lateinit var tab: Job
        lateinit var wire: FakeTransport
        fun frames(method: String) = wire.record.filter { requestOf(it).first == method }
        suspend fun frame(method: String, index: Int = 0): String {
            waitUntil { frames(method).size > index }
            return frames(method)[index]
        }
        fun answer(request: String, body: String) = wire.push(responseFrame(idOf(request), body))
        fun entry() = (source.activities.value as? ActivityState.Loaded)?.entries?.singleOrNull()
        suspend fun show(scope: CoroutineScope, available: Boolean = true, child: Boolean = false): ActivityEntry {
            session.connect()
            waitUntil { session.state.value == RealSessionState.Connected }
            wire = factory.transports.last()
            val index = frames("task/list").size
            tab = scope.launch { source.whileVisible() }
            val request = frame("task/list", index)
            val kind = if (child) "subagent" else "job"
            answer(request, """{"tasks":[{"task_id":"t1","kind":"$kind","session_id":"parent",
                "child_session_id":"child","state":"running","name":"local","pct":41,"log_available":$available}]}""")
            waitUntil { entry() != null }
            return assertNotNull(entry())
        }
        suspend fun close() {
            if (::tab.isInitialized) tab.cancelAndJoin()
            session.disconnect()
        }
    }

    @Test fun messageIsBoundToTheReviewedChildAndNeverRetried() = runBlocking {
        val f = Fixture()
        try {
            val task = f.show(this, child = true)
            assertTrue(task.acceptsMessages)
            assertNull(f.source.sendToChild(task, " "))
            assertNull(f.source.sendToChild(task.copy(childSessionId = "other"), "hello"))
            val pending = async { f.source.sendToChild(task, "hello") }
            val frame = f.frame("subagent/message")
            assertEquals("""{"task_id":"t1","text":"hello"}""", requestOf(frame).second)
            assertNull(f.source.sendToChild(task, "second"))
            f.answer(frame, """{"ok":true,"delivery":"queued","turn_id":"child-turn"}""")
            assertEquals(ChildDelivery.Queued, pending.await())
            f.tab.cancelAndJoin()
            assertNull(f.source.sendToChild(task, "again"))
            assertEquals(1, f.frames("subagent/message").size)
        } finally { f.close() }
    }

    @Test fun leavingTabCancelsActiveFollowAndOldCursorCannotBeReused() = runBlocking {
        val f = Fixture()
        try {
            val entry = f.show(this)
            assertEquals(41, entry.progressPct)
            assertTrue(f.frames("task/log_tail").isEmpty(), "list alone must not open logs")
            val windows = mutableListOf<LogWindow>()
            val read = launch { followActivityTail(f.source, entry, { false }) { windows.add(it) } }
            val first = f.frame("task/log_tail")
            val params = json(requestOf(first).second)
            assertEquals("200", params["lines"].toString())
            assertEquals("65536", params["max_bytes"].toString())
            assertEquals("false", params["follow"].toString())
            f.answer(first, """{"lines":[{"stream":"core","text":"ready"}],"cursor":"one","eof":false}""")
            val pending = f.frame("task/log_tail", 1)
            val follow = json(requestOf(pending).second)
            assertEquals("\"one\"", follow["cursor"].toString())
            assertEquals("true", follow["follow"].toString())
            assertEquals("3000", follow["wait_ms"].toString())
            f.tab.cancelAndJoin()
            withTimeout(1_000) { read.join() }
            assertTrue(read.isCancelled)
            f.answer(pending, """{"lines":[{"text":"stale"}],"cursor":"two","eof":false}""")
            assertIs<ActivityState.Loading>(f.source.activities.value)
            assertNull(f.source.logTail(entry, "one"))
            val fresh = f.show(this)
            assertNotSame(entry.grant, fresh.grant)
            assertNull(f.source.logTail(entry, "one"))
            assertEquals(listOf("[core] ready"), windows.single().rows)
            assertEquals(2, f.frames("task/log_tail").size)
            assertEquals(1, f.factory.connectAttempts.size)
            assertTrue(f.wire.record.none { requestOf(it).first in setOf("task/cancel", "ui/submit", "ui/tool.call") })
        } finally {
            f.close()
        }
    }

    @Test fun differentAuthenticatedSourceCannotReuseAnIdenticalTaskId() = runBlocking {
        val a = Fixture()
        val b = Fixture()
        try {
            val original = a.show(this)
            val other = b.show(this)
            assertEquals(original.id, other.id)
            assertNotSame(original.grant, other.grant)
            assertNull(b.source.logTail(original, "private-cursor"))
            assertNull(a.source.logTail(original.copy(id = "not-listed"), null))
            assertNull(b.source.logTail(other.copy(logAvailable = false), null))
            assertTrue(a.frames("task/log_tail").isEmpty() && b.frames("task/log_tail").isEmpty())
        } finally {
            a.close()
            b.close()
        }
    }

    @Test fun ownershipIsRecheckedAfterDisconnectAndAReusedIdIsNotAGrant() = runBlocking {
        val f = Fixture()
        try {
            val original = f.show(this)
            val read = async { runCatching { f.source.logTail(original, null) }.getOrNull() }
            f.frame("task/log_tail")
            f.session.disconnect()
            assertNull(withTimeout(1_000) { read.await() })
            f.tab.cancelAndJoin()
            val unseen = f.show(this, available = false)
            assertNull(f.source.logTail(original, "stale"))
            assertNull(f.source.logTail(unseen.copy(logAvailable = true), null))
            assertTrue(f.frames("task/log_tail").isEmpty())
        } finally {
            f.close()
        }
    }

    @Test fun lostTailStopsAtEofAndCannotPollFurther() = runBlocking {
        val f = Fixture()
        try {
            val entry = f.show(this)
            val windows = mutableListOf<LogWindow>()
            val reader = async { followActivityTail(f.source, entry, { false }) { windows.add(it) } }
            f.answer(f.frame("task/log_tail"), """{"lines":[{"text":"before"}],"cursor":"old","eof":false}""")
            f.answer(f.frame("task/log_tail", 1), """{"lines":[{"text":"now"}],"lost":true,"eof":true,"truncated":"head","cursor":"new"}""")
            assertTrue(withTimeout(1_000) { reader.await() })
            assertEquals(2, windows.size)
            assertTrue(windows.last().lost && windows.last().clipped && windows.last().eof)
            assertEquals(listOf("[stdout] now"), windows.last().rows)
            assertEquals(2, f.frames("task/log_tail").size)
        } finally {
            f.close()
        }
    }

    @Test fun progressBurstsOnlyInvalidateThenReadFinalAuthoritativeState() = runBlocking {
        val f = Fixture()
        try {
            f.show(this)
            repeat(25) { n ->
                f.wire.push(eventFrame("task.progress", 1L + n,
                    """{"task_id":"t1","pct":$n,"elapsed_ms":100}""", coalesce = true))
            }
            val request = f.frame("task/list", 1)
            f.answer(request, """{"tasks":[{"task_id":"t1","kind":"job","state":"cancelled","started_at":1000,"ended_at":5200}]}""")
            waitUntil { f.entry()?.status == ActivityStatus.Cancelled }
            assertNull(f.entry()?.failureReason)
            assertTrue(assertNotNull(f.entry()).durationLabel.isNotBlank())
            assertEquals(2, f.frames("task/list").size)
            assertTrue(f.frames("task/log_tail").isEmpty())
        } finally {
            f.close()
        }
    }

    @Test fun cancelRequiresOneCurrentReviewAndReadOnlyRefusalStopsFurtherWrites() = runBlocking {
        val f = Fixture()
        try {
            val original = f.show(this)
            assertNull(f.source.reviewCancel(original.copy(id = "not-listed")))
            assertNull(f.source.reviewCancel(original.copy(sessionId = "other")))
            val review = assertNotNull(f.source.reviewCancel(original))
            assertTrue(f.frames("task/cancel").isEmpty())
            val response = async { f.source.cancel(review) }
            val write = f.frame("task/cancel")
            val params = json(requestOf(write).second)
            assertEquals("\"t1\"", params["task_id"].toString())
            assertNull(f.source.cancel(review))
            f.wire.push(errorFrame(idOf(write), "READ_ONLY_SESSION", "no"))
            assertTrue(assertNotNull(response.await()).contains("只读"))
            val list = f.frame("task/list", 1)
            f.answer(list, """{"tasks":[{"task_id":"t1","state":"running","name":"local"}]}""")
            waitUntil { f.entry()?.cancellable == false }
            assertNull(f.source.reviewCancel(original))
            assertEquals(1, f.frames("task/cancel").size)
        } finally { f.close() }
    }

    @Test fun aStaleOrOtherOwnerReviewCannotReachAnotherTasksSocket() = runBlocking {
        val first = Fixture()
        val other = Fixture()
        try {
            val row = first.show(this)
            val request = assertNotNull(first.source.reviewCancel(row))
            other.show(this)
            assertNull(other.source.cancel(request))
            first.tab.cancelAndJoin()
            first.show(this)
            assertNull(first.source.cancel(request))
            assertTrue(first.frames("task/cancel").isEmpty())
            assertTrue(other.frames("task/cancel").isEmpty())
        } finally { first.close(); other.close() }
    }

    @Test fun forcedCancellationDoesNotClaimExecutionStoppedOrResend() = runBlocking {
        val f = Fixture()
        try {
            val request = assertNotNull(f.source.reviewCancel(f.show(this)))
            val response = async { f.source.cancel(request) }
            f.answer(f.frame("task/cancel"), """{"ok":true,"state":"cancelled","forced":true}""")
            assertTrue(assertNotNull(response.await()).contains("无法确认执行端已停止"))
            f.answer(f.frame("task/list", 1), """{"tasks":[{"task_id":"t1","state":"cancelled"}]}""")
            waitUntil { f.entry()?.status == ActivityStatus.Cancelled }
            assertNull(f.source.cancel(request))
            assertEquals(1, f.frames("task/cancel").size)
        } finally { f.close() }
    }

    @Test fun independentRunsUseOpaqueCursorsAndFetchPreviewOnlyOnDemand() = runBlocking {
        val f = Fixture()
        try {
            f.show(this)
            f.tab.cancelAndJoin()
            f.tab = launch { f.source.whileVisible(ActivityView.RUNS) }
            val first = f.frame("subagent/list")
            val request = json(requestOf(first).second)
            assertEquals("50", request["limit"].toString())
            assertNull(request["cursor"])
            val id = "run_" + "a".repeat(32)
            val agent = """{"run_id":"$id","parent_session_id":"parent","child_session_id":"child",
                "state":"completed","label":"local","created_at":12,"duration_ms":200,"result_preview":"short"}"""
            f.answer(first, """{"runs":[$agent],"next_cursor":"opaque+/="}""")
            fun current() = f.source.activities.value as? ActivityState.Loaded
            waitUntil { current()?.runs?.size == 1 }
            val row = current()!!.runs.single()
            assertNull(row.run.resultPreview)
            assertTrue(f.frames("subagent/get").isEmpty())
            val inspect = async { f.source.inspect(row) }
            val get = f.frame("subagent/get")
            assertEquals("\"$id\"", json(requestOf(get).second)["run_id"].toString())
            f.answer(get, agent)
            assertEquals("short", inspect.await()?.resultPreview)
            val wrong = async { f.source.inspect(row) }
            f.answer(f.frame("subagent/get", 1), agent.replace("\"child\"", "\"other\""))
            assertNull(wrong.await())
            val move = launch { f.source.move(row.grant, true) }
            val second = f.frame("subagent/list", 1)
            assertEquals("\"opaque+/=\"", json(requestOf(second).second)["cursor"].toString())
            f.answer(second, """{"runs":[$agent],"next_cursor":"opaque+/="}""")
            move.join()
            val page = assertNotNull(current())
            assertEquals(2, page.page)
            assertFalse(page.hasMore)
            assertNotSame(row.grant, page.grant)
            assertNull(f.source.inspect(row))
            assertTrue(f.frames("task/cancel").isEmpty())
            assertTrue(f.frames("ui/attach").isEmpty())
            assertEquals(2, f.frames("subagent/get").size)
        } finally { f.close() }
    }

    @Test fun recentIsExactlyTheLatestFiftyTerminalStatesNotAllTasks() = runBlocking {
        val f = Fixture()
        try {
            f.show(this)
            f.tab.cancelAndJoin()
            f.tab = launch { f.source.whileVisible(ActivityView.RECENT) }
            val list = f.frame("task/list", 1)
            val params = json(requestOf(list).second)
            assertEquals("50", params["limit"].toString())
            assertEquals("""["completed","failed","cancelled"]""", params["states"].toString())
            assertNull(params["order"])
            f.answer(list, """{"tasks":[{"task_id":"done","state":"completed"}],"next_cursor":"old"}""")
            waitUntil { f.entry()?.id == "done" }
            val page = assertIs<ActivityState.Loaded>(f.source.activities.value)
            assertFalse(page.hasMore)
            assertNull(f.source.reviewCancel(assertNotNull(f.entry())))
            assertTrue(f.source.hideRecent(page))
            assertFalse(f.source.hideRecent(page))
            assertEquals(1, assertIs<ActivityState.Loaded>(f.source.activities.value).hiddenCount)
            assertNull(f.entry())
            assertEquals(2, f.frames("task/list").size)
            val read = launch { f.source.refresh() }
            val rows = """{"tasks":[{"task_id":"new","state":"failed"},{"task_id":"done","state":"completed"}]}"""
            f.answer(f.frame("task/list", 2), rows)
            read.join()
            assertEquals("new", f.entry()?.id)
            assertFalse(f.source.hideRecent(page))
            val second = assertIs<ActivityState.Loaded>(f.source.activities.value)
            val restore = launch { f.source.restoreRecent(second) }
            f.answer(f.frame("task/list", 3), rows)
            restore.join()
            val restored = assertIs<ActivityState.Loaded>(f.source.activities.value)
            assertEquals(listOf("new", "done"), restored.entries.map { it.id })
            assertEquals(0, restored.hiddenCount)
            assertTrue(f.wire.record.all { requestOf(it).first == "task/list" })
        } finally { f.close() }
    }

    @Test fun sessionRunPanelDoesNotReplaceTaskReadsOrShowAnotherParentsRuns() = runBlocking {
        val f = Fixture()
        try {
            val row = f.show(this)
            val local = RealActivitySource(RealCoreLink(f.session), runParent = "parent")
            val panel = launch { local.whileVisible(ActivityView.RUNS) }
            try {
                val query = f.frame("subagent/list")
                assertEquals(kotlinx.serialization.json.JsonPrimitive("parent"), json(requestOf(query).second)["session_id"])
                val id = "run_" + "c".repeat(32)
                val foreign = """{"run_id":"$id","parent_session_id":"foreign","state":"completed",
                    "label":"local","created_at":12,"duration_ms":200}"""
                f.answer(query, """{"runs":[$foreign]}""")
                waitUntil { local.activities.value is ActivityState.Failed }
                assertNotNull(f.source.reviewCancel(row))
                assertEquals(1, f.frames("task/list").size)
                assertTrue(f.frames("subagent/get").isEmpty())
                assertTrue(f.frames("ui/attach").isEmpty())
            } finally { panel.cancelAndJoin() }
            assertTrue(f.source.isCurrent(assertNotNull(row.grant)))
        } finally { f.close() }
    }
}
