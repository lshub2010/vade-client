package vade.ui.pages.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import vade.ui.chat.ChatState
import vade.ui.data.RealSessionSource

class RealDraftIsolationTest {
    private fun owner() = assertNotNull(RealSources.of(RealSessionSource(host = "127.0.0.1", port = 8443), admin = null))

    @Test
    fun pageRemountKeepsDraftButTheNextLoginAtTheSameEndpointDoesNot() {
        val first = owner()
        val next = owner()
        try {
            val chat = ChatState("same-session", drafts = first.drafts)
            chat.updateDraft("not for the next login")
            chat.dispose()
            val reopened = ChatState("same-session", drafts = first.drafts)
            assertEquals("not for the next login", reopened.draft)
            reopened.dispose()
            assertEquals("", first.drafts.load("other-session"))
            assertEquals("", next.drafts.load("same-session"))
            next.drafts.save("same-session", "independent")
            assertEquals("not for the next login", first.drafts.load("same-session"))
        } finally {
            first.close()
            next.close()
        }
        assertEquals("", first.drafts.load("same-session"))
        assertEquals("", next.drafts.load("same-session"))
    }
}
