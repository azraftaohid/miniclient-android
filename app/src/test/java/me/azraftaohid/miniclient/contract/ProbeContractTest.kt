package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.serverErrorOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Folders and files are told apart without loading them (`B-22`). */
@RunWith(Parameterized::class)
class ProbeContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `folders and files are told apart`() {
        writeFiles()
        MiniserveProcess.start(version, folder.root).use { server -> assertProbes(server, "") }
    }

    @Test
    fun `the route prefix makes no difference`() {
        writeFiles()
        MiniserveProcess.start(version, folder.root, "--route-prefix", "pre").use { server ->
            assertProbes(server, "pre")
        }
    }

    @Test
    fun `a folder with an index page is still a folder`() {
        writeFiles()
        MiniserveProcess.start(version, folder.root, "--index", "index.html").use { server -> assertProbes(server, "") }
    }

    private fun writeFiles() {
        folder.root.write("a  b/index.html")
        folder.root.write("sub/x.txt")
        folder.root.write("a.txt")
    }

    private fun assertProbes(server: MiniserveProcess, address: String) {
        val api = server.api(address)
        runBlocking {
            assertTrue(api.isFolder(pathOf("sub")))
            assertTrue(api.isFolder(pathOf("a  b")))
            assertFalse(api.isFolder(pathOf("a.txt")))
            assertFalse(api.isFolder(pathOf("a  b", "index.html")))
        }
        assertEquals(ServerError.NotFound, serverErrorOf { api.isFolder(pathOf("missing")) })
        assertEquals(ServerError.NotFound, serverErrorOf { api.isFolder(pathOf("sub", "missing")) })
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
