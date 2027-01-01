package vade.ui.chat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import vade.ui.data.awaitNextFrame
import vade.ui.protocol.FakeTransport
import vade.ui.protocol.FakeTransportFactory
import vade.ui.protocol.VadeClient
import vade.ui.protocol.VadeErrorCodes
import vade.ui.protocol.VadeException
import vade.ui.protocol.errorFrame
import vade.ui.protocol.idOf
import vade.ui.protocol.requestOf
import vade.ui.protocol.responseFrame
import vade.ui.protocol.testClient
import kotlin.test.*

private val normalizedPng = VerifiedImageFixture("gray16x20.png", "photo.png", "image/png", 96, 16, 20)

class VisionReviewTest {
    private val image = normalizedPng.pick

    private class Fixture(val client: VadeClient, val wire: FakeTransport) : ChatTurnGateway by InMemoryTurnGateway() {
        override val synthetic = false
        override fun sessionModels(sessionId: String) = SessionModels(sessionId, emptyFlow()) { client }
        val transfers = mutableListOf<PendingAttachment>()
        val sent = mutableListOf<List<ContentPart>>()
        var rejectVision = false
        val chat = ChatState("s", turns = this, drafts = DraftStore(), wireDispatcher = Dispatchers.Unconfined,
            uploader = AttachmentUploader { picked, _, _ ->
                if (picked.width != null) normalizedPng.verifyUpload(picked)
                transfers += picked
                "blb_" + transfers.size.toString().padStart(26, 'a')
            })

        override suspend fun submit(sessionId: String, parts: List<ContentPart>, clientMsgId: String): SubmitReceipt {
            sent += parts
            if (rejectVision) throw VadeException(VadeErrorCodes.UNSUPPORTED, "fixture", buildJsonObject {
                put("capability", "vision")
                put("field", "content[0]")
            })
            return SubmitReceipt("ack", 0)
        }

        suspend fun reply(method: String, json: String) {
            val frame = wire.awaitNextFrame(method)
            assertEquals(method, requestOf(frame).first)
            wire.push(responseFrame(idOf(frame), json))
        }

        suspend fun resolve(id: String = "test/text", revision: Long = 1, fields: String = "") {
            reply("session/model.get", """{"source":"priority","model_id":"$id","resolved":true}""")
            reply("model/list", """{"revision":$revision,"models":[
                {"id":"test/text","input_modalities":["text"],"available":true},
                {"id":"test/image","input_modalities":["text","image"],"available":true$fields},
                {"id":"test/unknown","input_modalities":null,"available":true}]}""")
        }

        suspend fun check(pick: String, model: String = "test/text", fields: String = "") = coroutineScope {
            val running = async { chat.runUpload(pick) }
            resolve(model, fields = fields)
            running.await()
        }
    }

    private fun withSession(block: suspend Fixture.() -> Unit) = runBlocking {
        val factory = FakeTransportFactory()
        val client = testClient(factory)
        client.connect()
        assertTrue(client.awaitConnected())
        val context = Fixture(client, factory.transports.single())
        try { context.block() } finally {
            context.chat.dispose()
            client.close()
        }
    }

    @Test
    fun textOnlyDoesNotUploadUntilTheUserChoosesFileAndNeverSubmitsImmediately() = withSession {
        chat.updateDraft("keep this")
        val id = assertNotNull(chat.stageUpload(image))
        check(id)
        val review = assertNotNull(chat.visionReview)
        assertTrue(review.asFileAllowed)
        assertFalse(chat.canSend)
        assertNull(chat.submit())
        chat.runUpload(id)
        assertTrue(transfers.isEmpty())
        assertTrue(chat.resolveVision(review, true))
        assertFalse(chat.resolveVision(review, true))
        chat.runUpload(id)
        assertSame(image, transfers.single(), "blob authority and image MIME remain untouched")
        assertTrue(sent.isEmpty())
        assertTrue(chat.canSend)
        assertNotNull(chat.submit())
        assertEquals(listOf(ContentPart.Text("keep this"), ContentPart.File(
            "blb_" + "a".repeat(25) + "1", image.name, image.sizeBytes, image.mime)), sent.single())
        val user = chat.messages.single { it.role == ChatRole.User }
        assertEquals(listOf(COMPRESSED_NOTE, "模型未读取"), user.badges)
    }

    @Test
    fun discardingThePickDoesNotSendOrCreateAnUnreadBadge() = withSession {
        val id = assertNotNull(chat.stageUpload(image))
        check(id)
        assertNotNull(chat.visionReview)
        chat.removeStaged(chat.staged.single().attachment.fileId)
        assertTrue(transfers.isEmpty())
        assertTrue(sent.isEmpty())
        assertNull(chat.submit())
        assertFalse(chat.messages.any { "模型未读取" in it.badges })
    }

