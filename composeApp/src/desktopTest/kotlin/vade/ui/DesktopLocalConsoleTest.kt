package vade.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class DesktopLocalConsoleTest {
    @Test fun localShellExecutesOnlyAnExplicitLineAndCanBeCleared() = runBlocking {
        val console = DesktopLocalConsole(this)
        try {
            withContext(Dispatchers.Main) { console.start() }
            withTimeout(8_000) {
                while (!withContext(Dispatchers.Main) { console.view.active }) delay(25)
            }
            withContext(Dispatchers.Main) {
                assertFalse(console.submit("echo first\necho second"))
                assertTrue(console.submit("echo vade-console-smoke"))
            }
            withTimeout(8_000) {
                while (!withContext(Dispatchers.Main) {
                    console.view.text.lineSequence().any { it.trim() == "vade-console-smoke" }
                }) delay(25)
            }
        } finally {
            withContext(Dispatchers.Main) { console.stop(clear = true) }
        }
        withContext(Dispatchers.Main) { assertEquals(ConsoleView(), console.view) }
    }

    @Test fun controlsCannotBecomeActionsOrReappearAtChunkBoundaries() {
        val filter = ConsoleOutputFilter()
        assertEquals("before", filter.filter("before\u001b["))
        assertEquals("text", filter.filter("31mtext\u001b]0;fake title"))
        assertEquals("\nsafe", filter.filter("\u0007\r\ns\u202eafe"))
    }

    @Test fun plainUnicodeAndLineBreaksArePreserved() {
        assertEquals("目录 🎛\t两列\n", ConsoleOutputFilter().filter("目录 🎛\t两列\r\n"))
    }
}
