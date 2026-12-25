package me.azraftaohid.miniclient.contract

import java.io.File
import kotlinx.coroutines.CoroutineScope
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.runInTime
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferSetup
import me.azraftaohid.miniclient.transfers.TransferState
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Downloads of files and pages from every kind of address (`B-12` to `B-14`, `INV-18`, `INV-19`). */
@RunWith(Parameterized::class)
class DownloadContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val served by lazy { folder.newFolder("served") }
    private val app by lazy { TransferSetup(folder.newFolder("app")) }

    // Upstream has no viewers.
    private val viewers = if (version == MiniserveVersion.FORK) arrayOf("--viewers") else emptyArray()

    @After
    fun stop() = app.close()

    /** @param address the path of the server's address, encoded and without a slash at the start */
    private fun serve(
        vararg options: String,
        shared: File = served,
        address: String = "",
        user: String = "",
        password: String = "",
        block: suspend CoroutineScope.() -> Unit,
    ) = MiniserveProcess.start(version, shared, *options).use { server ->
        runInTime {
            app.addServer(server.access(address).address, user = user, password = password)
            block()
        }
    }

    private suspend fun assertCompletes(id: String) =
        assertEquals(TransferState.COMPLETED to null, app.awaitEnd(id).run { state to message })

    private suspend fun assertFails(id: String, error: ServerError) =
        assertEquals(TransferState.FAILED to error.message, app.awaitEnd(id).run { state to message })

    private fun published(name: String): File = app.downloads.published.single { it.name == name }

    @Test
    fun `files arrive unchanged, also from a server that compresses and has viewers`() {
        val files = mapOf(
            "notes.md" to "# Title\r\n\r\n<b>text</b>\r\n".toByteArray(),
            "main.rs" to "fn main() {}\n".repeat(10_000).toByteArray(),
            "page.html" to "<h1>Page</h1>".toByteArray(),
            "latin1.txt" to byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()),
            "empty.txt" to ByteArray(0),
        )
        for ((name, bytes) in files) served.resolve(name).writeBytes(bytes)
        serve("-C", *viewers) {
            for ((name, bytes) in files) {
                val item = app.awaitEnd(app.download(pathOf(name)))
                assertEquals(name, TransferState.COMPLETED to null, item.state to item.message)
                assertEquals(name, bytes.size.toLong(), item.size)
                assertArrayEquals(name, bytes, published(name).readBytes())
            }
            assertEquals("text/markdown", app.downloads.mimeTypes["notes.md"])
        }
    }

    @Test
    fun `files with any name are downloaded`() {
        val names = listOf(
            "a  b.txt", " leading.txt", "q\"x\".txt", "it's.txt", "back\\slash.txt", "100%.txt", "%22.txt", "a+b.txt",
            "a#b.txt", "a&b=c.txt", "a?b.txt", "semi;colon.txt", "日本語.txt", "বাংলা.md", "é.txt", "😀.png",
        )
        for (name in names) served.write("folder $name/$name", "content of $name")
        serve {
            for (id in names.map { app.download(pathOf("folder $it", it)) }) assertCompletes(id)
            assertEquals(names.sorted(), app.downloads.published.map { it.name }.sorted())
            for (name in names) assertEquals("content of $name", published(name).readText())
        }
    }

    @Test
    fun `a password, a route prefix and an address below the root work`() {
        served.write("sub/a.txt", "a")
        served.write("b.txt", "b")
        val options = arrayOf("--route-prefix", "pre", "--auth", "me:secret pä", "-z")
        serve(*options, address = "pre/sub", user = "me", password = "secret pä") {
            // Paths start at the root of the server, even if the address is below it.
            assertCompletes(app.download(pathOf("sub", "a.txt")))
            assertCompletes(app.download(pathOf("b.txt")))
            assertCompletes(app.download(pathOf("sub"), TransferKind.DOWNLOAD_ZIP))
            assertEquals("a" to "b", published("a.txt").readText() to published("b.txt").readText())
            assertEquals(listOf("a.txt", "b.txt", "sub.zip"), app.downloads.published.map { it.name })
        }
    }

    @Test
    fun `a wrong or missing password is reported`() {
        served.write("a.txt")
        serve("--auth", "me:secret") {
            assertFails(app.download(pathOf("a.txt")), ServerError.PasswordRequired)
        }
        serve("--auth", "me:secret", user = "me", password = "wrong") {
            assertFails(app.download(pathOf("a.txt")), ServerError.WrongPassword)
        }
        assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
    }

    @Test
    fun `the file of a server that shares nothing else is downloaded`() {
        val file = served.write("My notes.md", "# Title\n")
        serve(*viewers, shared = file) {
            assertCompletes(app.download(RemotePath.ROOT, name = "My notes.md"))
            assertEquals("# Title\n", published("My notes.md").readText())
        }
    }

    @Test
    fun `the page of a website is downloaded, whether the address or a folder leads to it`() {
        served.write("site/index.html", "<h1>Site</h1>")
        serve("--index", "index.html") {
            assertCompletes(app.download(pathOf("site"), TransferKind.DOWNLOAD_PAGE, "folder.html"))
        }
        serve("--index", "index.html", address = "site") {
            assertCompletes(app.download(RemotePath.ROOT, TransferKind.DOWNLOAD_PAGE, "address.html"))
        }
        for (name in listOf("folder.html", "address.html")) assertEquals("<h1>Site</h1>", published(name).readText())
        assertEquals(setOf("text/html"), app.downloads.mimeTypes.values.toSet())
    }

    @Test
    fun `folders and missing files fail`() {
        served.write("sub/a.txt")
        serve {
            assertFails(app.download(pathOf("sub")), ServerError.NotAFile)
            assertFails(app.download(pathOf("missing.txt")), ServerError.NotFound)
            assertEquals(emptyList<File>(), app.downloads.published + app.downloads.unfinished)
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
