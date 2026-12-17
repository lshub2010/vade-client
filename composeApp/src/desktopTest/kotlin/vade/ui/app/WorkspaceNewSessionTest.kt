package vade.ui.app

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.*
import vade.ui.data.*
import vade.ui.pages.real.RealCoreLink
import vade.ui.pages.real.RealSessionsSource
import vade.ui.pages.sessions.SessionsState
import vade.ui.protocol.*

class WorkspaceNewSessionTest {
    @Test fun attachIdSurvivesTheFirstNonDraftListRefresh() = runBlocking {
        val factory = FakeTransportFactory()
        val real = RealSessionSource(dataTestConfig(), factory)
        try {
            real.connect()
            waitUntil { real.connectionState.value == RealSessionState.Connected }
            val source = RealSessionsSource(RealCoreLink(real))
            val transport = factory.transports.single()
            suspend fun reply(method: String, result: String) {
                val request = transport.awaitSent()
                assertEquals(method, requestOf(request).first)
                transport.push(responseFrame(idOf(request), result))
            }
            val created = async { createSessionForNavigation(source) }
            reply("ui/attach", """{"session_id":"new","from_seq":0,"snapshot":{"from_seq":0,
                "session":{"id":"new"},"messages":[],"turns":[],"queue":{"running":null,"pending":[]},"tasks":[]}}""")
            reply("session/group.list", """{"groups":[]}""")
            val fresh = sessionRow("new", 1_700_000_000_000)
            val other = sessionRow("other", 1_700_000_002_000)
            reply("session/list", """{"sessions":[$other,$fresh],"next_cursor":null}""")
            assertEquals("new", created.await())
            assertEquals(1, transport.record.count { requestOf(it).first == "session/list" },
                "Creation never needs to fetch archived conversations")
            val loaded = assertIs<SessionsState.Loaded>(source.sessions.value)
            val row = loaded.groups.flatMap { it.sessions }.single { it.id == "new" }
            assertFalse(row.isDraft)
            assertEquals(1, transport.record.count { requestOf(it).first == "ui/attach" })
        } finally {
            real.disconnect()
        }
    }
}
