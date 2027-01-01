package vade.ui.pages.sessions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionRecoveryTest {
    @Test fun distinguishUnsupportedAndRetryableWithoutEchoingTransportDetails() {
        val failed = SessionsState.Failed("local implementation detail", retryable = true)
        assertEquals(FAILED_RETRY_BODY, failed.recoveryHint())
        assertEquals(FAILED_FATAL_BODY, failed.copy(retryable = false).recoveryHint())
        val unsupported = failed.copy(kind = FailureKind.Unsupported)
        assertEquals(UNSUPPORTED_BODY, unsupported.recoveryHint())
        assertFalse(unsupported.recoveryHint().contains(failed.message))
    }

    @Test fun anExpiredPairingIsNotEvidenceOfRemoteDeletionOrRetention() {
        assertTrue(UNPAIRED_LOST_BODY.contains("不代表会话已删除"))
        assertTrue(UNPAIRED_LOST_BODY.contains("重新配对"))
        assertFalse(UNPAIRED_LOST_BODY.contains("磁盘"))
        assertFalse(UNPAIRED_FIRST_BODY.contains("已删除"))
    }
}
