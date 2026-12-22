package vade.ui.chat

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlin.test.*
import vade.ui.protocol.*

/** The real typed RPC client runs through a paired, synthetic TLS transport; no user/Core is contacted. */
class WorkspaceInferenceTest {
    private fun choice(model: String, source: String) =
        """{"model_id":"$model","source":"$source","resolved":true}"""
    private fun effort(model: String = "builtin/a", value: String = "null", sid: String = "s") =
        """{"session_id":"$sid","model_id":"$model","effort":$value,"options":["low","high"],"effective_at":"next_turn"}"""
    private val list = """{"revision":4,"models":[{"id":"builtin/a","available":true},
        {"id":"builtin/b","available":true},{"id":"offline/f","available":false}]}"""
    private suspend fun FakeTransport.answer(method: String, result: String, args: String? = null) {
        val frame = awaitSent()
        assertEquals(method, requestOf(frame).first)
        if (args != null) assertEquals(args, requestOf(frame).second)
        push(responseFrame(idOf(frame), result))
    }
    private suspend fun FakeTransport.read(model: String = "builtin/a", source: String = "priority",
        reasoning: String = effort(model)) {
        answer("session/model.get", choice(model, source))
        answer("model/list", list)
        answer("session/reasoning.get", reasoning, """{"session_id":"s"}""")
    }

    private fun run(grant: Boolean = true, body: suspend CoroutineScope.(VadeClient, FakeTransport,
        WorkspaceInference) -> Unit) = runBlocking {
        val factory = FakeTransportFactory()
        val client = testClient(object : VadeTransportFactory by factory {
            override val sessionCookie: String = "fixture-only"
        }) { it.copy(tls = true, requestTimeoutMs = 5_000L) }
        client.connect()
        assertTrue(client.awaitConnected())
        try {
            val wire = factory.transports.single()
            val call = async { client.uiAttach(AttachParams("s", textOutboxV1 = true)) }
            wire.answer("ui/attach", """{"session_id":"s","text_outbox_v1":$grant,"from_seq":0,
              "snapshot":{"from_seq":0,"session":{"id":"s","state":"open"},"messages":[],"turns":[]}}""")
            call.await()
            val controller = WorkspaceInference(client, assertNotNull(client.catalogOwner.value),
                assertNotNull(client.textAttachment.value)) { true }
            body(client, wire, controller)
        } finally { client.close() }
    }

    @Test fun readbackConfirmsModelAndAdvertisedEffortWithoutMutatingTheDraft() = run { _, wire, settings ->
        val load = async { settings.refresh() }
        wire.read()
        load.await()
        assertEquals(listOf("low","high"), settings.reasoning!!.options)
        assertFalse(settings.selectEffort("unadvertised"))
        assertFalse(settings.selectModel("offline/f"))
        val switch = async { settings.selectModel("builtin/b") }
        wire.answer("session/model.set", """{"model_id":"builtin/b","source":"session","effective_at":"next_turn"}""",
            """{"session_id":"s","model_id":"builtin/b"}""")
        wire.read("builtin/b", "session")
        assertTrue(switch.await())
        val change = async { settings.selectEffort("high") }
        wire.answer("session/reasoning.set", effort("builtin/b","\"high\""),
            """{"session_id":"s","model_id":"builtin/b","effort":"high"}""")
        wire.read("builtin/b","session",effort("builtin/b","\"high\""))
        assertTrue(change.await())
        assertEquals("high",settings.reasoning!!.effort)
        val clear = async { settings.selectEffort(null) }
        wire.answer("session/reasoning.set", effort("builtin/b"), """{"session_id":"s","model_id":"builtin/b","effort":null}""")
        wire.read("builtin/b","session")
        assertTrue(clear.await())
        val inherit = async { settings.selectModel(null) }
        wire.answer("session/model.set", """{"model_id":"builtin/a","source":"priority","effective_at":"next_turn"}""",
            """{"session_id":"s","model_id":null}""")
        wire.read()
        assertTrue(inherit.await())
        assertTrue(wire.record.none { requestOf(it).first == "ui/submit" })
    }

