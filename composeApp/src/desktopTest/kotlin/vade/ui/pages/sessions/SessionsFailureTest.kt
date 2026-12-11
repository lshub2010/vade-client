package vade.ui.pages.sessions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import vade.ui.protocol.VadeException

/**
 * `sessionsFailureOf`：异常 → `SessionsState.Failed` 的分类。
 *
 * 这张表决定横幅上的图标与按钮：`-32601` 是「core 太老，重试永远不会好」，
 * `NOT_FOUND` 只有在 message 是 `unknown method` 时才算不支持 —— 单纯的资源不存在
 * 必须仍然画成可重试的读失败。这条边界错了，用户会对着一个永远失败的按钮一直点。
 */
class SessionsFailureTest {

    @Test
    fun jsonRpcMethodNotFoundIsUnsupportedAndNotRetryable() {
        val failed = sessionsFailureOf(VadeException("-32601", "Method not found"))
        assertEquals(FailureKind.Unsupported, failed.kind)
        assertFalse(failed.retryable, "方法不存在，重试永远不会变好")
        assertEquals("Method not found", failed.message)
    }

    @Test
    fun notFoundWithUnknownMethodMarkerIsAlsoUnsupported() {
        val failed = sessionsFailureOf(
            VadeException("NOT_FOUND", "unknown method 'session/list'"),
        )
        assertEquals(FailureKind.Unsupported, failed.kind)
        assertFalse(failed.retryable)
        assertEquals("unknown method 'session/list'", failed.message)
    }

    @Test
    fun aPlainNotFoundResourceIsAReadFailure() {
        val failed = sessionsFailureOf(VadeException("NOT_FOUND", "session 's-1' does not exist"))
        assertEquals(FailureKind.Read, failed.kind, "资源不存在 ≠ 方法不存在")
        assertTrue(failed.retryable, "NOT_FOUND 走 NeedsReconnect 桶，重连是有意义的重试")
    }

    @Test
    fun timeoutIsRetryableReadFailure() {
        val failed = sessionsFailureOf(VadeException("TIMEOUT", "core 在 10s 内没有回包"))
        assertEquals(FailureKind.Read, failed.kind)
        assertTrue(failed.retryable)
        assertEquals("core 在 10s 内没有回包", failed.message)
    }

    @Test
    fun permissionDenialAsksForUserActionNotRetry() {
        val failed = sessionsFailureOf(VadeException("PERMISSION_DENIED", "no access"))
        assertEquals(FailureKind.Read, failed.kind)
        assertFalse(failed.retryable, "需要用户操作 → 不给重试按钮")
    }

    @Test
    fun protocolMismatchIsFatal() {
        val failed = sessionsFailureOf(VadeException("PROTOCOL_MISMATCH", "core 版本不匹配"))
        assertFalse(failed.retryable)
        assertEquals(FailureKind.Read, failed.kind)
    }

    @Test
    fun c04UnsupportedIsNotTheSameAsMethodMissing() {
        // C-04 的 `UNSUPPORTED` 是「这个参数/能力不被支持」，不是 RPC 方法缺失。
        val failed = sessionsFailureOf(VadeException("UNSUPPORTED", "feature off"))
        assertEquals(FailureKind.Read, failed.kind)
        assertFalse(failed.retryable, "UNSUPPORTED 落在 NeedsUserAction 桶")
    }

    @Test
    fun arbitraryThrowableFallsBackToRetryableReadFailure() {
        val failed = sessionsFailureOf(RuntimeException("socket blew up"))
        assertEquals(FailureKind.Read, failed.kind)
        assertTrue(failed.retryable, "非协议异常取最温和的默认：可重试")
        assertEquals("socket blew up", failed.message)
    }

    @Test
    fun throwableWithoutAMessageStillHasAStableMessage() {
        val failed = sessionsFailureOf(RuntimeException())
        assertEquals("RuntimeException", failed.message, "不许把 null 漏进 UI 文案")
    }

    @Test
    fun exceptionWithEmptyMessageUsesTheCode() {
        val failed = sessionsFailureOf(VadeException("INTERNAL", ""))
        assertEquals("INTERNAL", failed.message)
    }

    @Test
    fun failuresAreNeverEmptyOrSwallowed() {
        // 构造上就不存在「失败 → 空列表」的捷径：返回值只可能是 Failed。
        val failed = sessionsFailureOf(IllegalStateException("x"))
        assertTrue(failed.message.isNotEmpty())
    }
}
