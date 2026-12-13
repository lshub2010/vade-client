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

/** Real protocol and connection ownership, deterministic in-memory server frames; no launches or writes. */
class ActivityAccessTest {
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
        suspend fun show(scope: CoroutineScope, available: Boolean = true): ActivityEntry {
            session.connect()
            waitUntil { session.state.value == RealSessionState.Connected }
            wire = factory.transports.last()
            val index = frames("task/list").size
            tab = scope.launch { source.whileVisible() }
            val request = frame("task/list", index)
            answer(request, """{"tasks":[{"task_id":"t1","kind":"job","state":"running","name":"local","pct":41,"log_available":$available}]}""")
            waitUntil { entry() != null }
            return assertNotNull(entry())
        }
        suspend fun close() {
            if (::tab.isInitialized) tab.cancelAndJoin()
            session.disconnect()
        }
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
}
