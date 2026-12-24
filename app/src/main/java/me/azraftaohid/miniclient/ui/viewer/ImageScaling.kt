package me.azraftaohid.miniclient.ui.viewer

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Larger images can be impossible to draw. */
internal const val MAX_IMAGE_SIDE = 4096

/** The size of something with these proportions that just fits into the limits. Each side has at least one pixel. */
internal fun fitInto(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
    // One factor for both sides keeps the proportions (`VIEW-04`).
    val factor = minOf(maxWidth.toDouble() / width, maxHeight.toDouble() / height)
    return (width * factor).roundToInt().coerceIn(1, maxWidth) to (height * factor).roundToInt().coerceIn(1, maxHeight)
}

/** Reads an image, and makes it smaller if a side is longer than [MAX_IMAGE_SIDE]. Returns null if it cannot be read. */
internal fun decodeImageOrNull(bytes: ByteArray): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val size = info.size
        if (size.width > MAX_IMAGE_SIDE || size.height > MAX_IMAGE_SIDE) {
            val (width, height) = fitInto(size.width, size.height, MAX_IMAGE_SIDE, MAX_IMAGE_SIDE)
            decoder.setTargetSize(width, height)
        }
    }
} catch (_: IOException) {
    null
}
