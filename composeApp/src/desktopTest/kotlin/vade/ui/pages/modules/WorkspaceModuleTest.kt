package vade.ui.pages.modules

import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import vade.ui.data.Sha256
import vade.ui.module.*
import vade.ui.protocol.*

class WorkspaceModuleTest {
    private fun page(id: String, entry: String = "auto", version: Int = 1) =
        UiModulePage(id, id, "none", entry, version, emptyList(), 0)
    private val peer = UiModuleEntry("com.example.echo", "echo-1", "回声", "1.0.0", true,
        listOf(page("home"), page("info"), page("status"), page("detail", "panel"), page("future", version = 2)))
    private val catalog = UiModulesResult(3L, listOf(peer))
    private val routes = catalog.workspaceRoutes()
    private val first = routes.first()

    private fun result(text: String): PageGetResult {
        val tree = Json.parseToJsonElement(text)
        return PageGetResult(tree, Sha256.hex(Sha256.digest(canonicalModuleJson(tree).encodeToByteArray())))
    }

    @Test fun entriesUseExactInstanceAndGateUnsupportedAndMissingPages() {
        assertEquals(4, routes.size)
        assertEquals(3, routes.count { it.canEnter(false) })
        assertTrue(UiModulesResult(0, listOf(peer.copy(pages = emptyList()))).workspaceRoutes().isEmpty())
        assertTrue(UiModulesResult(0, listOf(peer, peer)).workspaceRoutes().isEmpty())
        assertTrue(UiModulesResult(0, listOf(peer.copy(pages = listOf(page("z"),page("z"))))).workspaceRoutes().isEmpty())
        assertTrue(UiModulesResult(0, listOf(peer.copy(pages = listOf(page("f", version = 0))))).workspaceRoutes().isEmpty())
    }

    @Test fun deepLinkNeverGuessesAnInstanceOrOpensAnExternalRoute() {
        val link = "vade://module/com.example.echo/home"
        assertEquals(first, resolveModuleLink(link, routes, false))
        assertNull(resolveModuleLink(link + "?outside=1", routes, true))
        assertNull(resolveModuleLink(link.replace("home", "detail"), routes, false))
        assertNull(resolveModuleLink("https://example.invalid", routes, true))
        val duplicate = UiModulesResult(3L, listOf(peer.copy(instanceId = "echo-2"))).workspaceRoutes()
        assertNull(resolveModuleLink(link, routes + duplicate, true))
        assertNull(advanceModuleRoute(listOf(first.key), "info", duplicate, true))
    }

    @Test fun navigationIsBoundedAndRestrictedToOneInstance() {
        val initial = listOf(first.key)
        val info = assertNotNull(advanceModuleRoute(initial, "info", routes, true))
        val status = assertNotNull(advanceModuleRoute(info, "status", routes, true))
        val next = assertNotNull(advanceModuleRoute(status, "detail", routes, true))
        assertEquals(listOf("home","info","detail"), next.map { it.pageId })
        assertEquals(initial, advanceModuleRoute(next, "home", routes, true))
        assertNull(advanceModuleRoute(initial, "future", routes, true))
        assertNull(advanceModuleRoute(initial, "detail", routes, false))
    }

    @Test fun pythonCoreDigestVectorCoversUtf8EscapingAndMemberOrder() {
        val body = result("""{"type":"text","props":{"text":"回声 🎧\n\"A\"","style":"body"}}""")
        // Independent expected hash: Python core/vade/registry/uipage.py serialize + sha256.
        assertEquals("5a1dacd9c78a2c145656e7b155d48375dd778225a3c6019001182cec087e5fbe", body.sha256)
        assertIs<PageNode.TextLeaf>(verifiedModuleTree(body, first))
        assertFails { verifiedModuleTree(body.copy(sha256 = ""), first) }
        assertFails { verifiedModuleTree(body.copy(sha256 = "0".repeat(64)), first) }
    }

    private class Reader(val reply: PageGetResult, val values: JsonObject = JsonObject(emptyMap())) : ModuleReader {
        val issued = mutableListOf<Pair<String,ModulePageKey>>()
        var latency = 0L
        override suspend fun catalog(): UiModulesResult = error("Unexpected catalog request")
        override suspend fun body(key: ModulePageKey): PageGetResult {
            issued += "body" to key
            if (latency > 0) delay(latency)
            return reply
        }
        override suspend fun state(key: ModulePageKey): JsonObject {
            issued += "state" to key
            return values
        }
    }

    @Test fun invalidLateChildrenAndInactiveScriptMetadataRejectWholePageBeforeStateRead() = runBlocking {
        val bad = listOf(
            """{"type":"unknown"}""",
            """{"type":"component","component":"ApprovalDialog"}""",
            """{"type":"text","props":{"text":"<script>ignored</script>"}}""",
            """{"type":"text","x-meta":{"nested":[{"Eval":"inert"}]}}""",
            """{"type":"column","children":[],"on":{"click":{"kind":"other"}}}""",
            """{"type":"component","component":"Button","props":{"text":"show"},"on":{"click":{"kind":"other"}}}""",
            """{"type":"component","component":"Button","props":{"text":"show"},"on":{"click":{"kind":"navigate","to":"module:missing"}}}""",
        )
        for (child in bad) {
            val src = Reader(result("""{"type":"column","children":[{"type":"text","data_ref":"page.state.note"},""" + child + "]}"))
            assertEquals(ModuleDisplay.Problem(INVALID_PAGE), readModule(src,first,false))
            assertEquals(listOf("body" to first.key), src.issued)
        }
    }

    @Test fun stateIsRequestedOnlyForBoundPageUsingTheSamePeerKey() = runBlocking {
        val reader = Reader(result("""{"type":"text","data_ref":"page.state.echo"}"""),
            buildJsonObject { put("echo","本机接收正常") })
        val view = assertIs<ModuleDisplay.Available>(readModule(reader, first, false))
        assertEquals("本机接收正常",assertIs<ResolvedNode.TextLeaf>(view.content).text)
        assertEquals(listOf("body" to first.key,"state" to first.key), reader.issued)
    }

    @Test fun nonModuleRootsNeverReadSessionOrModuleState() = runBlocking {
        val reader = Reader(result("""{"type":"text","data_ref":"audit.other"}"""))
        val view = assertIs<ModuleDisplay.Available>(readModule(reader, first, true))
        assertTrue(view.warning)
        assertEquals("",assertIs<ResolvedNode.TextLeaf>(view.content).text)
        assertEquals(listOf("body" to first.key),reader.issued)
    }

    @Test fun disconnectedOrExpiredAttemptClearsInsteadOfRenderingOldContent() = runBlocking {
        val reader = Reader(result("""{"type":"text","props":{"text":"visible"}}"""))
        assertEquals(ModuleDisplay.Problem(PAGE_OFFLINE), readModule(reader, first.copy(module = peer.copy(online=false)), true))
        assertTrue(reader.issued.isEmpty())
        reader.latency = 1000
        assertEquals(ModuleDisplay.Problem(PAGE_TIMEOUT), readModule(reader, first, false, timeoutMs = 5))
        reader.latency = 0
        assertIs<ModuleDisplay.Available>(readModule(reader, first, false))
        Unit
    }

    @Test fun stateIsBoundedBeforeProjection() = runBlocking {
        val reader = Reader(result("""{"type":"text","data_ref":"page.state.echo"}"""),
            buildJsonObject {put("echo","a".repeat(8193))})
        assertEquals(ModuleDisplay.Problem(INVALID_PAGE), readModule(reader, first, false))
    }
}
