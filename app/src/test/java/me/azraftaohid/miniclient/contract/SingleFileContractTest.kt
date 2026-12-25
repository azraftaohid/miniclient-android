package me.azraftaohid.miniclient.contract

import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.awaitLoaded
import me.azraftaohid.miniclient.ui.viewer.OtherContent
import me.azraftaohid.miniclient.ui.viewer.TextContent
import me.azraftaohid.miniclient.ui.viewer.ViewerState
import me.azraftaohid.miniclient.ui.viewer.ViewerViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** A server that shares one file has a preview under the file's real name (`PROT-04`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class SingleFileContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    private val app by lazy { BrowseSetup(folder.newFolder("app")) }

    @Before
    fun setMain() = Dispatchers.setMain(Dispatchers.Unconfined)

    @After
    fun stop() {
        app.close()
        Dispatchers.resetMain()
    }

    /** Opens the server like the folder screen, and then the file like its Preview button. */
    private fun preview(file: File, address: String = "", vararg options: String): ViewerState =
        MiniserveProcess.start(version, file, *options).use { server ->
            app.save(server.access(address).address)
            val browser = app.open()
            assertEquals(file.name, (browser.awaitLoaded().page as RemotePage.SingleFile).name)
            val path = browser.state.value.path ?: RemotePath.ROOT
            val previews = PreviewFolder(folder.root.resolve("preview"))
            val viewer = ViewerViewModel(
                "a", path, app.files, previews, app.servers, app.settings, app.drafts, app.transfers,
                { _, _ -> error("Not a media file") },
            ) { null }
            runBlocking { withTimeout(10_000) { viewer.state.first { !it.isLoading } } }
                .also { viewer.viewModelScope.cancel() }
        }

    @Test
    fun `a text file is shown`() {
        val state = preview(folder.root.write("My notes.rs", "fn main() {}\n"))
        assertEquals("My notes.rs", state.name)
        val content = state.content as TextContent
        assertEquals("fn main() {}\n" to "rust", content.rows.text to content.language)
    }

    @Test
    fun `viewers and a route prefix make no difference`() {
        // Upstream has no viewers.
        val options = if (version == MiniserveVersion.FORK) arrayOf("--viewers") else emptyArray()
        val state = preview(folder.root.write("notes.md", "# Title\n"), "pre", "--route-prefix", "pre", *options)
        assertEquals("notes.md" to "# Title\n", state.name to (state.content as TextContent).rows.text)
    }

    @Test
    fun `other files have their real name and type`() {
        val pdf = preview(folder.root.write("report.pdf", "%PDF-1.4\n"))
        assertEquals("report.pdf", pdf.name)
        // The JVM cannot draw it, but it was recognized and loaded.
        assertEquals("application/pdf" to 9L, (pdf.content as OtherContent).run { mimeType to size })
        val other = preview(folder.root.write("data.zip", "x"))
        assertEquals("data.zip" to OtherContent("application/zip", 1), other.name to other.content)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
