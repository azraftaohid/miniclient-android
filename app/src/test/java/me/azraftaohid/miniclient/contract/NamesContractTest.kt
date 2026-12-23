package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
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

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
