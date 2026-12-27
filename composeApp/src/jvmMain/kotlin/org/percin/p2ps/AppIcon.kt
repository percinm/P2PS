package org.percin.p2ps

import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

/** Pencere ve görev çubuğu simgesi. Paket simgeleri `composeApp/icons` klasöründedir. */
internal fun loadAppIcon(): BitmapPainter {
    val bytes = checkNotNull(object {}.javaClass.getResourceAsStream("/p2ps-icon.png")) { "p2ps-icon.png bulunamadı" }
        .use { it.readBytes() }
    return BitmapPainter(Image.makeFromEncoded(bytes).toComposeImageBitmap())
}
