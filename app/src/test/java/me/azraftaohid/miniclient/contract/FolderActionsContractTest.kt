package me.azraftaohid.miniclient.contract

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.BrowseViewModel
import me.azraftaohid.miniclient.ui.browse.FolderAction
import me.azraftaohid.miniclient.ui.browse.await
import me.azraftaohid.miniclient.ui.browse.awaitLoaded
import me.azraftaohid.miniclient.ui.browse.names
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Changing a folder on the folder screen shows the result without a manual refresh (`PROT-02`, `PROT-08`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class FolderActionsContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val served by lazy { folder.newFolder("served") }
    private val app by lazy { BrowseSetup(folder.newFolder("app")) }

    @Before
    fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun stop() {
        app.close()
        Dispatchers.resetMain()
    }

    private fun BrowseViewModel.delete(name: String) {
        askToDelete(awaitLoaded().visibleEntries().single { it.name == name })
        confirmDelete()
    }

    /** Opens the server at [address], deletes a file and a folder there, and creates another folder. */
    private fun changeFolderAt(address: String, vararg options: String) {
        served.write("docs/a.txt")
        served.write("docs/old/b.txt")
        MiniserveProcess.start(version, served, "-u", "-U", "-R", *options).use { server ->
            app.save(server.access(address).address)
            val viewModel = app.open()
            assertEquals(pathOf("docs"), viewModel.awaitLoaded().path)

            viewModel.delete("a.txt")
            assertEquals(listOf("old"), viewModel.await { it.names().size == 1 && it.action == null }.names())
            assertFalse(served.resolve("docs/a.txt").exists())
            viewModel.delete("old")
            viewModel.await { it.names().isEmpty() && it.action == null }

            viewModel.askForNewFolder()
            viewModel.createFolder("new folder")
            assertEquals(listOf("new folder"), viewModel.await { it.names().size == 1 && it.action == null }.names())
            assertTrue(served.resolve("docs/new folder").isDirectory)
        }
    }

    @Test
    fun `the list refreshes when the address is a subfolder`() = changeFolderAt("docs")

    @Test
    fun `the list refreshes with a route prefix`() = changeFolderAt("pre/docs", "--route-prefix", "pre")

    @Test
    fun `a symlink waits for the user, who sees its target`() {
        val outside = folder.root.write("outside.txt")
        Files.createSymbolicLink(served.toPath().resolve("link.txt"), Path.of("../outside.txt"))
        MiniserveProcess.start(version, served, "-R", "-l").use { server ->
            app.save(server.access().address)
            val viewModel = app.open()
            viewModel.askToDelete(viewModel.awaitLoaded().visibleEntries().single())
            val entry = (viewModel.state.value.action as FolderAction.Delete).entry
            assertTrue(entry.isSymlink)
            assertEquals("../outside.txt", entry.symlinkTarget)
            viewModel.dismissAction()
            viewModel.confirmDelete()
            assertTrue(outside.exists())
        }
    }

    @Test
    fun `links use the external address and never contain a password`() {
        served.write("a b.txt")
        served.write("sub/x.txt")
        MiniserveProcess.start(
            version, served, "--auth", "me:secret", "--file-external-url", "https://cdn:key@files.example/x",
        ).use { server ->
            app.save(server.access().address, user = "me", password = "secret")
            val links = app.open().awaitLoaded().visibleEntries().associate { it.name to it.link }
            assertEquals("https://files.example/x/a%20b.txt", links["a b.txt"])
            assertEquals("${server.baseUrl}/sub/", links["sub"])
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
