package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Folder sizes, whether or not the server's paths have a prefix (`B-15`, `PROT-07`). */
@RunWith(Parameterized::class)
class DirSizeContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `there are no sizes unless the server calculates them`() {
        folder.root.write("sub/x.txt")

        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking { assertNull(size(server.connect(), pathOf("sub"))) }
        }
    }

    @Test
    fun `sizes work at the root`() {
        writeFolders()
        MiniserveProcess.start(version, folder.root, "--directory-size").use { server ->
            runBlocking { assertSizes(server.connect()) }
        }
    }

    @Test
    fun `sizes work with a route prefix`() {
        writeFolders()
        MiniserveProcess.start(version, folder.root, "--directory-size", "--route-prefix", "pre").use { server ->
            runBlocking { assertSizes(server.connect("pre")) }
        }
    }

    @Test
    fun `sizes work with a random route`() {
        writeFolders()
        MiniserveProcess.start(version, folder.root, "--directory-size", "--random-route").use { server ->
            runBlocking { assertSizes(server.connect(server.randomRoute())) }
        }
    }

    // Every folder has its own size. "A" shows that "%41" is not decoded twice.
    private val sizes = listOf(
        pathOf("sub") to 1, pathOf("sub", "deep") to 2, pathOf("a  b") to 3, pathOf("100%") to 4, pathOf("%41") to 5,
        pathOf("A") to 6, pathOf("a+b") to 7,
    )

    private fun writeFolders() = sizes.forEach { (path, size) ->
        folder.root.write(path.segments.joinToString("/", postfix = "/x.txt"), "x".repeat(size))
    }

    private suspend fun assertSizes(connection: Connection) {
        for ((path, size) in sizes) {
            // A folder includes the folders inside it.
            val expected = if (path == pathOf("sub")) 3 else size
            assertEquals("$path", "$expected B", size(connection, path))
        }
        assertEquals("28 B", size(connection, RemotePath.ROOT))
        assertNull(size(connection, pathOf("missing")))
    }

    private suspend fun size(connection: Connection, folder: RemotePath): String? =
        connection.api.folderSize(requireNotNull(connection.listing.sizeApiPath), folder)

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
