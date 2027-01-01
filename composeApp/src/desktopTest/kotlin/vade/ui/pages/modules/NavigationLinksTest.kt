package vade.ui.pages.modules

import kotlin.test.*
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import vade.ui.data.RealSessionSource
import vade.ui.data.RealSessionState
import vade.ui.data.dataTestConfig
import vade.ui.data.sessionRow
import vade.ui.module.ModulePageKey
import vade.ui.pages.real.RealSources
import vade.ui.pages.sessions.*
import vade.ui.protocol.*

class NavigationLinksTest {
    private val module = UiModuleEntry("com.example.echo", "echo-1", "Echo", "1.0.0", true,
        listOf(UiModulePage("home", "Home", "none", "auto", 1, emptyList(), 0)))
    private val moduleLink = "vade://module/com.example.echo/home"
    private val session = "vade://session/s_1-0"

    @Test fun onlyThreeExactGrammarsAndFourSettingsGroups() {
        assertEquals("s_1-0", assertIs<LinkTarget.Session>(parseNavigationLink(session)).id)
        assertEquals("home", assertIs<LinkTarget.Module>(parseNavigationLink(moduleLink)).page)
        for (tab in listOf("appearance", "models", "devices", "about")) {
            assertEquals(tab, assertIs<LinkTarget.Settings>(parseNavigationLink("vade://settings/$tab")).tab)
        }
        assertIs<LinkTarget.Session>(parseNavigationLink("vade://session/" + "x".repeat(128)))
        assertIs<LinkTarget.Module>(parseNavigationLink("vade://module/a." + "a".repeat(126) + "/" + "b".repeat(32)))
    }

    @Test fun noDecodingCredentialsNestedTargetsUnknownActionsOrAmbiguousRoutes() {
        val invalid = listOf(null, "", " $session", "VADE://session/s", "vade://session/", "vade:/session/x",
            "vade://session/.", "vade://session/../s", "vade://session/a%2Fb", "vade://session/a%00",
            "vade://session/@host", "vade://s@session/s", "vade://session:8080/s", "vade://session/x\\z",
            "vade://session/" + "x".repeat(129), "vade://session/測試", "vade://session/x\n",
            "vade://module/a../home", "vade://module/NO/home", "vade://module/a.b/Index",
            "vade://module/a.b/" + "x".repeat(33), "vade://module/a.b/i/home",
            "vade://module/com.example.echo#1/home", "vade://settings/admin", "vade://settings/about/",
            "vade://settings/approval", "vade://bind?t=untrusted", "vade://pair", "vade://task/x",
            "vade://install/test", "https://example.invalid", "vade://settings/https://example.invalid")
        for (raw in invalid) assertSame(LinkTarget.Invalid, parseNavigationLink(raw))
        for (base in listOf(session, moduleLink, "vade://settings/about")) {
            for (suffix in listOf("?key=unused", "#other", "/", " ", "%2f", "\n", "\u0000", "?")) {
                assertSame(LinkTarget.Invalid, parseNavigationLink(base + suffix))
            }
        }
    }

    @Test fun deliveryIsSingleUseAndCannotMigrateAcrossLogins() {
        val owner = FakeTransportFactory()
        val cold = NavigationRequest.launch(session)
        assertNull(cold.take(null))
        assertNull(cold.take(owner))
        assertNull(NavigationRequest.current(session).take(owner))
        val cancelled = NavigationRequest.launch(moduleLink)
        assertTrue(cancelled.discard())
        assertNull(cancelled.take(owner))
        val live = NavigationRequest.launch(session)
        assertIs<LinkTarget.Session>(live.take(owner))
        assertNull(live.take(owner))
        assertFalse(live.pending)
        assertNull(NavigationRequest.launch(session).take(object : VadeTransportFactory {
            override val isUsable = false
            override suspend fun connect(): VadeTransport = error("must not connect")
        }))
    }

    @Test fun launchFlagsDoNotNormalizeOrPickAmongSeveralTargets() {
        fun take(vararg args: String) = NavigationRequest.desktop(arrayOf(*args))?.take(FakeTransportFactory())
        assertIs<LinkTarget.Module>(take("--module-link=$moduleLink"))
        assertIs<LinkTarget.Session>(take(session))
        assertIs<LinkTarget.Settings>(take("vade://settings/about"))
        assertNull(take("--module-link=$session"))
        assertNull(take("--module-link= $moduleLink"))
        assertNull(take(session, moduleLink))
        assertNull(take(moduleLink, "--module-link=$moduleLink"))
        assertNull(take("--dest=me"))
    }

    @Test fun onlyOneSupportedOnlineOwnerCanResolveEvenWithFilteredSiblings() {
        fun catalog(vararg entries: UiModuleEntry) = UiModulesResult(1, entries.toList())
        val page = module.pages.single()
        val target = assertIs<LinkTarget.Module>(parseNavigationLink(moduleLink))
        val key = ModulePageKey(module.moduleId, module.instanceId, "home")
        assertTrue(catalog(module).isPhoneLinkCurrent(key))
        assertFalse(catalog(module).isPhoneLinkCurrent(key.copy(instanceId = "other")))
        assertEquals(listOf(page), catalog(module).phonePages()[module])
        for (bad in listOf(module.copy(online = false), module.copy(instanceId = "bad#id"),
            module.copy(pages = emptyList()), module.copy(pages = listOf(page, page)),
            module.copy(pages = listOf(page.copy(version = 200))),
            module.copy(pages = listOf(page.copy(entry = "other"))),
            module.copy(pages = listOf(page.copy(requires = listOf("admin")))),
        )) {
            assertNull(catalog(bad).linkRoute(target, true))
            assertNull(catalog(module, bad.copy(instanceId = "other")).linkRoute(target, true))
        }
        val panel = catalog(module.copy(pages = listOf(page.copy(entry = "panel"))))
        assertNull(panel.linkRoute(target, false))
        assertEquals(key, panel.linkRoute(target, true)?.key)
        assertTrue(panel.phonePages().isEmpty())
    }

