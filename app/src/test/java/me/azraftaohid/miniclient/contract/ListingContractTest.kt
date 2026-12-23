package me.azraftaohid.miniclient.contract

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.ArchiveFormat
import me.azraftaohid.miniclient.protocol.Listing
import me.azraftaohid.miniclient.protocol.ListingEntry
import me.azraftaohid.miniclient.protocol.serverErrorOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** What the app reads from folder pages, for the launch options in Blueprint section 5.2. */
@RunWith(Parameterized::class)
class ListingContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the root is found from any folder`() {
        folder.root.write("sub/deep/x.txt")

        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking {
                assertRoot(server, RemotePath.ROOT)
                assertEquals("/__miniserve_internal/api", server.connect().listing.sizeApiPath)
            }
        }
    }

    @Test
    fun `the root includes the route prefix`() {
        folder.root.write("sub/deep/x.txt")

        MiniserveProcess.start(version, folder.root, "--route-prefix", "pre").use { server ->
            runBlocking {
                assertRoot(server, pathOf("pre"))
                assertEquals("/pre/__miniserve_internal/api", server.connect("pre").listing.sizeApiPath)
                assertEquals(ServerError.NotFound, serverErrorOf { server.api().openAddress() })
            }
        }
    }

    @Test
    fun `the root includes the random route`() {
        folder.root.write("sub/deep/x.txt")

        MiniserveProcess.start(version, folder.root, "--random-route").use { server ->
            runBlocking {
                val route = server.randomRoute()
                assertRoot(server, pathOf(route))
                // The API is outside the route (B-15).
                assertEquals("/__miniserve_internal/api", server.connect(route).listing.sizeApiPath)
            }
        }
    }

    /** Checks the folder `sub/deep`, both as the address itself (`PROT-08`) and when opened from the root (`B-4`). */
    private suspend fun assertRoot(server: MiniserveProcess, root: RemotePath) {
        for (location in listOf(RemotePath.ROOT, pathOf("sub"), pathOf("sub", "deep"))) {
            val address = RemotePath(root.segments + location.segments).encode()
            val connection = server.connect(address)
            assertEquals(address, root to location, connection.listing.let { it.root to it.path })

            val top = connection.list(RemotePath.ROOT)
            assertEquals(root to RemotePath.ROOT, top.root to top.path)
            assertEquals(listOf("sub"), top.entries.map { it.name })

            val deep = connection.list(pathOf("sub", "deep"))
            assertEquals(root to pathOf("sub", "deep"), deep.root to deep.path)
            assertEquals(listOf("x.txt"), deep.entries.map { it.name })
        }
    }

    @Test
    fun `entries have the details that the page shows`() {
        folder.root.write("file.txt", "123")
        folder.root.write("sub/x.txt")

        MiniserveProcess.start(version, folder.root, "-t", "My files").use { server ->
            runBlocking {
                // The list was requested with sort parameters, which must not end up in shared links.
                val listing = server.connect().list(RemotePath.ROOT)
                assertEquals("My files", listing.title)

                val file = listing.entry("file.txt")
                assertFalse(file.isFolder)
                assertEquals("3 B", file.size)
                assertEquals("${server.baseUrl}/file.txt", file.link)
                val dateAndTime = Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d.*""")
                assertTrue(file.modified, dateAndTime.matches(file.modified.orEmpty()))
                assertNotNull(file.modifiedAgo)

                val sub = listing.entry("sub")
                assertTrue(sub.isFolder)
                assertNull(sub.size)
                assertEquals("${server.baseUrl}/sub/", sub.link)
            }
        }
    }

    @Test
    fun `nothing is offered that the server does not allow`() {
        folder.root.write("README.md")

        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking {
                val listing = server.connect().listing
                assertFalse(listing.canUpload || listing.canCreateFolder || listing.canDelete)
                assertFalse(listing.entries.any { it.canDelete })
                assertEquals(emptyList<String>(), listing.acceptedUploads)
                assertEquals(emptySet<ArchiveFormat>(), listing.archiveFormats)
                assertNull(listing.readmeName)
            }
        }
    }

    @Test
    fun `everything that the server allows is offered`() {
        folder.root.write("ReadMe.TXT")

        MiniserveProcess.start(version, folder.root, "-u", "-U", "-R", "-r", "-g", "-z", "--readme").use { server ->
            runBlocking {
                val listing = server.connect().listing
                assertTrue(listing.canUpload && listing.canCreateFolder && listing.canDelete)
                assertTrue(listing.entries.single().canDelete)
                assertEquals(emptyList<String>(), listing.acceptedUploads)
                assertEquals(ArchiveFormat.entries.toSet(), listing.archiveFormats)
                assertEquals("ReadMe.TXT", listing.readmeName)
            }
        }
    }

    @Test
    fun `changes can be limited to a folder, a type and a format`() {
        folder.root.write("sub/x.txt")

        val options = arrayOf("-u", "sub", "-R", "sub", "-U", "-m", "image", "-m", "video", "-r")
        MiniserveProcess.start(version, folder.root, *options).use { server ->
            runBlocking {
                val connection = server.connect()
                val root = connection.listing
                assertFalse(root.canUpload || root.canCreateFolder || root.canDelete)
                assertFalse(root.entries.any { it.canDelete })
                assertEquals(setOf(ArchiveFormat.TAR), root.archiveFormats)

                val sub = connection.list(pathOf("sub"))
                assertTrue(sub.canUpload && sub.canCreateFolder && sub.canDelete)
                assertTrue(sub.entries.single().canDelete)
                assertEquals(listOf("image/*", "video/*"), sub.acceptedUploads)
            }
        }
    }

    @Test
    fun `accepted types can be file extensions`() {
        MiniserveProcess.start(version, folder.root, "-u", "-M", ".txt,.md", "-g").use { server ->
            runBlocking {
                val listing = server.connect().listing
                assertEquals(listOf(".txt", ".md"), listing.acceptedUploads)
                assertEquals(setOf(ArchiveFormat.TAR_GZ), listing.archiveFormats)
            }
        }
    }

    @Test
    fun `links are marked only if the server is asked to`() {
        folder.root.write("sub/x.txt")
        link("to file", "sub/x.txt")
        link("to folder", "sub")

        MiniserveProcess.start(version, folder.root, "-l").use { server ->
            runBlocking {
                val listing = server.connect().listing
                val links = listing.entries.filter { it.isSymlink }
                    .associate { it.name to (it.isFolder to it.symlinkTarget) }
                assertEquals(mapOf("to file" to (false to "sub/x.txt"), "to folder" to (true to "sub")), links)
                assertFalse(listing.entry("sub").isSymlink)
            }
        }
        // The app cannot know about links here (B-16).
        MiniserveProcess.start(version, folder.root).use { server ->
            runBlocking {
                val listing = server.connect().listing
                assertEquals(setOf("sub", "to file", "to folder"), listing.entries.map { it.name }.toSet())
                assertFalse(listing.entries.any { it.isSymlink || it.symlinkTarget != null })
            }
        }
    }

    @Test
    fun `a server without listings answers not found`() {
        MiniserveProcess.start(version, folder.root, "-I").use { server ->
            assertEquals(ServerError.NotFound, serverErrorOf { server.api().openAddress() })
        }
    }

    private fun link(name: String, target: String) {
        Files.createSymbolicLink(folder.root.toPath().resolve(name), Path.of(target))
    }

    private fun Listing.entry(name: String): ListingEntry = entries.single { it.name == name }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
