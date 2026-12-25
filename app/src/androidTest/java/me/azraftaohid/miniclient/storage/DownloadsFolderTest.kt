package me.azraftaohid.miniclient.storage

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferItem
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferQueue
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.transfers.UploadSources
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Files in the real Downloads folder (`INV-21`, `XFER-01`, `XFER-03`). */
@RunWith(AndroidJUnit4::class)
class DownloadsFolderTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val downloads = DownloadsFolder(resolver)

    // Part of every name, so that files of another run cannot have the same one.
    private val run = UUID.randomUUID().toString().take(8)
    private val created = mutableListOf<String>()

    @After
    fun deleteFiles() = created.forEach { resolver.delete(it.toUri(), null, null) }

    private fun create(name: String, mimeType: String = FileTypes.mimeType(name)): UnfinishedDownload =
        downloads.create(name, mimeType).also { created += it.uri }

    /** Creates a file and writes [content] to it. Returns its address. */
    private fun unfinished(name: String, content: ByteArray): String = create(name).use {
        it.write(content, content.size)
        it.uri
    }

    private fun reopen(uri: String): UnfinishedDownload = requireNotNull(downloads.open(uri))

    private class Entry(val name: String, val mimeType: String?, val folder: String?, val size: Long)

    /** What a list of all downloads shows about a file, or null if it is not in there. */
    private fun listed(uri: String): Entry? {
        val columns = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.SIZE,
        )
        val id = requireNotNull(uri.toUri().lastPathSegment)
        return resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, columns, "${MediaStore.MediaColumns._ID}=?", arrayOf(id), null,
        )?.use {
            if (it.moveToFirst()) Entry(it.getString(0), it.getString(1), it.getString(2), it.getLong(3)) else null
        }
    }

    private fun contentOf(uri: String): ByteArray =
        requireNotNull(resolver.openInputStream(uri.toUri())).use { it.readBytes() }

    /** The size that Android itself knows. Null if it shows no such file, or does not know. */
    private fun sizeColumn(uri: String): Long? =
        resolver.query(uri.toUri(), arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    private fun content(size: Int, seed: Int = 1): ByteArray = Random(seed).nextBytes(size)

    @Test
    fun aFileIsVisibleOnlyWhenItIsComplete() {
        val name = "report-$run.pdf"
        val content = content(100_000)
        val uri = unfinished(name, content)

        assertFalse(downloads.isPublished(uri))
        assertNull(listed(uri))

        downloads.publish(uri)
        assertTrue(downloads.isPublished(uri))
        val entry = requireNotNull(listed(uri))
        assertEquals(name, entry.name)
        assertEquals("application/pdf", entry.mimeType)
        assertEquals("Download/MiniClient/", entry.folder)
        assertEquals(content.size.toLong(), entry.size)
        assertArrayEquals(content, contentOf(uri))
    }

    @Test
    fun anUnfinishedFileContinuesAtItsEnd() {
        val content = content(200_000)
        val uri = unfinished("a-$run.bin", content.copyOf(70_000))

        // Android does not tell the size of an unfinished file, so it must come from the file itself.
        assertTrue("${sizeColumn(uri)}", (sizeColumn(uri) ?: 0) == 0L)
        reopen(uri).use {
            assertEquals(70_000L, it.length)
            val next = content.copyOfRange(70_000, 150_000)
            it.write(next, next.size)
            assertEquals(150_000L, it.length)
            it.sync()
        }
        reopen(uri).use {
            assertEquals(150_000L, it.length)
            // Only the first part of the array counts.
            val last = content.copyOfRange(150_000, 200_000)
            it.write(last + content(100), last.size)
        }
        downloads.publish(uri)
        assertArrayEquals(content, contentOf(uri))
        assertEquals(200_000L, listed(uri)?.size)
    }

    @Test
    fun restartingRemovesEverything() {
        val uri = unfinished("a-$run.bin", content(100_000))
        val newContent = content(30_000, seed = 2)
        reopen(uri).use {
            it.restart()
            assertEquals(0L, it.length)
            it.write(newContent, 10_000)
        }
        reopen(uri).use {
            assertEquals(10_000L, it.length)
            it.restart()
            it.write(newContent, newContent.size)
            assertEquals(30_000L, it.length)
        }
        downloads.publish(uri)
        assertArrayEquals(newContent, contentOf(uri))
    }

    @Test
    fun onlyUnfinishedFilesAreDeleted() {
        val unfinished = unfinished("a-$run.bin", content(1_000))
        downloads.deleteUnfinished(unfinished)
        assertNull(downloads.open(unfinished))
        assertFalse(downloads.isPublished(unfinished))
        // Again, and for something that never existed.
        downloads.deleteUnfinished(unfinished)
        downloads.deleteUnfinished("content://media/external/downloads/999999999")

        val published = unfinished("b-$run.bin", content(1_000))
        downloads.publish(published)
        downloads.deleteUnfinished(published)
        assertArrayEquals(content(1_000), contentOf(published))
        assertTrue(downloads.isPublished(published))
    }

    @Test
    fun aFileThatAndroidHasRemovedIsMissing() {
        val uri = unfinished("a-$run.bin", content(1_000))
        assertEquals(1, resolver.delete(uri.toUri(), null, null))

        assertNull(downloads.open(uri))
        assertFalse(downloads.isPublished(uri))
        assertTrue(errorOf { downloads.publish(uri) } is ServerError.DownloadRefused)
        // The app starts again with a new one.
        val new = unfinished("a-$run.bin", content(2_000))
        assertNotEquals(uri, new)
        downloads.publish(new)
        assertEquals("a-$run.bin", listed(new)?.name)
    }

    @Test
    fun filesOfTheSameNameStayApart() {
        val name = "same-$run.txt"
        val contents = List(3) { content(1_000, seed = it) }
        val uris = contents.map { unfinished(name, it) }
        uris.forEach(downloads::publish)

        assertEquals(name, listed(uris.first())?.name)
        assertEquals(3, uris.map { requireNotNull(listed(it)).name }.distinct().size)
        uris.zip(contents).forEach { (uri, content) -> assertArrayEquals(content, contentOf(uri)) }
    }

    @Test
    fun archivesHaveTheirType() {
        val types = mapOf("zip" to "application/zip", "tar.gz" to "application/gzip", "tar" to "application/x-tar")
        for ((extension, type) in types) {
            val name = "folder-$run.$extension"
            val uri = unfinished(name, content(100))
            downloads.publish(uri)
            assertEquals(name to type, listed(uri)?.let { it.name to it.mimeType })
        }
    }

    @Test
    fun androidDoesNotChangeNames() {
        val names = listOf(
            "Makefile-$run", "build-$run.gradle", "main-$run.kt", "notes-$run.md", "lib-$run.rs", "photo-$run.jpeg",
            "PHOTO-$run.JPG", "sound-$run.m4a", "data-$run.unknown", "two words $run.txt", "日本-$run.yaml",
        )
        for (name in names) {
            val uri = unfinished(name, content(10))
            downloads.publish(uri)
            assertEquals(name, listed(uri)?.name)
        }
    }

    private fun errorOf(block: () -> Unit): ServerError = assertThrows(ServerException::class.java) { block() }.error

    /** Takes the place of Android's own provider. It cannot open any file. */
    private class BrokenProvider(private val newEntry: () -> Uri?) : ContentProvider() {
        val deleted = mutableListOf<Uri>()

        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri? = newEntry()
        override fun getType(uri: Uri): String? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
            deleted += uri
            return 1
        }

        override fun query(
            uri: Uri,
            projection: Array<String>?,
            selection: String?,
            selectionArgs: Array<String>?,
            sortOrder: String?,
        ): Cursor? = null
    }

    @Test
    fun aRefusalIsReportedWithItsReason() {
        fun errorOfCreating(provider: BrokenProvider) =
            errorOf { DownloadsFolder(ContentResolver.wrap(provider)).create("a.txt", "text/plain") }

        val refused = errorOfCreating(BrokenProvider { null })
        assertEquals(ServerError.DownloadRefused(null), refused)
        assertEquals("Android did not store the file in the Downloads folder.", refused.message)

        val failed = errorOfCreating(BrokenProvider { error("Failed to build unique file") })
        assertEquals(ServerError.DownloadRefused("Failed to build unique file"), failed)

        // An entry for a file that cannot be written must not stay.
        val uri = "content://media/external/downloads/1".toUri()
        val provider = BrokenProvider { uri }
        val unwritable = errorOfCreating(provider) as ServerError.DownloadRefused
        assertNotNull(unwritable.reason)
        assertEquals(listOf(uri), provider.deleted)
    }

    /** Everything that a transfer needs, as `AppGraph` builds it. A second one is the app after a restart. */
    private inner class App(folder: File) {
        private val stores = JsonStore.defaultScope()
        private val work = JsonStore.defaultScope()
        private val key = SecretKeySpec(ByteArray(32), "AES")
        val servers = ServerStore(folder, folder, stores)
        private val files = RemoteFiles(servers, PasswordStore(folder, SecretBox { key }, stores), HttpClients())
        val engine = TransferEngine(TransferQueue(folder, stores), files, downloads, UploadSources(resolver), work)

        /** Waits for [event], and fails with the state of the transfers if it does not come. */
        suspend fun <T> await(event: suspend () -> T): T = withTimeoutOrNull(20_000) { event() }
            ?: throw AssertionError("Not within 20 seconds: ${engine.items.first()} ${engine.progress.value}")

        suspend fun awaitItem(condition: (TransferItem) -> Boolean): TransferItem =
            await { engine.items.first { items -> items.any(condition) } }.first(condition)

        /** Stops everything where it is, like a killed app. */
        suspend fun kill() {
            // Otherwise a transfer that writes its last state would wait for a store that has stopped.
            stores.coroutineContext.job.cancelAndJoin()
            work.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun aDownloadContinuesAfterTheAppWasKilled() {
        val content = content(3_000_000)
        val etag = "\"1:2d:3\""
        val requests = Collections.synchronizedList(mutableListOf<RecordedRequest>())
        val folder = File(context.noBackupFilesDir, "downloads-folder-test")
        folder.deleteRecursively()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val start = request.headers["Range"]?.removeSurrounding("bytes=", "-")?.toInt()
                val response = MockResponse.Builder()
                    .code(if (start == null) 200 else 206)
                    .setHeader("Content-Disposition", "attachment; filename=\"big.bin\"")
                    .setHeader("Content-Type", "application/octet-stream")
                    .setHeader("ETag", etag)
                    .body(Buffer().write(content, start ?: 0, content.size - (start ?: 0)))
                if (start == null) {
                    // Slow enough to be interrupted.
                    response.throttleBody(100_000, 100, TimeUnit.MILLISECONDS)
                } else {
                    response.setHeader("Content-Range", "bytes $start-${content.lastIndex}/${content.size}")
                }
                return response.build()
            }
        }
        server.start()
        val name = "big-$run.bin"
        try {
            runBlocking {
                withTimeout(60_000) {
                    val first = App(folder)
                    val address = ServerAddress(Scheme.HTTP, server.hostName, server.port)
                    first.servers.save(ServerProfile("a", "NAS", address, createdAt = 1))
                    val id = first.engine.download(
                        RemoteRef("a", RemotePath(listOf("big.bin"))), TransferKind.DOWNLOAD_FILE, name,
                    )
                    first.await { first.engine.progress.first { (it[id]?.bytes ?: 0) > 500_000 } }
                    val uri = requireNotNull(first.awaitItem { it.id == id }.uri)
                    created += uri
                    first.kill()
                    assertNull(listed(uri))
                    val length = reopen(uri).use { it.length }
                    assertTrue("$length", length in 500_000 until content.size)

                    val second = App(folder)
                    assertEquals(TransferState.PAUSED, second.awaitItem { it.id == id }.state)
                    second.engine.continueUnfinished()
                    val done = second.awaitItem { !it.state.isUnfinished }
                    second.kill()

                    assertEquals(done.message, TransferState.COMPLETED, done.state)
                    assertEquals(uri, done.uri)
                    assertEquals(listOf(null, "bytes=$length-"), requests.map { it.headers["Range"] })
                    assertEquals(etag, requests.last().headers["If-Range"])
                    assertEquals(name to content.size.toLong(), listed(uri)?.let { it.name to it.size })
                    assertArrayEquals(content, contentOf(uri))
                }
            }
        } finally {
            server.close()
            folder.deleteRecursively()
        }
    }
}
