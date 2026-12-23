package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.FileInfo
import me.azraftaohid.miniclient.protocol.ServerPage
import me.azraftaohid.miniclient.protocol.serverErrorOf
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Reading files, and telling them apart from pages (`B-12` to `B-14`, `INV-19`). */
@RunWith(Parameterized::class)
class FileReadContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val client = OkHttpClient()

    // Upstream has no viewers.
    private val viewers = if (version == MiniserveVersion.FORK) arrayOf("--viewers") else emptyArray()

    private val files = mapOf(
        "binary.bin" to ByteArray(100_000) { (it * 31 % 256).toByte() },
        "empty.txt" to ByteArray(0),
        "latin1.txt" to byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()),
        "notes.md" to "# Title\r\n\r\n<b>text</b>\r\n".toByteArray(),
        "main.rs" to "fn main() {}\n".toByteArray(),
        "page.html" to "<h1>Page</h1>".toByteArray(),
        "no extension" to "plain".toByteArray(),
    )

    private fun writeFiles() = files.forEach { (name, bytes) -> folder.root.resolve(name).writeBytes(bytes) }

    @Test
    fun `files arrive unchanged, also from a server with viewers`() {
        writeFiles()

        MiniserveProcess.start(version, folder.root, *viewers).use { server ->
            runBlocking {
                val api = server.connect().api
                for ((name, bytes) in files) {
                    val content = api.readFile(pathOf(name), bytes.size.toLong())
                    assertArrayEquals(name, bytes, content.bytes)
                    assertEquals(name to bytes.size.toLong(), content.info.name to content.info.size)
                    assertNotNull(name, content.info.etag)
                    assertEquals(content.info, api.fileInfo(pathOf(name)))
                }
            }
            if (version == MiniserveVersion.FORK) {
                // Otherwise this test would not show that the app avoids the viewers.
                get(server, "/notes.md").use { assertNull(it.header("Content-Disposition")) }
            }
        }
    }

    @Test
    fun `the size is known even if the server compresses`() {
        val text = "compressible ".repeat(1_000)
        folder.root.write("a.txt", text)

        MiniserveProcess.start(version, folder.root, "-C").use { server ->
            get(server, "/a.txt").use {
                assertEquals("gzip", it.header("Content-Encoding"))
                assertNull(it.header("Content-Length"))
            }
            runBlocking {
                val api = server.connect().api
                val content = api.readFile(pathOf("a.txt"), 100_000)
                assertEquals(text, content.bytes.decodeToString())
                assertEquals(text.length.toLong(), content.info.size)
                assertEquals(text.length.toLong(), api.fileInfo(pathOf("a.txt")).size)
            }
        }
    }

    @Test
    fun `only files have a content disposition`() {
        writeFiles()
        folder.root.write("sub/x.txt")

        MiniserveProcess.start(version, folder.root).use { server ->
            for (name in files.keys) {
                get(server, "/${pathOf(name).encode()}").use { assertNotNull(name, it.header("Content-Disposition")) }
            }
            for (path in listOf("/", "/sub/", "/missing")) {
                get(server, path).use { assertNull(path, it.header("Content-Disposition")) }
            }
        }
    }

    @Test
    fun `anything but a complete file is an error`() {
        folder.root.write("a.txt", "1234")
        folder.root.write("sub/x.txt")
        folder.root.write("site/index.html")

        // With an index page, a folder without a slash redirects to a file (INV-19).
        MiniserveProcess.start(version, folder.root, "--index", "index.html").use { server ->
            val api = server.api()
            for (name in listOf("sub", "site")) {
                assertEquals(name, ServerError.NotAFile, serverErrorOf { api.readFile(pathOf(name), 1_000) })
                assertEquals(name, ServerError.NotAFile, serverErrorOf { api.fileInfo(pathOf(name)) })
            }
            assertEquals(ServerError.NotFound, serverErrorOf { api.readFile(pathOf("missing"), 1_000) })
            assertEquals(ServerError.NotFound, serverErrorOf { api.fileInfo(pathOf("missing")) })
            assertEquals(ServerError.TooLarge(3), serverErrorOf { api.readFile(pathOf("a.txt"), 3) })
            assertEquals(4, runBlocking { api.readFile(pathOf("a.txt"), 4) }.bytes.size)
        }
    }

    @Test
    fun `an address can lead to a file or a website`() {
        folder.root.write("site/index.html", "<h1>Site</h1>")
        folder.root.write("site/notes.md")

        MiniserveProcess.start(version, folder.root, "--index", "index.html", *viewers).use { server ->
            runBlocking {
                val site = server.api("site").openAddress()
                assertEquals("index.html", (site as ServerPage.Website).info.name)
                assertEquals("notes.md", fileAt(server, "site/notes.md").name)
                // Only the folder with an index page is a website.
                assertEquals(listOf("site"), server.connect().listing.entries.map { it.name })
            }
        }
    }

    @Test
    fun `a server can share a single file`() {
        val files = listOf(
            folder.root.write("My notes.md", "# Title\n"),
            folder.root.write("report.pdf", "%PDF-1.4\n"),
        )
        for (file in files) {
            for (options in listOf(emptyList(), viewers.toList()).distinct()) {
                MiniserveProcess.start(version, file, *options.toTypedArray()).use { server ->
                    runBlocking {
                        val info = fileAt(server, "")
                        assertEquals(file.name to file.length(), info.name to info.size)
                        val content = server.api().readFile(RemotePath.ROOT, 1_000)
                        assertEquals(file.readText(), content.bytes.decodeToString())
                    }
                }
            }
        }
    }

    private suspend fun fileAt(server: MiniserveProcess, path: String): FileInfo {
        val page = server.api(path).openAddress()
        assertTrue("$page", page is ServerPage.File)
        return (page as ServerPage.File).info
    }

    /** Asks like a browser. Setting the header keeps OkHttp from hiding the compression. */
    private fun get(server: MiniserveProcess, path: String): Response {
        val request = Request.Builder().url(server.baseUrl + path).header("Accept-Encoding", "gzip").build()
        return client.newCall(request).execute()
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
