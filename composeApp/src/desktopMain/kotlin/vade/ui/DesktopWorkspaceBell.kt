package vade.ui

import java.awt.Color
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import javax.swing.Timer
import vade.ui.app.SystemDelivery
import vade.ui.app.WorkspaceBell

/** Swing/Compose Desktop events run on the EDT. A single transient icon is owned by the signed-in UI. */
internal class DesktopWorkspaceBell(private val window: Frame) : WorkspaceBell {
    private var tray: SystemTray? = null
    private var icon: TrayIcon? = null
    private var timeout: Timer? = null

    override fun status(): SystemDelivery = try {
        if (!GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) SystemDelivery.Available
        else SystemDelivery.Unsupported
    } catch (_: Exception) { SystemDelivery.Unsupported }

    override fun ask(done: (SystemDelivery) -> Unit) = done(status())

    override fun notify(title: String, body: String, activate: () -> Unit) {
        if (!window.isDisplayable || status() != SystemDelivery.Available) return
        dismiss()
        try {
            val owner = SystemTray.getSystemTray()
            val badge = TrayIcon(window.iconImages.firstOrNull() ?: mark(), title).apply { isImageAutoSize = true }
            badge.addActionListener {
                if (icon !== badge || !window.isDisplayable) return@addActionListener
                dismiss()
                window.extendedState = window.extendedState and Frame.ICONIFIED.inv()
                window.toFront()
                window.requestFocus()
                activate()
            }
            owner.add(badge)
            tray = owner
            icon = badge
            timeout = Timer(30_000) { if (icon === badge) dismiss() }.apply { isRepeats = false; start() }
            badge.displayMessage(title, body, TrayIcon.MessageType.INFO)
        } catch (_: Exception) { dismiss() }
    }

    override fun dismiss() {
        timeout?.stop()
        timeout = null
        val old = icon
        icon = null
        if (old != null) runCatching { tray?.remove(old) }
        tray = null
    }

    private fun mark(): BufferedImage {
        val image = BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB)
        val graphics = image.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            graphics.color = Color(0x2655C9)
            graphics.fillRoundRect(1, 1, 46, 46, 16, 16)
            graphics.color = Color.WHITE
            graphics.stroke = java.awt.BasicStroke(5f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
            graphics.drawPolyline(intArrayOf(12, 24, 33), intArrayOf(14, 35, 19), 3)
            graphics.fillOval(32, 9, 6, 6)
        } finally { graphics.dispose() }
        return image
    }
}
