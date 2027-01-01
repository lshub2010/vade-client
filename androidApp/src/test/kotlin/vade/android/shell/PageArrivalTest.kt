package vade.android.shell

import org.junit.Assert.*
import org.junit.Test
import vade.android.design.tokens.VadeTokens

class PageArrivalTest {
    private val tokens = VadeTokens.light()
    private val home = PageAddress(0, 0)
    private val chat = PageAddress(0, 1)
    private val settings = PageAddress(3, 0)

    @Test fun noEntranceOnStartupSameSessionDepthOrKeyboard() {
        assertNull(pagePlan(null, settings, tokens, false, false, false))
        // A title, unread count, or the actual conversation can change at depth 1.
        assertNull(pagePlan(chat, PageAddress(0, 1), tokens, false, false, false))
        assertNull(pagePlan(chat, home, tokens, true, false, false))
        assertNull(pagePlan(home, settings, tokens, true, true, false))
    }

    @Test fun everyTabPairUsesItsPhysicalDirectionAndFixedTravel() {
        for (a in 0..3) for (b in 0..3) {
            if (a == b) continue
            val from = PageAddress(a, if (a == 0) 1 else 0)
            val to = PageAddress(b, 0)
            val ltr = pagePlan(from, to, tokens, false, false, false)!!
            val rtl = pagePlan(from, to, tokens, false, false, true)!!
            assertTrue(ltr.changesTab)
            assertEquals(if (b > a) tokens.spacing.space20 else -tokens.spacing.space20, ltr.start.offset)
            assertEquals(-ltr.start.offset, rtl.start.offset)
            assertTrue(ltr.duration in 1 until 300)
        }
    }

    @Test fun aPopIsShorterAndShallowerThanAPush() {
        for (tab in 0..3) {
            val start = PageAddress(tab, 0)
            val nested = PageAddress(tab, if (tab == 0) 1 else 2)
            val push = pagePlan(start, nested, tokens, false, false, false)!!
            val pop = pagePlan(nested, start, tokens, false, false, false)!!
            assertFalse(push.changesTab)
            assertTrue(pop.start.offset < tokens.metrics.zero)
            assertTrue(push.start.offset > -pop.start.offset)
            assertTrue(pop.duration < push.duration)
        }
    }

    @Test fun aDeepLinkDoesNotStackTwoPageAnimations() {
        val profileChild = PageAddress(3, 1)
        assertNull(pagePlan(home, settings, tokens, false, false, false, nested = true))
        assertNull(pagePlan(settings, profileChild, tokens, false, false, false, nested = true, parentMoving = true))
        assertNotNull(pagePlan(settings, profileChild, tokens, false, false, false, nested = true))
    }

    @Test fun reducedMotionNeverTranslatesAndNeverStartsBlank() {
        for (rtl in listOf(false, true)) {
            val reduced = pagePlan(settings, home, tokens, false, true, rtl)!!
            assertEquals(tokens.metrics.zero, reduced.start.offset)
            assertTrue(reduced.start.opacity > .5f && reduced.start.opacity < 1f)
            assertEquals(tokens.motion.fastMs, reduced.duration)
        }
    }

    @Test fun rapidRetargetPreservesInkAndContinuingTravelWithoutReversingAcrossTheScreen() {
        val first = pagePlan(home, PageAddress(1, 0), tokens, false, false, false)!!
        val partial = first.start.remaining(.35f)
        val forward = pagePlan(PageAddress(1, 0), settings, tokens, false, false, false, interrupted = partial)!!
        val reverse = pagePlan(PageAddress(1, 0), home, tokens, false, false, false, interrupted = partial)!!
        assertEquals(partial, forward.start)
        assertEquals(partial.opacity, reverse.start.opacity, .0001f)
        assertEquals(tokens.metrics.zero, reverse.start.offset)
        val end = forward.start.remaining(1f)
        assertEquals(1f, end.opacity, .0001f)
        assertEquals(tokens.metrics.zero, end.offset)
        assertTrue(forward.duration < first.duration)
    }
}
