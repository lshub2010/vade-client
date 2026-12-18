package vade.ui

import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/** Artwork shared by the desktop window and its notification icon, including packaged installs. */
internal object DesktopBrand {
    val image: BufferedImage by lazy {
        checkNotNull(javaClass.getResourceAsStream("/vade/brand/launcher.png")).use {
            checkNotNull(ImageIO.read(it)) { "Invalid Vade application icon" }
        }
    }
}