    @Test fun mismatchedReadbackCannotClaimSuccessOrRetryAutomatically() = run { _, wire, settings ->
        val load = async { settings.refresh() }
        wire.read()
        load.await()
        val change = async { settings.selectEffort("high") }
        wire.answer("session/reasoning.set", effort(value="\"high\""))
        wire.read() // even a valid-looking ACK is not proof the value persisted
        assertFalse(change.await())
        assertNull(settings.reasoning)
        assertFalse(settings.writable)
        assertFalse(settings.selectEffort("high"))
        assertEquals(1, wire.record.count { requestOf(it).first == "session/reasoning.set" })
    }

    @Test fun discoveryPreservesChoicesOnFailureAndRefreshesAfterSuccess() = run { _, wire, settings ->
        val initial = async { settings.refresh() }
        wire.read()
        initial.await()
        val before = settings.snapshot
        val failed = async { settings.discover() }
        val probe = wire.awaitSent()
        assertEquals("model/discover", requestOf(probe).first)
        wire.push(errorFrame(idOf(probe), "UNAVAILABLE", "offline"))
        failed.await()
        assertSame(before, settings.snapshot)
        assertNotNull(settings.modelNotice)
        val success = async { settings.discover() }
        wire.answer("model/discover", """{"revision":4,"models":[],"cached":true}""", "{}")
        wire.read()
        success.await()
        assertEquals("builtin/a", settings.snapshot?.id)
        assertTrue(settings.writable)
    }

    @Test fun oldCoreKeepsModelPickerWithoutInventingReasoningChoices() = run { _, wire, settings ->
        val load = async { settings.refresh() }
        wire.answer("session/model.get", choice("builtin/a","priority"))
        wire.answer("model/list", list)
        val get = wire.awaitSent()
        assertEquals("session/reasoning.get",requestOf(get).first)
        wire.push(errorFrame(idOf(get),"NOT_FOUND","unknown method 'session/reasoning.get'"))
        load.await()
        assertEquals("builtin/a",settings.snapshot?.id)
        assertNull(settings.reasoning)
        assertTrue(settings.writable)
        assertFalse(settings.selectEffort("high"))
    }

    @Test fun unavailablePinnedModelIsNotMistakenForADifferentReasoningOwner() = run { _, wire, settings ->
        val load = async { settings.refresh() }
        wire.answer("session/model.get", """{"model_id":"missing/offline","source":"session","resolved":false}""")
        wire.answer("model/list", list)
        wire.answer("session/reasoning.get",
            """{"session_id":"s","model_id":null,"options":[],"effort":null,"effective_at":"next_turn"}""")
        load.await()
        assertEquals("missing/offline", settings.snapshot?.overrideId)
        assertTrue(settings.snapshot?.canSelect("builtin/b") == true)
        assertEquals(emptyList(), settings.reasoning?.options)
        assertFalse(settings.selectEffort("high"))
    }

    @Test fun closedOrReadOnlyAttachmentNeverWrites() = run(grant=false) { _, wire, settings ->
        val load = async { settings.refresh() }
        wire.read()
        load.await()
        assertFalse(settings.writable)
        assertFalse(settings.selectModel("builtin/b"))
        assertFalse(settings.selectEffort("high"))
        assertEquals(0,wire.record.count { requestOf(it).first.endsWith(".set") })
    }

    @Test fun staleBindingCannotWriteEvenOnTheSameSession() = run { client, wire, settings ->
        val load = async { settings.refresh() }
        wire.read()
        load.await()
        val attach = async { client.uiAttach(AttachParams("s", resume=false, textOutboxV1=true)) }
        wire.answer("ui/attach", """{"session_id":"s","from_seq":1,"text_outbox_v1":true,
            "snapshot":{"session":{"id":"s","state":"open"},"from_seq":1,"messages":[],"turns":[]}}""")
        attach.await()
        assertFalse(settings.selectModel("builtin/b"))
        assertFalse(settings.selectEffort("low"))
        assertEquals(0,wire.record.count { requestOf(it).first.endsWith(".set") })
    }

    @Test fun incompleteCrossSessionOrUnadvertisedReceiptsAreNeverSettings() {
        for (s in listOf(effort(sid="somebody-else"), effort(value="\"unlisted\""),
                effort().replace(""""effort":null,""",""), effort().replace("""["low","high"]""","""["low","low"]"""),
                effort().replace("next_turn","now"))) {
            assertFailsWith<PayloadDecodeException> { SessionReasoning.fromJson(
                VadeJson.default.parseToJsonElement(s) as JsonObject,"s") }
        }
    }
}