    @Test fun archivedPlaceholderMissingAndDuplicateRowsCannotTriggerAttachment() {
        val row = SessionItem("s", "S")
        fun rows(vararg items: SessionItem) = SessionsState.Loaded(listOf(
            SessionGroup("group", "Group", sessions = items.toList())))
        assertSame(row, rows(row).visibleLinkSession("s"))
        assertNull(rows(row, row).visibleLinkSession("s"))
        assertNull(rows(row.copy(isDraft = true)).visibleLinkSession("s"))
        assertNull(rows(row.copy(archived = true)).visibleLinkSession("s"))
        assertNull(rows(row).visibleLinkSession("missing"))
        assertNull(SessionsState.Unpaired(false).visibleLinkSession("s"))
        assertNull(SessionsState.Empty.visibleLinkSession("s"))
        assertNull(SessionsState.Loading.visibleLinkSession("s"))
    }

    @Test fun staleOrRepeatedDirectoryRowsAndInvalidPaginationFailClosed() = runBlocking {
        val row = SessionRow("s", 1, 2, "S", null, null, null, null, null, 0, "open")
        val calls = mutableListOf<Int?>()
        assertTrue(listedOnce("s", { true }) {
            calls += it.cursor
            assertEquals(false, it.archived)
            if (it.cursor == 0) SessionListResult(listOf(row.copy(sessionId = "other")), 1)
            else SessionListResult(listOf(row), null)
        })
        assertEquals(listOf<Int?>(0, 1), calls)
        assertFalse(listedOnce("s", { true }) { SessionListResult(listOf(row), 0) })
        assertFalse(listedOnce("s", { true }) { SessionListResult(listOf(row), 2) })
        assertFalse(listedOnce("s", { true }) { SessionListResult(listOf(row, row), null) })
        assertFalse(listedOnce("s", { true }) { SessionListResult(listOf(row.copy(archivedAt = 3)), null) })
        var current = true
        assertFalse(listedOnce("s", { current }) { current = false; SessionListResult(listOf(row), null) })
        assertFalse(listedOnce("s", { false }) { error("must not read") })
    }

    @Test fun realReadAdaptersOnlyListAndNeverCreateSendPairOrApprove() = runBlocking {
        val factory = FakeTransportFactory()
        var owner: VadeTransportFactory? = factory
        val real = RealSessionSource(dataTestConfig(timeoutMs = 4_000), factory)
        val data = assertNotNull(RealSources.of(real, admin = null))
        try {
            real.connect()
            waitUntil { real.state.value == RealSessionState.Connected }
            val wire = factory.transports.single()
            suspend fun checkedRead(method: String): String {
                val request = wire.awaitSent()
                val (actual, body) = requestOf(request)
                assertEquals(method, actual)
                if (actual == "session/list")
                    assertEquals(JsonPrimitive(false), Json.parseToJsonElement(body).jsonObject["archived"])
                return request
            }
            suspend fun reply(method: String, result: String) {
                val request = checkedRead(method)
                wire.push(responseFrame(idOf(request), result))
            }
            val row = sessionRow("s_1-0", 1_700_000_000_000L)
            val list = """{"sessions":[$row],"next_cursor":null}"""
            val empty = """{"sessions":[],"next_cursor":null}"""
            val open = async { NavigationRequest.launch(session).resolveOn(data, false) { owner } }
            reply("session/group.list", """{"groups":[]}""")
            // The ordinary catalogue now loads only active rows. The link's own
            // revalidation is likewise unarchived; never prefetch or unarchive.
            reply("session/list", list)
            reply("session/list", list)
            assertEquals("s_1-0", assertIs<CheckedNavigation.Session>(open.await()).row.id)
            val stale = async { NavigationRequest.launch(session).resolveOn(data, false) { owner } }
            reply("session/list", empty)
            assertNull(stale.await())
            val settings = NavigationRequest.launch("vade://settings/about").resolveOn(data, false) { owner }
            assertEquals("about", assertIs<CheckedNavigation.Settings>(settings).tab)
            assertNull(NavigationRequest.launch("vade://session/absent").resolveOn(data, false) { owner })
            val module = async { NavigationRequest.launch(moduleLink).resolveOn(data, false) { owner } }
            reply("ui/modules", """{"revision":1,"modules":[{"module_id":"com.example.echo","instance_id":"echo-1",
                "online":true,"pages":[{"id":"home","title":"Home","version":1,"entry":"auto"}]}]}""")
            assertEquals("echo-1", assertIs<CheckedNavigation.Module>(module.await()).key.instanceId)
            val revoked = async { NavigationRequest.launch(session).resolveOn(data, false) { owner } }
            val request = checkedRead("session/list")
            owner = FakeTransportFactory()
            wire.push(responseFrame(idOf(request), list))
            assertNull(revoked.await())
            assertNull(NavigationRequest.launch(session).resolveOn(data, false) { owner })
            assertEquals(listOf("session/group.list", "session/list", "session/list",
                "session/list", "ui/modules", "session/list"), wire.record.map { requestOf(it).first })
            assertEquals(1, factory.connectAttempts.size)
        } finally {
            real.disconnect()
            data.close()
        }
    }
}
