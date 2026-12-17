package vade.ui.navigation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import vade.ui.chat.*
import kotlin.test.*

class RouteSafetyTest {
    private suspend fun idleTranscript(id: String): ChatState {
        // The demo preset intentionally starts with a pending approval. These tests
        // exercise admission from an already loaded, otherwise idle session.
        val transcript = ChatTranscriptSource.ofSnapshot(
            snapshot = { ChatHistory(listOf(ChatMessage("user-$id", ChatRole.User, listOf(ContentPart.Text("旧消息"))))) },
            events = { emptyFlow() },
        )
        return ChatState(id, transcript = transcript, drafts = DraftStore()).also {
            assertTrue(it.loadHistory())
            assertFalse(it.blocksIncomingRoute)
        }
    }

    @Test fun anExistingPendingApprovalDeniesPassiveNavigation() {
        val chat = ChatState("route-pending-approval", drafts = DraftStore())
        try {
            assertTrue(chat.hasPendingApproval)
            val attempt = RouteAttempt({ listOf(chat) }, { chat.blocksIncomingRoute }, { false })
            assertFalse(attempt.check())
        } finally { chat.dispose() }
    }

    @Test fun queuedDestinationAndLateTextOrPickerLeaveEveryOwnerUntouched() = runBlocking {
        val source = idleTranscript("route-a")
        val safety = RouteSafety()
        val detach = safety.observe { source.blocksIncomingRoute }
        val pending = mutableSetOf<String>()
        var attachments = 0
        var pickerOpen = false
        val dismissProbe = safety.observe { pickerOpen }
        fun attempt() = RouteAttempt({ listOf(source) }, { safety.blocked }, pending::contains)
        try {
            val whileFetching = attempt()
            assertTrue(whileFetching.check())
            source.updateDraft("尚未发送")
            assertFalse(whileFetching.apply("route-b", { true }) { attachments++ })
            assertEquals("尚未发送", source.draft)
            source.updateDraft("")
            assertFalse(whileFetching.apply("route-b", { true }) { attachments++ })

            val queuedTarget = attempt()
            assertTrue(queuedTarget.check())
            pending += "route-b"
            assertFalse(queuedTarget.apply("route-b", { true }) { attachments++ })
            assertEquals(setOf("route-b"), pending)
            pending.clear()

            val file = attempt()
            assertTrue(file.check())
            pickerOpen = true
            assertFalse(file.apply("route-b", { true }) { attachments++ })
            assertTrue(pickerOpen)
            assertEquals(0, attachments)
        } finally {
            dismissProbe()
            detach()
            source.dispose()
        }
    }

    @Test fun emptyEditorStillCannotBeDisposedAndOwnsTheDraftUntilUserCancels() = runBlocking {
        val chat = idleTranscript("route-edit")
        try {
            val original = chat.messages.last { it.role == ChatRole.User }
            val before = RouteAttempt({ listOf(chat) }, { chat.blocksIncomingRoute }, { false })
            assertTrue(before.check())
            assertTrue(chat.startEdit(original.id))
            chat.updateEditDraft("")
            assertTrue(chat.blocksIncomingRoute)
            assertFalse(before.apply("other", { true }) { chat.dispose() })
            assertEquals(original.id, chat.editingId)
            assertFalse(chat.isDisposed)
            chat.cancelEdit()
            val after = RouteAttempt({ listOf(chat) }, { chat.blocksIncomingRoute }, { false })
            var times = 0
            assertTrue(after.apply("other", { true }) { times++ })
            assertFalse(after.apply("other", { true }) { times++ })
            assertEquals(1, times)
        } finally { chat.dispose() }
    }

    @Test fun closingEditorDoesNotUnblockAStillPendingOrAmbiguousEditRequest() = runBlocking {
        val called = CompletableDeferred<Unit>()
        val release = CompletableDeferred<EditResubmitReceipt>()
        val transcript = ChatTranscriptSource.ofSnapshot(
            snapshot = { ChatHistory(listOf(ChatMessage("m-user", ChatRole.User, listOf(ContentPart.Text("old"))))) },
            events = { emptyFlow() },
        )
        val wire = object : ChatTurnGateway by InMemoryTurnGateway() {
            override val synthetic = false
            override suspend fun editResubmit(
                sessionId: String, messageId: String, content: List<ContentPart>, clientMsgId: String,
            ): EditResubmitReceipt {
                called.complete(Unit)
                return release.await()
            }
        }
        val chat = ChatState("route-edit-suspended", turns = wire, transcript = transcript, drafts = DraftStore())
        try {
            assertTrue(chat.loadHistory())
            assertTrue(chat.startEdit("m-user"))
            chat.updateEditDraft("changed text")
            val dispatch = async { chat.confirmEdit() }
            called.await()
            chat.cancelEdit() // Desktop Escape/row disposal must not cancel the server operation.
            assertNull(chat.editingId)
            assertEquals("", chat.editDraft)
            assertTrue(chat.blocksIncomingRoute)
            val read = RouteAttempt({ listOf(chat) }, { chat.blocksIncomingRoute }, { false })
            assertFalse(read.apply("different", { true }) { error("must not navigate") })
            dispatch.cancelAndJoin()
            assertTrue(chat.blocksIncomingRoute)
            assertTrue(chat.loadHistory())
            assertFalse(chat.blocksIncomingRoute)
        } finally { chat.dispose() }
    }

    @Test fun exactOwnerAndOriginalSurfaceRecheckedImmediatelyBeforeCommit() {
        var owner = Any()
        var surface = "read-only-list"
        var live = true
        fun prepare() = RouteAttempt({ listOf(owner, surface) }, { false }, { false })
        val before = prepare()
        assertTrue(before.check())
        surface = "unsaved-form"
        assertFalse(before.apply("route-b", { true }) { error("must not navigate") })
        val oldOwner = prepare()
        owner = Any()
        assertFalse(oldOwner.apply("route-b", { true }) { error("must not navigate") })
        val oldSocket = prepare()
        live = false
        assertFalse(oldSocket.apply("route-b", { live }) { error("must not navigate") })
        live = true
        assertFalse(oldSocket.apply("route-b", { live }) { error("must not replay") })
    }

    @Test fun aDevicesLinkCannotInvokeAdminForAnyHostOrOwnerEvenWhenChatIsAuthorized() {
        for (android in listOf(false, true)) {
            for (setting in listOf("devices", "admin", "bind", "install", "approval")) {
                var adminOpened = false
                val request = RouteAttempt({ listOf("paired") }, { false }, { false })
                assertFalse(request.apply(null, { externallyRoutableSetting(setting, android) }) {
                    adminOpened = true
                })
                assertFalse(adminOpened)
            }
            assertTrue(externallyRoutableSetting("appearance", android))
            assertTrue(externallyRoutableSetting("about", android))
            assertEquals(android, externallyRoutableSetting("models", android))
        }
    }
}
