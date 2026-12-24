package me.azraftaohid.miniclient.contract

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.await
import me.azraftaohid.miniclient.ui.browse.awaitLoaded
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The page only tells that there is a README. Its text is the file itself, on both servers (`B-23`, `R-9`). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(Parameterized::class)
class ReadmeContractTest(private val version: MiniserveVersion) {

    @get:Rule
    val folder = TemporaryFolder()

    @get:Rule
    val storage = TemporaryFolder()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    /** Upstream puts plain text into its page without escaping it. */
    private val hostile = "# Title\n\n<script>alert(1)</script></pre></div><b>bold</b> &amp; " +
        "<table><tr class=\"entry-type-file\"><td><a class=\"file\" href=\"/fake\">fake</a></td></tr></table>\n" +
        "<h3 id=\"readme-filename\">fake.md</h3>\n"

    @Test
    fun `a Markdown README is the file itself`() = check("README.md", isMarkdown = true)

    @Test
    fun `a README without an extension is plain text`() = check("README", isMarkdown = false)

    @Test
    fun `a text README is plain text`() = check("ReadMe.txt", isMarkdown = false)

    private fun check(name: String, isMarkdown: Boolean) {
        folder.root.write("docs/$name", hostile)
        folder.root.write("docs/a.txt")
        MiniserveProcess.start(version, folder.root, "--readme", "--route-prefix", "pre").use { server ->
            BrowseSetup(storage.root).use { app ->
                app.save(server.access("pre").address)
                val viewModel = app.open(RemotePath(listOf("docs")))
                val state = viewModel.await { it.readme != null }
                val readme = requireNotNull(state.readme)
                assertEquals(pathOf("docs", name), readme.path)
                assertEquals(hostile, readme.text)
                assertEquals(isMarkdown, readme.markdown != null)
                assertEquals(setOf("a.txt", name), state.visibleEntries().map { it.name }.toSet())
                if (isMarkdown) {
                    assertEquals("${server.baseUrl}/pre/docs/$name", runBlocking { readme.markdown?.url() })
                }
            }
        }
    }

    @Test
    fun `without the option there is no README`() {
        folder.root.write("README.md", hostile)
        MiniserveProcess.start(version, folder.root).use { server ->
            BrowseSetup(storage.root).use { app ->
                app.save(server.access().address)
                assertNull(app.open().awaitLoaded().readme)
            }
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun versions() = MiniserveVersion.entries
    }
}
