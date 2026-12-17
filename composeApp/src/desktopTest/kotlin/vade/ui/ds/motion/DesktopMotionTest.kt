package vade.ui.ds.motion

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopMotionTest {
    @Test fun readsOnlyClientAreaAnimationAndChecksTheReturnValue() {
        fun query(status: Int, enabled: Int) = readWindowsAnimations(MotionUser32 { action, param, result, flags ->
            assertEquals(0x1042, action)
            assertEquals(0, param)
            assertEquals(0, flags)
            assertEquals(1, result.size)
            result[0] = enabled
            status
        })
        assertNull(query(0, 1))
        assertEquals(true, query(1, 1))
        assertEquals(true, query(1, -1))
        assertEquals(false, query(1, 0))
    }

    @Test fun forceReducedWinsEvenOverAnExplicitNormalSignal() {
        for (os in listOf("Windows 11", "Linux", "Mac OS X")) {
            var calls = 0
            val source = DesktopMotionSource(true, os, { calls++; true }, { calls++; false })
            assertFalse(source.watchWindows)
            assertTrue(source.read())
            assertEquals(0, calls)
        }
    }

    @Test fun windowsFollowsBothDirectionsAndRetainsLastValueOnFailure() {
        var enabled: Boolean? = false
        var awtCalls = 0
        val source = DesktopMotionSource(false, "Windows 11", { enabled }, { awtCalls++; false })
        assertTrue(source.watchWindows)
        assertTrue(source.read())
        enabled = null
        assertTrue(source.read(previous = true))
        enabled = true
        assertFalse(source.read(previous = true))
        enabled = false
        assertTrue(source.read(previous = false))
        assertEquals(0, awtCalls)
    }

    @Test fun failedWindowsProbeFallsBackThenRecovers() {
        var unavailable = true
        val source = DesktopMotionSource(false, "Windows 10", {
            if (unavailable) throw UnsatisfiedLinkError("fixture")
            true
        }, { true })
        assertTrue(source.read())
        unavailable = false
        assertFalse(source.read(previous = true))
        assertFalse(DesktopMotionSource(false, "Windows", { null }, { null }).read())
    }

    @Test fun nonWindowsDoesNotInitializeUser32AndMissingToolkitIsSafe() {
        for (os in listOf("Linux", "Darwin", "Mac OS X", null)) {
            var calls = 0
            val source = DesktopMotionSource(false, os, { calls++; false }, { true })
            assertFalse(source.watchWindows)
            assertTrue(source.read())
            assertEquals(0, calls)
            assertFalse(DesktopMotionSource(false, os, { false }, { throw java.awt.HeadlessException() }).read())
        }
    }
}
