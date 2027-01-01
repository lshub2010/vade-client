package vade.ui.ds.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.sun.jna.Native
import com.sun.jna.win32.StdCallLibrary
import java.awt.AWTError
import java.awt.Toolkit
import kotlinx.coroutines.delay

// Win32 BOOL and UINT are 32-bit, including on x64. No setter or registry access.
// https://learn.microsoft.com/windows/win32/api/winuser/nf-winuser-systemparametersinfow
private const val SPI_GETCLIENTAREAANIMATION = 0x1042

internal fun interface MotionUser32 : StdCallLibrary {
    fun SystemParametersInfoW(action: Int, param: Int, result: IntArray, flags: Int): Int
}

private val user32 by lazy { Native.load("user32", MotionUser32::class.java) }

internal fun readWindowsAnimations(api: MotionUser32): Boolean? {
    val output = IntArray(1)
    if (api.SystemParametersInfoW(SPI_GETCLIENTAREAANIMATION, 0, output, 0) == 0) return null
    return output[0] != 0
}

// A missing provider, denied property or headless toolkit is not a launch failure.
private inline fun <T> probe(read: () -> T): T? = try {
    read()
} catch (_: Exception) {
    null
} catch (_: LinkageError) {
    null
} catch (_: AWTError) {
    null
}

internal class DesktopMotionSource(
    private val forceReduced: Boolean = probe { System.getProperty("vade.reducedMotion") } == "true",
    osName: String? = probe { System.getProperty("os.name") },
    private val animationsEnabled: () -> Boolean? = { readWindowsAnimations(user32) },
    private val awtReduced: () -> Boolean? = {
        Toolkit.getDefaultToolkit().getDesktopProperty("awt.reduceMotion") as? Boolean
    },
) {
    val watchWindows = !forceReduced && osName?.startsWith("Windows", ignoreCase = true) == true

    fun read(previous: Boolean? = null): Boolean {
        if (forceReduced) return true
        if (watchWindows) {
            probe(animationsEnabled)?.let { return !it }
            // Avoid re-enabling animation on a transient Win32 failure.
            if (previous != null) return previous
        }
        return probe(awtReduced) ?: false
    }
}

private val LocalDesktopMotion = compositionLocalOf<Boolean?> { null }

// One cancellable observer per window, never one timer per message or control.
@Composable
internal fun DesktopMotionProvider(content: @Composable () -> Unit) {
    val source = remember { DesktopMotionSource() }
    var reduced by remember { mutableStateOf(source.read()) }
    if (source.watchWindows) {
        LaunchedEffect(source) {
            while (true) {
                delay(1_000)
                reduced = source.read(previous = reduced)
            }
        }
    }
    CompositionLocalProvider(LocalDesktopMotion provides reduced, content = content)
}

@Composable
actual fun rememberReducedMotion(): Boolean =
    LocalDesktopMotion.current ?: remember { DesktopMotionSource().read() }
