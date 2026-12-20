package vade.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.WindowState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme
import top.yukonga.miuix.kmp.window.LocalMiuixWindowInfo
import top.yukonga.miuix.kmp.window.MiuixCaptionBar
import top.yukonga.miuix.kmp.window.MiuixWindow
import top.yukonga.miuix.kmp.window.MiuixWindowBackgroundType
import top.yukonga.miuix.kmp.window.MiuixWindowProperties
import top.yukonga.miuix.kmp.window.WindowDraggableArea
import java.awt.Toolkit
import java.beans.PropertyChangeListener

private const val WINDOWS_HIGH_CONTRAST = "win.highContrast.on"

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun VadeDesktopWindow(
    onCloseRequest: () -> Unit,
    title: String,
    forceDark: Boolean?,
    reduceTransparency: Boolean,
    icon: Painter,
    state: WindowState,
    content: @Composable FrameWindowScope.(reduceTransparency: Boolean) -> Unit,
) {
    val dark = forceDark ?: isSystemInDarkTheme()
    val palette = remember(dark) { if (dark) darkColorScheme() else lightColorScheme() }
    val acrylicSupported = remember { MiuixWindowBackgroundType.Acrylic.isSupported() }
    val highContrast = rememberWindowsHighContrast(acrylicSupported)
    val backdrop = desktopWindowBackground(acrylicSupported, reduceTransparency, highContrast)
    val useOpaqueUi = reduceTransparency || highContrast == true

    MiuixTheme(colors = palette) {
        MiuixWindow(
            onCloseRequest = onCloseRequest,
            state = state,
            title = title,
            icon = icon,
            properties = MiuixWindowProperties.default(
                captionButtonIsDarkTheme = dark,
                backgroundIsDarkTheme = dark,
                backgroundType = backdrop,
            ),
        ) {
            val frame = this
            val captionHeight = LocalMiuixWindowInfo.current.captionBarHeight
            Column(Modifier.fillMaxSize()) {
                if (captionHeight > 0.dp) {
                    Box(Modifier.fillMaxWidth().height(captionHeight)) {
                        WindowDraggableArea()
                        MiuixCaptionBar {
                            Text(
                                text = title,
                                modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
                                style = MiuixTheme.textStyles.body2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    // The real product/profile remains in the live Compose scene. The caption-only
                    // native material path does not replace its surfaces with a simulated acrylic.
                    frame.content(useOpaqueUi)
                }
            }
        }
    }
}

internal fun desktopWindowBackground(
    acrylicSupported: Boolean,
    reduceTransparency: Boolean,
    highContrast: Boolean?,
): MiuixWindowBackgroundType =
    if (acrylicSupported && !reduceTransparency && highContrast == false) {
        MiuixWindowBackgroundType.Acrylic
    } else MiuixWindowBackgroundType.None

@Composable
private fun rememberWindowsHighContrast(acrylicSupported: Boolean): Boolean? {
    if (!acrylicSupported) return null
    val toolkit = remember { Toolkit.getDefaultToolkit() }
    var highContrast by remember(toolkit) {
        mutableStateOf(toolkit.getDesktopProperty(WINDOWS_HIGH_CONTRAST) as? Boolean)
    }
    DisposableEffect(toolkit) {
        val listener = PropertyChangeListener { highContrast = it.newValue as? Boolean }
        toolkit.addPropertyChangeListener(WINDOWS_HIGH_CONTRAST, listener)
        // Read again after registration to close the read-to-subscribe gap.
        highContrast = toolkit.getDesktopProperty(WINDOWS_HIGH_CONTRAST) as? Boolean
        onDispose { toolkit.removePropertyChangeListener(WINDOWS_HIGH_CONTRAST, listener) }
    }
    return highContrast
}