    @Test
    fun switchingToAnImageModelKeepsThePickWithoutAuthorizingAnotherSelection() = withSession {
        val id = assertNotNull(chat.stageUpload(image))
        check(id)
        val previous = assertNotNull(chat.visionReview)
        coroutineScope {
            val selecting = async { chat.models!!.select("test/image") { true } }
            reply("session/model.set", """{"model_id":"test/image","source":"session","effective_at":"next_turn"}""")
            reply("session/model.get", """{"model_id":"test/image","source":"session","resolved":true}""")
            reply("model/list", """{"revision":1,"not_modified":true,"models":null}""")
            assertTrue(selecting.await())
        }
        assertFalse(chat.resolveVision(previous, true))
        chat.recheckImagesAfterModelChange()
        check(id, "test/image")
        assertEquals(image.imageSha256, assertIs<ContentPart.Image>(chat.staged.single().part).sha256)
        assertNull(chat.visionReview)
        assertSame(image, transfers.single())
        assertTrue(sent.isEmpty())
        coroutineScope {
            val changed = async { chat.models!!.refresh() }
            resolve("test/text", revision = 2)
            changed.await()
        }
        val uploaded = assertNotNull(chat.visionReview)
        assertNull(chat.submit())
        assertTrue(chat.resolveVision(uploaded, true))
        assertIs<ContentPart.File>(chat.staged.single().part)
        assertEquals(1, transfers.size)
    }

    @Test
    fun unknownIsNotTextOnlyAndExplicitServerRefusalRestoresTheUploadedPick() = withSession {
        val id = assertNotNull(chat.stageUpload(image))
        check(id, "test/unknown")
        assertTrue(chat.unknownVision)
        assertNull(chat.visionReview)
        rejectVision = true
        assertNotNull(chat.submit())
        assertIs<ContentPart.Image>(sent.single().single())
        val review = assertNotNull(chat.visionReview)
        assertFalse(chat.canSend)
        assertTrue(chat.resolveVision(review, true))
        assertEquals(1, transfers.size)
        rejectVision = false
        assertNotNull(chat.submit())
        assertIs<ContentPart.File>(sent.last().single())
    }

    @Test
    fun explicitLimitsUseBytesLongEdgeAndOrderedImageCountNotFileCount() = withSession {
        val id = assertNotNull(chat.stageUpload(image))
        check(id, "test/image", ""","max_image_bytes":95""")
        val bytes = assertNotNull(chat.visionReview)
        assertTrue("95 B" in bytes.message)
        assertTrue(chat.cancelUpload(id))
        val next = assertNotNull(chat.stageUpload(image))
        check(next, "test/image", ""","max_image_px":19""")
        assertFalse(chat.resolveVision(bytes, true))
        assertTrue("19" in assertNotNull(chat.visionReview).message)
        assertTrue(transfers.isEmpty())
        assertTrue(chat.cancelUpload(next))
        chat.runUpload(assertNotNull(chat.stageUpload(PendingAttachment("x.txt", "text/plain", 128))))
        val limits = ""","max_images_per_turn":1,"max_image_px":20,"max_image_bytes":96"""
        check(assertNotNull(chat.stageUpload(image)), "test/image", limits)
        val second = assertNotNull(chat.stageUpload(image.copy(name = "second.png")))
        check(second, "test/image", limits)
        assertEquals(2, transfers.size)
        val count = assertNotNull(chat.visionReview)
        assertEquals(second, count.uploadId)
        assertTrue("1 张" in count.message)
        assertTrue(chat.cancelUpload(chat.staged[1].uploadId!!))
        val resume = assertNotNull(chat.visionReview)
        assertTrue(resume.canResume)
        assertFalse(chat.resolveVision(count, true))
        assertTrue(chat.resolveVision(resume, false))
        check(second, "test/image", limits)
        assertNull(chat.visionReview)
    }

    @Test
    fun removingWhileCheckingDropsLateResultsAndTransientReadErrorsCannotAuthorizeUpload() = withSession {
        val first = assertNotNull(chat.stageUpload(image))
        coroutineScope {
            val job = async { chat.runUpload(first) }
            val read = wire.awaitNextFrame("session/model.get")
            assertTrue(chat.cancelUpload(first))
            wire.push(responseFrame(idOf(read), """{"model_id":"test/image","source":"priority","resolved":true}"""))
            reply("model/list", """{"revision":1,"models":[]}""")
            job.await()
        }
        val retry = assertNotNull(chat.stageUpload(image))
        coroutineScope {
            val job = async { chat.runUpload(retry) }
            wire.push(errorFrame(idOf(wire.awaitNextFrame("read failure")), "UNAVAILABLE", "lost link"))
            job.await()
        }
        assertEquals(AttachmentState.Failed, chat.staged.single().attachment.state)
        assertTrue(transfers.isEmpty())
        assertTrue(chat.retryUpload(retry))
        coroutineScope {
            val job = async { chat.runUpload(retry) }
            wire.push(errorFrame(idOf(wire.awaitNextFrame("legacy")), "NOT_FOUND", "unknown method"))
            job.await()
        }
        assertTrue(chat.unknownVision)
        assertSame(image, transfers.single())
    }
}
