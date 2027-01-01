package vade.android.features.secondary

import org.junit.Assert.*
import org.junit.Test
import vade.ui.admin.SkillPreview
import vade.ui.admin.SkillSummary

class SkillCatalogTest {
    @Test fun distinguishesPendingAndUnavailableWithoutHidingReasons() {
        val active = SkillSummary("demo", "Notes", status = "active")
        val pending = active.copy(status = "pending", origin = "install")
        val unavailable = active.copy(available = false, unavailable_reason = "缺少硬件")
        assertTrue(SkillFilter.Active.matches(active, " nOtEs "))
        assertFalse(SkillFilter.Active.matches(unavailable, ""))
        assertTrue(SkillFilter.NeedsAttention.matches(unavailable, ""))
        assertTrue(unavailable.catalogCaption().contains("缺少硬件"))
        assertTrue(SkillFilter.Pending.matches(pending, "DEMO"))
        assertFalse(SkillFilter.Pending.matches(active, ""))
        assertFalse(SkillFilter.All.matches(active, "missing"))
        assertTrue(SkillFilter.NeedsAttention.matches(active.copy(status = "future"), ""))
    }

    @Test fun selectedDocumentsMustBeBoundedNonemptyUtf8Text() {
        val demo = "---\nname: demo\n---\n正文"
        assertEquals(demo, demo.byteInputStream().readSkillText())
        for (invalid in listOf(byteArrayOf(0xff.toByte()), byteArrayOf(0), "  ".toByteArray(),
            ByteArray(SkillPreview.MAX_BYTES + 1) { 65 })) {
            assertTrue(runCatching { invalid.inputStream().readSkillText() }.exceptionOrNull() is UserIssue)
        }
    }

    @Test fun handlesExactLimitAndRejectsStalledProvider() {
        val atLimit = ByteArray(SkillPreview.MAX_BYTES) { 65 }
        assertEquals(atLimit.size, atLimit.inputStream().readSkillText().length)
        val stalled = object : java.io.InputStream() {
            override fun read() = -1
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        assertTrue(runCatching { stalled.readSkillText() }.exceptionOrNull() is UserIssue)
    }
}
