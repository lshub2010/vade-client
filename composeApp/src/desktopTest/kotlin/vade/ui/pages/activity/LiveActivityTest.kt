package vade.ui.pages.activity

import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import vade.ui.app.EntryEndpoint
import vade.ui.app.WorkspaceNotices
import vade.ui.protocol.TaskFinished
import vade.ui.data.*
import vade.ui.pages.real.RealActivitySource
import vade.ui.pages.real.RealCoreLink
import vade.ui.protocol.VadeClientConfig
import vade.ui.subagent.SubagentState

/** Paired JVM client against isolated Core. No cloud model or actual process is started. */
class LiveActivityTest {
    @org.junit.Test(timeout = 90_000)
    fun realTaskCancelAndIndependentRunDetailsStayOnTheirOwnRoutes() {
        val python = System.getenv("VADE_TEST_PYTHON")
        val root = System.getenv("VADE_TEST_ROOT")
        assumeTrue("Set VADE_TEST_PYTHON and VADE_TEST_ROOT for isolated Core", python != null && root != null)
        val server = ProcessBuilder(python, "-B", "../tools/live-client-fixture.py", root, "--activity")
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            runBlocking {
                val pipe = server.inputStream.bufferedReader()
                val port = pipe.lineSequence().first { it.startsWith("READY ") }.substringAfter(" ").toInt()
                val address = EntryEndpoint("127.0.0.1", port, tls = false)
                val pairing = assertIs<PairingAttempt.Connected>(firstRunPairingAttempt(address.raw(), pipe.readLine()))
                val session = RealSessionSource(VadeClientConfig(address.host, port), pairing.factory)
                val activity = RealActivitySource(RealCoreLink(session))
                try {
                    withTimeout(45_000) {
                        session.connect()
                        session.state.first { it is RealSessionState.Connected }
                        val parent = session.createSession()
                        val live = launch { activity.whileVisible(ActivityView.TASKS) }
                        activity.activities.first { it is ActivityState.Empty }
                        session.submit(parent, "local fixture")
                        val running = activity.activities.first { it is ActivityState.Loaded && it.entries.size == 1 }
                            as ActivityState.Loaded
                        val task = running.entries.single()
                        assertEquals(parent, task.sessionId)
                        assertEquals(ActivityStatus.Running, task.status)
                        assertTrue(task.cancellable)
                        val tail = assertNotNull(activity.logTail(task, null))
                        assertEquals(200, tail.lines.size)
                        assertEquals("local log 4801", tail.lines.first().text)
                        assertEquals("local log 5000", tail.lines.last().text)
                        assertTrue(tail.lines.sumOf { it.text.encodeToByteArray().size } <= 65_536)
                        live.cancelAndJoin()
                        assertNull(activity.reviewCancel(task))
                        val reopened = launch { activity.whileVisible(ActivityView.TASKS) }
                        val latest = activity.activities.first { it is ActivityState.Loaded } as ActivityState.Loaded
                        val current = latest.entries.single()
                        assertEquals(task.id, current.id)
                        assertEquals(ActivityStatus.Running, current.status)
                        assertNotSame(task.grant, current.grant)
                        val notifications = WorkspaceNotices()
                        val notice = async(start = CoroutineStart.UNDISPATCHED) {
                            val terminal = assertNotNull(session.client).allEvents.first { it is TaskFinished }
                            assertNotNull(notifications.record(terminal))
                            assertNull(notifications.record(terminal))
                        }
                        val cancel = assertNotNull(activity.reviewCancel(current))
                        assertTrue(cancel.question.contains("Local activity"))
                        assertTrue(assertNotNull(activity.cancel(cancel)).contains("已请求取消"))
                        assertNull(activity.cancel(cancel))
                        val terminal = withTimeout(10_000) {
                            activity.activities.first { it is ActivityState.Loaded &&
                                it.entries.singleOrNull()?.status == ActivityStatus.Cancelled }
                        } as ActivityState.Loaded
                        assertNull(activity.reviewCancel(terminal.entries.single()))
                        withTimeout(8_000) { notice.await() }
                        assertEquals(1, notifications.count)
                        assertTrue(notifications.request())
                        assertEquals(task.id, notifications.jump?.id)
                        assertTrue(assertNotNull(notifications.hint(task.id)).forced)
                        notifications.dispose()
                        reopened.cancelAndJoin()
                        assertNull(activity.reviewCancel(current))
                        assertFalse(activity.isCurrent(assertNotNull(task.grant)))

                        val runs = launch { activity.whileVisible(ActivityView.RUNS) }
                        val page = activity.activities.first { it is ActivityState.Loaded && it.view == ActivityView.RUNS }
                            as ActivityState.Loaded
                        assertTrue(page.entries.isEmpty())
                        val run = page.runs.single()
                        assertNotEquals(task.id, run.run.runId)
                        assertNull(run.run.resultPreview)
                        val detail = assertNotNull(activity.inspect(run))
                        assertEquals(SubagentState.COMPLETED, detail.state)
                        assertEquals("Local agent", detail.label)
                        assertEquals(parent, detail.parentSessionId)
                        assertNotNull(detail.childSessionId)
                        assertEquals(7, detail.resultChars)
                        runs.cancelAndJoin()
                        assertNull(activity.inspect(run))
                        val scoped = RealActivitySource(RealCoreLink(session), runParent = parent)
                        val panel = launch { scoped.whileVisible(ActivityView.RUNS) }
                        val only = scoped.activities.first { it is ActivityState.Loaded } as ActivityState.Loaded
                        val visible = only.runs.single()
                        assertEquals(run.run.runId, visible.run.runId)
                        assertEquals(parent, visible.run.parentSessionId)
                        assertEquals(detail.childSessionId, assertNotNull(scoped.inspect(visible)).childSessionId)
                        panel.cancelAndJoin()
                        assertNull(scoped.inspect(visible))
                        println("Activity: 200/5000 lines, task retained on reopen, cancellation, terminal and scoped child run")
                    }
                } finally {
                    session.disconnect()
                    try { pairing.factory.revokeSession() } finally { pairing.factory.dispose() }
                }
            }
        } finally {
            server.outputStream.close()
            if (!server.waitFor(10, TimeUnit.SECONDS)) server.destroy()
            check(server.waitFor(5, TimeUnit.SECONDS) && server.exitValue() == 0) { "Activity fixture failed to stop" }
        }
    }
}
