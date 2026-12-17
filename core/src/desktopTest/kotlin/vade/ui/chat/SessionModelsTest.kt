package vade.ui.chat

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import vade.ui.data.ModuleStatusChangedEvent
import vade.ui.data.VadeEvent
import vade.ui.data.awaitNextFrame
import vade.ui.protocol.*
import kotlin.test.*

class SessionModelsTest {
    private val listing = """{"revision":8,"models":[
        {"id":"built/in","available":true,"display_name":"Local","provider":"built"},
        {"id":"test/vision","available":true,"input_modalities":["image","text"],"supports_tools":true,
          "max_image_px":800,"context_window":128000},
        {"id":"test/offline","available":false,"input_modalities":["text"]},
        {"id":"test/unknown"}],"default":{"model_id":"built/in","source":"global","resolved":true}}"""
    private val unchanged = """{"revision":8,"not_modified":true,"models":null}"""
    private val inherited = """{"model_id":"built/in","source":"global","global_default":"built/in","resolved":true}"""
    private val pinned = """{"model_id":"built/in","source":"session","global_default":"built/in","resolved":true}"""

    private suspend fun FakeTransport.answer(method: String, json: String, params: String? = null) {
        val request = awaitNextFrame(method)
        val (actual, args) = requestOf(request)
        assertEquals(method, actual)
        params?.let { assertEquals(it, args) }
        push(responseFrame(idOf(request), json))
    }

    private fun runTest(block: suspend kotlinx.coroutines.CoroutineScope.(VadeClient, FakeTransport) -> Unit) = runBlocking {
        val factory = FakeTransportFactory()
        val client = testClient(factory)
        client.connect()
        assertTrue(client.awaitConnected())
        try { block(client, factory.transports.single()) } finally { client.close() }
    }

    @Test
    fun explicitPinAndClearRevalidateTheSessionAndKeepCapabilityBadges() = runTest { client, wire ->
        val models = SessionModels("one", emptyFlow()) { client }
        val first = async { models.refresh() }
        wire.answer("session/model.get", inherited, """{"session_id":"one"}""")
        wire.answer("model/list", listing, "{}")
        val start = assertNotNull(first.await())
        assertNull(start.overrideId)
        assertEquals("全局默认 · Local", start.label)
        assertFalse(start.canSelect(null))
        assertTrue(start.canSelect("built/in"))
        assertFalse(start.canSelect("test/offline"))
        assertFalse(start.canSelect("test/unknown"))
        assertFalse(models.select("built/in") { false })
        assertTrue(start.describe(start.entries[0]).contains("图片能力未知"))
        assertTrue(start.describe(start.entries[1]).contains("长边 ≤ 800 像素"))
        for (filter in listOf(SessionModelFilter.Vision, SessionModelFilter.Tools, SessionModelFilter.LongContext)) {
            assertEquals(listOf("test/vision"), start.entries.filter(filter::matches).map { it.id })
        }
        val pin = async { models.select("built/in") { true } }
        wire.answer("session/model.set", pinned, """{"session_id":"one","model_id":"built/in"}""")
        wire.answer("session/model.get", pinned)
        wire.answer("model/list", unchanged, """{"if_revision":8}""")
        assertTrue(pin.await())
        assertEquals("built/in", models.snapshot?.overrideId)
        val clear = async { models.select(null) { true } }
        wire.answer("session/model.set", inherited, """{"session_id":"one","model_id":null}""")
        wire.answer("session/model.get", inherited)
        wire.answer("model/list", unchanged, """{"if_revision":8}""")
        assertTrue(clear.await())
        assertNull(models.snapshot?.overrideId)
        assertEquals(start, models.snapshot)
    }

    @Test
    fun moduleChangesCanExposeOrRemoveTheCurrentPinAndLowerRevisionsAreValid() = runTest { client, wire ->
        val events = MutableSharedFlow<VadeEvent>()
        val models = SessionModels("one", events) { client }
        val live = launch { models.watch() }
        try {
            wire.answer("session/model.get", pinned)
            wire.answer("model/list", listing)
            withTimeout(10_000) {
                events.subscriptionCount.first { it != 0 }
                while (models.snapshot == null) yield()
            }
            events.emit(ModuleStatusChangedEvent(6L, "test.module", "home", false, null))
            wire.answer("session/model.get",
                """{"model_id":"built/in","source":"session","resolved":false,"reason":"model_unavailable"}""")
            wire.answer("model/list", """{"revision":1,"models":[]}""", """{"if_revision":8}""")
            withTimeout(10_000) { while (models.snapshot?.unavailable != true) yield() }
            assertTrue(models.snapshot!!.canSelect(null))
            assertTrue(models.snapshot!!.entries.isEmpty())
        } finally { live.cancelAndJoin() }
    }

    @Test
    fun linkChangeDropsLateRepliesAndMissingResourcesAreNotMissingMethods() = runTest { client, wire ->
        var current: VadeClient? = client
        val models = SessionModels("one", emptyFlow()) { current }
        val pending = async { models.refresh() }
        val request = wire.awaitNextFrame("session/model.get")
        current = null
        wire.push(responseFrame(idOf(request), inherited))
        assertNull(pending.await())
        assertNull(models.snapshot)
        assertEquals(1, wire.record.size)
        current = client
        val missing = async { models.refresh() }
        wire.push(errorFrame(idOf(wire.awaitNextFrame("session/model.get")), "NOT_FOUND", "unknown session"))
        assertNull(missing.await())
        assertFalse(models.readOnly)
        val old = async { models.refresh() }
        wire.push(errorFrame(idOf(wire.awaitNextFrame("session/model.get")), "NOT_FOUND", "unknown method"))
        assertNull(old.await())
        assertTrue(models.readOnly)
        assertFalse(models.canChoose)
    }

    @Test
    fun unknownCacheRevisionsAndUnconfirmedChangesCannotSucceed() = runTest { client, wire ->
        val models = SessionModels("one", emptyFlow()) { client }
        val invalid = async { models.refresh() }
        wire.answer("session/model.get", inherited)
        wire.answer("model/list", unchanged)
        assertNull(invalid.await())
        assertFalse(models.canChoose)
        val first = async { models.refresh() }
        wire.answer("session/model.get", inherited)
        wire.answer("model/list", listing)
        assertNotNull(first.await())
        val pin = async { models.select("built/in") { true } }
        wire.answer("session/model.set", pinned)
        wire.answer("session/model.get", inherited)
        wire.answer("model/list", unchanged)
        assertFalse(pin.await())
        assertNotNull(models.failure)
        assertFalse(models.canChoose)
        val stale = async { models.refresh() }
        wire.answer("session/model.get", inherited)
        wire.answer("model/list", unchanged.replace("8", "9"))
        assertNull(stale.await())
        assertEquals(8L, models.snapshot?.catalog?.revision)
        assertFalse(models.canChoose)
    }
}
