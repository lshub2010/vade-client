package vade.ui

import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/** Artwork shared by the desktop window and its notification icon, including packaged installs. */
internal object DesktopBrand {
    val image: BufferedImage by lazy {
        checkNotNull(javaClass.getResourceAsStream("/vade/brand/launcher.png")).use { stream ->
            // ImageIO.read(InputStream) normally creates a temporary file. The bundled icon
            // should also work in a read-only installation without a writable temp directory.
            val reader = ImageIO.getImageReadersByFormatName("PNG").next()
            try {
                MemoryCacheImageInputStream(stream).use { input ->
                    reader.input = input
                    reader.read(0)
                }
            } finally {
                reader.dispose()
            }
        }
    }
}
