package me.azraftaohid.miniclient.ui.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The pages of an open PDF. Android can draw only one at a time, so they wait for each other. */
internal class PdfPages private constructor(
    private val file: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    private val mutex = Mutex()
    private var isClosed = false

    val count: Int = renderer.pageCount

    /** Draws a page as large as it fits into the limits. Returns null if it is damaged, or this was closed. */
    suspend fun render(index: Int): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock { if (isClosed) null else renderOrNull(index) }
    }

    private fun renderOrNull(index: Int): Bitmap? = try {
        renderer.openPage(index).use { page ->
            val (width, height) = fitInto(page.width, page.height, MAX_WIDTH, MAX_HEIGHT)
            createBitmap(width, height).also { bitmap ->
                // Pages have no background of their own.
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Waits for the page that is being drawn. */
    suspend fun close() = mutex.withLock {
        if (isClosed) return@withLock
        isClosed = true
        renderer.close()
        file.close()
    }

    companion object {
        const val MAX_WIDTH = 2_200
        const val MAX_HEIGHT = 3_200

        /** Returns null if the file is damaged, has no pages or needs a password. */
        fun openOrNull(file: File): PdfPages? {
            var descriptor: ParcelFileDescriptor? = null
            val pages = try {
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                PdfPages(descriptor, PdfRenderer(descriptor)).takeIf { it.count > 0 }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            if (pages == null) descriptor?.close()
            return pages
        }
    }
}
