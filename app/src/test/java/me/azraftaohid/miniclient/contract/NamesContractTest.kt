package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.UploadFile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Names are shown, requested and reported exactly as they are on the server (`INV-18`, `B-21`). */
@RunWith(Parameterized::class)
class NamesContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    // Names that start with a dot need -H.
    private val names = listOf(
        "notes.md", "a b.txt", "a  b.txt", " leading and trailing ", "q\"x.txt", "it's.txt", "back\\slash.txt",
        "100%.txt", "%22.txt", "%2F", "a+b.txt", "#1.txt", "a&b=c.txt", "what?.txt", "semi;colon:at@.txt",
        "[x]{y}|z^`.txt", "<b>.txt", "日本語.txt", "বাংলা.md", "Ünïcödé.txt", "e\u0301.txt", "😀.png", "tab\tnew\nline",
    )

    @Test
    fun `files with any name are listed and read`() {
        for (name in names) folder.root.write(name, "content of $name")

        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking {
                val connection = server.connect()
                assertEquals(names.sorted(), connection.listing.entries.map { it.name }.sorted())
                for (entry in connection.listing.entries) {
                    val content = connection.api.readFile(RemotePath.ROOT.child(entry.name), 1_000)
                    assertEquals("content of ${entry.name}", content.bytes.decodeToString())
                    // The server cannot send a line break in a header.
                    assertEquals(entry.name.replace("\n", "%0A"), content.info.name)
                }
            }
        }
    }

    @Test
    fun `folders with any name are listed and opened`() {
        for (name in names) folder.root.write("$name/inside.txt", "inside $name")

        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking {
                val connection = server.connect()
                assertEquals(names.sorted(), connection.listing.entries.map { it.name }.sorted())
                for (entry in connection.listing.entries) {
                    val path = RemotePath.ROOT.child(entry.name)
                    val listing = connection.list(path)
                    assertEquals(path to RemotePath.ROOT, listing.path to listing.root)
                    assertEquals(listOf("inside.txt"), listing.entries.map { it.name })
                    val content = connection.api.readFile(path.child("inside.txt"), 1_000)
                    assertEquals("inside ${entry.name}", content.bytes.decodeToString())
                }
            }
        }
    }

    @Test
    fun `files and folders with any name are uploaded, created and deleted`() {
        folder.root.write("files/keep")
        folder.root.write("folders/keep")
        // A header cannot hold a line break or tab. In a new folder's name, miniserve reads a backslash as a slash.
        val fileNames = names.filterNot { '\n' in it }
        val folderNames = names.filterNot { '\\' in it }

        MiniserveProcess.start(version, folder.root, "-u", "-U", "-R").use { server ->
            runBlocking {
                val api = server.connect().api
                for (name in fileNames) {
                    val file = UploadFile.of(name, "content of $name".toByteArray())
                    assertEquals(name, ChangeResult.CONFIRMED, api.upload(pathOf("files"), file))
                }
                for (name in folderNames) api.createFolder(pathOf("folders"), name)

                assertEquals((fileNames + "keep").sorted(), namesOnDisk("files"))
                assertEquals((folderNames + "keep").sorted(), namesOnDisk("folders"))
                for (name in fileNames) {
                    assertEquals("content of $name", folder.root.resolve("files/$name").readText())
                    api.delete(pathOf("files", name))
                }
                for (name in folderNames) api.delete(pathOf("folders", name))
                assertEquals(listOf("keep"), namesOnDisk("files"))
                assertEquals(listOf("keep"), namesOnDisk("folders"))
            }
        }
    }

    @Test
    fun `a folder can be the target whatever its name is`() {
        for (name in names) folder.root.write("$name/keep")

        MiniserveProcess.start(version, folder.root, "-u").use { server ->
            runBlocking {
                val api = server.connect().api
                for (name in names) {
                    assertEquals(name, ChangeResult.CONFIRMED, api.upload(pathOf(name), UploadFile.of("a", ByteArray(1))))
                    assertEquals(listOf("a", "keep"), namesOnDisk(name))
                }
            }
        }
    }

    private fun namesOnDisk(path: String): List<String> = folder.root.resolve(path).list().orEmpty().sorted()

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
