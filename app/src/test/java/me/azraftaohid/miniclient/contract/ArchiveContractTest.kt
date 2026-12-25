package me.azraftaohid.miniclient.contract

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.runInTime
import me.azraftaohid.miniclient.transfers.TransferItem
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferSetup
import me.azraftaohid.miniclient.transfers.TransferState
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Folders as archives, and archives that the server could not finish (`B-11`, `N-5`, `INV-21`). */
@RunWith(Parameterized::class)
class ArchiveContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val served by lazy { folder.newFolder("served") }
    private val app by lazy { TransferSetup(folder.newFolder("app")) }

    private val random = Random(1).nextBytes(300_000)

    @After
    fun stop() = app.close()

    private fun serve(vararg options: String, block: suspend CoroutineScope.() -> Unit) =
        MiniserveProcess.start(version, served, *options).use { server ->
            runInTime {
                app.addServer(server.access().address)
                block()
            }
        }

    private suspend fun downloadFolder(name: String, kind: TransferKind): TransferItem =
        app.awaitEnd(app.download(pathOf(name), kind))

    private fun published(name: String): File = app.downloads.published.single { it.name == name }

    private fun writeGoodFolder() {
        served.write("docs/notes ü.txt", "some notes")
        served.write("docs/sub/random.bin").writeBytes(random)
    }

    /** The files in a `.zip`, by their path. */
    private fun unzip(file: File): Map<String, ByteArray> = ZipFile(file).use { zip ->
        zip.entries().asSequence().filterNot { it.isDirectory }
            .associate { entry -> entry.name to zip.getInputStream(entry).use { it.readBytes() } }
    }

    private fun assertHoldsGoodFolder(tar: ByteArray) {
        assertEquals("Not made of complete blocks", 0, tar.size % 512)
        // In this encoding, every byte is one character.
        val text = tar.toString(Charsets.ISO_8859_1)
        for (part in listOf("docs/sub/random.bin", "some notes", random.toString(Charsets.ISO_8859_1))) {
            assertTrue(part.take(30), part in text)
        }
    }

    @Test
    fun `every format arrives complete and with its own type`() {
        writeGoodFolder()
        serve(*ALL_FORMATS) {
            for (kind in KINDS) {
                val item = downloadFolder("docs", kind)
                assertEquals("$kind", TransferState.COMPLETED to null, item.state to item.message)
            }
            val types = mapOf(
                "docs.zip" to "application/zip", "docs.tar.gz" to "application/gzip", "docs.tar" to "application/x-tar",
            )
            assertEquals(types, app.downloads.mimeTypes.toMap())
            assertEquals(types.keys, app.downloads.published.map { it.name }.toSet())

            val files = unzip(published("docs.zip"))
            assertEquals(setOf("docs/notes ü.txt", "docs/sub/random.bin"), files.keys)
            assertEquals("some notes", files.getValue("docs/notes ü.txt").decodeToString())
            assertArrayEquals(random, files["docs/sub/random.bin"])
            assertHoldsGoodFolder(published("docs.tar").readBytes())
            assertHoldsGoodFolder(GZIPInputStream(published("docs.tar.gz").inputStream()).use { it.readBytes() })
        }
    }

    @Test
    fun `the root and an empty folder can be downloaded too`() {
        writeGoodFolder()
        check(served.resolve("empty").mkdir())
        serve(*ALL_FORMATS) {
            for (kind in KINDS) {
                val root = app.awaitEnd(app.download(RemotePath.ROOT, kind, name = "NAS"))
                assertEquals("$kind", TransferState.COMPLETED to null, root.state to root.message)
                val empty = downloadFolder("empty", kind)
                assertEquals("$kind", TransferState.COMPLETED to null, empty.state to empty.message)
            }
            assertEquals(
                setOf("served/docs/notes ü.txt", "served/docs/sub/random.bin"), unzip(published("NAS.zip")).keys,
            )
            assertEquals(emptySet<String>(), unzip(published("empty.zip")).keys)
        }
    }

    @Test
    fun `a broken link in the folder makes the archive fail instead of leaving a part of it`() {
        served.write("broken/a.txt")
        served.write("broken/random.bin").writeBytes(random)
        Files.createSymbolicLink(served.resolve("broken/link").toPath(), Path.of("missing"))
        serve(*ALL_FORMATS) {
            for (kind in listOf(TransferKind.DOWNLOAD_ZIP, TransferKind.DOWNLOAD_TAR_GZ)) {
                val item = downloadFolder("broken", kind)
                assertEquals(TransferState.FAILED to ServerError.BrokenArchive.message, item.state to item.message)
                assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
            }
            // Nothing in this one shows that files are missing. The menu has to say so (S-25).
            assertEquals(TransferState.COMPLETED, downloadFolder("broken", TransferKind.DOWNLOAD_TAR).state)
        }
    }

    @Test
    fun `the page of a folder is not saved as an archive`() {
        served.write("site/index.html", "<h1>Site</h1>")
        serve(*ALL_FORMATS, "--index", "index.html") {
            for (kind in KINDS) {
                val item = downloadFolder("site", kind)
                assertEquals("$kind", TransferState.FAILED to ServerError.NotAFile.message, item.state to item.message)
            }
            assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        }
    }

    @Test
    fun `a server without archives says so`() {
        writeGoodFolder()
        serve {
            for (kind in KINDS) {
                val item = downloadFolder("docs", kind)
                assertEquals("$kind", TransferState.FAILED, item.state)
                assertTrue("${item.message}", "Archive creation is disabled" in item.message.orEmpty())
            }
            assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        }
    }

    companion object {
        private val ALL_FORMATS = arrayOf("-r", "-g", "-z")
        private val KINDS =
            listOf(TransferKind.DOWNLOAD_ZIP, TransferKind.DOWNLOAD_TAR_GZ, TransferKind.DOWNLOAD_TAR)

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
