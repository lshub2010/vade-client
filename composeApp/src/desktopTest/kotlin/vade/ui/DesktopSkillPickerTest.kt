package vade.ui

import java.nio.file.Files
import kotlin.test.*
import vade.ui.admin.SkillImport
import vade.ui.app.WorkspaceNotices
import vade.ui.protocol.SkillProposed
import vade.ui.protocol.SkillProposedPayload

class DesktopSkillPickerTest {
    @Test fun documentReadingIsBoundedAndNeverInfersUploadPermission() {
        val directory = Files.createTempDirectory("vade-local-skill")
        val path = directory.resolve("SKILL.md")
        val wrong = directory.resolve("unrelated.txt")
        try {
            Files.writeString(path, "Local document")
            assertEquals(14, readSkillDocument(path).size)
            Files.write(path, ByteArray(SkillImport.MAX_TEXT + 1) { 65 })
            assertFails { readSkillDocument(path) }
            Files.write(path, byteArrayOf(-1, 0))
            assertFails { readSkillDocument(path) }
            Files.writeString(wrong, "not selected")
            assertFails { readSkillDocument(wrong) }
        } finally {
            Files.deleteIfExists(path)
            Files.deleteIfExists(wrong)
            Files.deleteIfExists(directory)
        }
    }

    @Test fun eventHintOnlyOpensTheQueueAndAStaleListCannotClearANewerProposal() {
        val inbox = WorkspaceNotices()
        fun event(rev: Int) = SkillProposed(rev.toLong(), false,
            SkillProposedPayload("demo", "proposal", rev, 0, "pending"), null)
        assertNotNull(inbox.record(event(1)))
        assertNull(inbox.record(event(1)))
        val seen = inbox.skillCheckpoint()
        assertNotNull(inbox.record(event(2)))
        assertEquals(1, inbox.skillCount)
        inbox.acknowledgeSkills(seen)
        assertEquals(1, inbox.skillCount)
        inbox.acknowledgeSkills(inbox.skillCheckpoint())
        assertEquals(0, inbox.skillCount)
        assertNull(inbox.record(event(2)))
        assertEquals(0, inbox.count)
        inbox.dispose()
        assertNull(inbox.record(event(3)))
    }
}
