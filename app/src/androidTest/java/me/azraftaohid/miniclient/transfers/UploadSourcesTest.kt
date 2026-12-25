package me.azraftaohid.miniclient.transfers

import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import me.azraftaohid.miniclient.storage.DownloadsFolder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Reading files that belong to other apps (`XFER-02`). */
@RunWith(AndroidJUnit4::class)
class UploadSourcesTest {

    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val sources = UploadSources(resolver)

    @Test
    fun aFileIsReadThroughItsAddress() {
        val name = "upload-${UUID.randomUUID()}.txt"
        val content = ByteArray(100_000) { it.toByte() }
        val downloads = DownloadsFolder(resolver)
        val uri = downloads.create(name, "text/plain").use {
            it.write(content, content.size)
            it.uri
        }
        try {
            downloads.publish(uri)
            // Nobody has given lasting access to this one, as with the photo picker.
            sources.keepAccess(uri)
            val details = sources.detailsOf(uri)
            assertEquals(name to content.size.toLong(), details.name to details.size)
            assertArrayEquals(content, sources.open(uri).use { it.readBytes() })
            sources.releaseAccess(uri)
        } finally {
            resolver.delete(uri.toUri(), null, null)
        }
    }

    @Test
    fun aFileThatIsGoneHasNoDetails() {
        for (uri in listOf("content://media/external/downloads/999999999", "content://no.such.app/1")) {
            sources.keepAccess(uri)
            assertNull(sources.detailsOf(uri).name)
            assertNull(sources.detailsOf(uri).size)
            assertThrows(Exception::class.java) { sources.open(uri).close() }
            sources.releaseAccess(uri)
        }
    }
}
