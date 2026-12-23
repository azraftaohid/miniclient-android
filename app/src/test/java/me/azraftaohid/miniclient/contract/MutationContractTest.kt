package me.azraftaohid.miniclient.contract

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.protocol.serverErrorOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** New folders and deletes (`B-3`, `B-16`, `B-18`, `B-19`). */
@RunWith(Parameterized::class)
class MutationContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `folders and files are created and deleted at their own place`() {
        val served = folder.newFolder("served")
        for (prefix in listOf("", "pre")) {
            served.write("sub/a.txt")
            served.write("sub/deep/b.txt")
            served.write("a.txt")
            val options = arrayOf("-u", "-U", "-R") + if (prefix.isEmpty()) emptyArray() else arrayOf("--route-prefix", prefix)
            MiniserveProcess.start(version, served, *options).use { server ->
                runBlocking {
                    // The address is a subfolder, so its path must not be mixed up with the root (PROT-08).
                    val api = server.connect("$prefix/sub").api

                    api.createFolder(pathOf("sub"), "new  folder")
                    assertTrue(served.resolve("sub/new  folder").isDirectory)

                    api.delete(pathOf("sub", "a.txt"))
                    assertFalse(served.resolve("sub/a.txt").exists())
                    assertTrue(served.resolve("a.txt").exists())

                    api.delete(pathOf("sub"))
                    assertEquals(listOf("a.txt"), served.list()?.toList())
                }
            }
        }
    }

    @Test
    fun `a name that exists is refused before anything is sent`() {
        folder.root.write("sub/x.txt")
        folder.root.write("file")

        MiniserveProcess.start(version, folder.root, "-u", "-U").use { server ->
            val api = server.api()
            for (name in listOf("sub", "file")) {
                assertEquals(ServerError.NameTaken(name), serverErrorOf { api.createFolder(RemotePath.ROOT, name) })
            }
        }
    }

    @Test
    fun `a folder is never created under another name`() {
        MiniserveProcess.start(version, folder.root, "-u", "-U").use { server ->
            val api = server.api()
            for (name in listOf("a\\b", "a/b", "..", "")) {
                assertEquals(ServerError.InvalidName(name), serverErrorOf { api.createFolder(RemotePath.ROOT, name) })
            }
            // Without -H, the server refuses this itself.
            val error = serverErrorOf { api.createFolder(RemotePath.ROOT, ".hidden") }
            assertEquals(400, (error as ServerError.Http).status)
            assertEquals(emptyList<String>(), folder.root.list()?.toList())
        }
    }

    @Test
    fun `an item that is already gone counts as deleted`() {
        folder.root.write("a.txt")

        MiniserveProcess.start(version, folder.root, "-u", "-R").use { server ->
            runBlocking {
                val api = server.connect().api
                assertTrue(folder.root.resolve("a.txt").delete())
                api.delete(pathOf("a.txt"))
            }
        }
    }

    @Test
    fun `a delete that the server refuses is an error`() {
        folder.root.write("a.txt")
        folder.root.write("sub/x.txt")

        MiniserveProcess.start(version, folder.root, "-R", "sub").use { server ->
            val error = serverErrorOf { server.api().delete(pathOf("a.txt")) }
            assertEquals(ServerError.Http(403, "Remove not allowed to this directory"), error)
        }
        // Without -R there is no such address.
        MiniserveProcess.start(version, folder.root).use { server ->
            val error = runCatching { runBlocking { server.api().delete(pathOf("a.txt")) } }.exceptionOrNull()
            assertTrue("$error", error is ServerException)
        }
        assertTrue(folder.root.resolve("a.txt").exists())
    }

    @Test
    fun `deleting a symlink deletes what it points to`() {
        val served = folder.newFolder("served")
        val outside = folder.root.write("outside.txt")
        val link = served.toPath().resolve("link.txt")
        Files.createSymbolicLink(link, Path.of("../outside.txt"))

        MiniserveProcess.start(version, served, "-R", "-l").use { server ->
            runBlocking {
                val connection = server.connect()
                assertTrue(connection.listing.entries.single().isSymlink)
                connection.api.delete(pathOf("link.txt"))
            }
        }
        // This is why the app warns before (OD-19).
        assertFalse(outside.exists())
        assertTrue(Files.exists(link, LinkOption.NOFOLLOW_LINKS))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
