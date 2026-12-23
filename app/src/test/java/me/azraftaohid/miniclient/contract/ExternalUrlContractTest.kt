package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.UploadFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** With `--file-external-url`, only the links in the page change (`B-24`, `A-17`). */
@RunWith(Parameterized::class)
class ExternalUrlContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `files are read, replaced and deleted on the server itself`() {
        folder.root.write("sub/a b.txt", "old")

        val options = arrayOf("-u", "-R", "-o", "overwrite", "--file-external-url", "http://files.example/x")
        MiniserveProcess.start(version, folder.root, *options).use { server ->
            runBlocking {
                val connection = server.connect()
                val path = pathOf("sub", "a b.txt")
                val entry = connection.list(pathOf("sub")).entries.single()
                assertEquals("a b.txt", entry.name)
                assertEquals("http://files.example/x/sub/a%20b.txt", entry.link)
                assertTrue(entry.canDelete)

                assertEquals("old", connection.api.readFile(path, 100).bytes.decodeToString())
                val file = UploadFile.of("a b.txt", "new".toByteArray())
                assertEquals(ChangeResult.CONFIRMED, connection.api.upload(pathOf("sub"), file))
                assertEquals("new", folder.root.resolve("sub/a b.txt").readText())
                connection.api.delete(path)
                assertFalse(folder.root.resolve("sub/a b.txt").exists())
            }
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
