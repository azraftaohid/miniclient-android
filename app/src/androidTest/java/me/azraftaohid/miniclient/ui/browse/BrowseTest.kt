package me.azraftaohid.miniclient.ui.browse

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.ui.MiniClientUi
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The history of folders, in the real app. Every folder on the server holds the folders `d00` to `d59`. */
@RunWith(AndroidJUnit4::class)
class BrowseTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()
    private lateinit var original: Settings

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = folderPage(request.url.encodedPath)
        }
        server.start()
        // The last opened server is shown when the app starts.
        app.graph.servers.save(
            ServerProfile(
                "browse-test", "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
                createdAt = 1, lastConnectedAt = 1,
            ),
        )
    }

    @After
    fun stop() = runBlocking {
        server.close()
        deleteServers()
        app.graph.settings.update { original }
    }

    private suspend fun deleteServers() =
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }

    private fun folderPage(path: String): MockResponse = page(
        path,
        (0 until 60).map { "d%02d/".format(it) },
    )

    private fun page(path: String, entries: List<String>): MockResponse {
        val rows = entries.joinToString("") { name ->
            val kind = if (name.endsWith("/")) "directory" else "file"
            """<tr class="entry-type-$kind"><td><a class="$kind" href="$path$name">$name</a></td></tr>"""
        }
        val root = if (path == "/") "" else "<a href=\"/\">nas</a>/"
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body("<h1 class=\"title\">$root<bdi>x</bdi></h1><table><tr><th class=\"name\"></th></tr>$rows</table>")
            .build()
    }

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    /** Waits until the folder at [depth] below the root is the only one on the screen. */
    private fun waitForDepth(depth: Int) {
        compose.waitUntil(TIMEOUT) { exists(hasTestTag("crumb_$depth")) && !exists(hasTestTag("crumb_${depth + 1}")) }
        waitFor(hasTestTag("browse_list"))
    }

    private fun boundsOf(name: String): Rect {
        waitFor(hasTestTag("entry_$name"))
        return compose.onNode(hasTestTag("entry_$name")).fetchSemanticsNode().boundsInRoot
    }

    private fun scrollTo(name: String) {
        compose.onNode(hasTestTag("browse_list")).performScrollToNode(hasTestTag("entry_$name"))
        compose.waitForIdle()
    }

    /** Scrolls to a folder and opens it. Returns where its row was. */
    private fun openFolder(name: String, depth: Int): Rect {
        scrollTo(name)
        val bounds = boundsOf(name)
        click("entry_$name")
        waitForDepth(depth)
        return bounds
    }

    @Test
    fun everyWayBackRestoresTheScrollPosition() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForDepth(0)
            val atRoot = openFolder("d40", depth = 1)
            val atFirst = openFolder("d50", depth = 2)
            compose.onNode(hasTestTag("crumb_1")).assertHeightIsAtLeast(48.dp)

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitForDepth(1)
            assertEquals("Back", atFirst, boundsOf("d50"))

            click("entry_d50")
            waitForDepth(2)
            click("browse_up")
            waitForDepth(1)
            assertEquals("Up", atFirst, boundsOf("d50"))

            click("entry_d50")
            waitForDepth(2)
            click("crumb_0")
            waitForDepth(0)
            assertEquals("Breadcrumb", atRoot, boundsOf("d40"))
            // The root, d40, and d40/d50 three times. Going back never loads.
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun tappingBrowseAtTheRootScrollsToTheTopWithoutARequest() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForDepth(0)
            scrollTo("d45")
            val requests = server.requestCount
            click("nav_browse")
            waitFor(hasTestTag("entry_d00"))
            assertEquals(requests, server.requestCount)

            openFolder("d30", depth = 1)
            click("nav_browse")
            waitForDepth(0)
            waitFor(hasTestTag("entry_d30"))
            assertEquals(requests + 1, server.requestCount)
        }
    }

    @Test
    fun clearingTheFilterShowsEverythingAgain() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForDepth(0)
            val requests = server.requestCount
            val field = hasTestTag("filter_field")
            fun waitForAll() {
                waitFor(hasTestTag("entry_d00"))
                scrollTo("d59")
            }

            click("filter_toggle")
            waitFor(field)
            compose.onNode(field).performTextInput("d5")
            compose.waitUntil(TIMEOUT) { !exists(hasTestTag("entry_d00")) }
            waitFor(hasTestTag("entry_d50"))
            compose.onNode(field).performTextReplacement("")
            waitForAll()

            compose.onNode(field).performTextInput("nothing")
            waitFor(hasTestTag("browse_empty"))
            click("filter_clear")
            waitForAll()
            assertEquals(requests, server.requestCount)
        }
    }

    @Test
    fun theOpenFolderSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitForDepth(0)
            openFolder("d40", depth = 1)
            scrollTo("d35")
            val before = boundsOf("d35")
            val requests = server.requestCount
            scenario.recreate()
            waitForDepth(1)
            assertEquals(before, boundsOf("d35"))
            assertEquals("Rotation must not load again", requests, server.requestCount)
        }
    }

    @Test
    fun theOpenFolderReturnsFromSavedState() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MiniClientUi(app.graph) }
        waitForDepth(0)
        val atRoot = openFolder("d40", depth = 1)
        scrollTo("d35")
        val before = boundsOf("d35")
        restoration.emulateSavedInstanceStateRestore()
        waitForDepth(1)
        assertEquals(before, boundsOf("d35"))
        waitFor(hasTestTag("nav_browse") and isSelected())
        waitFor(hasContentDescription("Up one folder"))
        click("browse_up")
        waitForDepth(0)
        assertEquals(atRoot, boundsOf("d40"))
    }

    @Test
    fun itemDensityChangesRowHeightKeepsScrollAndSyncsWithSettings() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForDepth(0)
            scrollTo("d35")
            val requestsBefore = server.requestCount
            val defaultHeight = boundsOf("d35").height

            click("sort_button")
            waitFor(hasTestTag("density_compact"))
            waitFor(hasTestTag("density_default"))
            waitFor(hasTestTag("density_comfortable"))
            compose.onNode(hasTestTag("density_default")).assertIsSelected()

            click("density_compact")
            waitFor(hasTestTag("entry_d35"))
            assertFalse("Switching density must not jump back to top", exists(hasTestTag("entry_d00")))
            compose.onNode(hasTestTag("entry_d35")).assertHeightIsAtLeast(48.dp)
            val compactHeight = boundsOf("d35").height
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.settings.settings.first().browseDensity == BrowseDensity.COMPACT }
            }

            click("sort_button")
            waitFor(hasTestTag("density_compact") and isSelected())
            click("density_comfortable")
            waitFor(hasTestTag("entry_d35"))
            assertFalse("Switching density must not jump back to top", exists(hasTestTag("entry_d00")))
            val comfortableHeight = boundsOf("d35").height
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.settings.settings.first().browseDensity == BrowseDensity.COMFORTABLE }
            }

            assertTrue(
                "Expected compact ($compactHeight) < default ($defaultHeight) < comfortable ($comfortableHeight)",
                compactHeight < defaultHeight && defaultHeight < comfortableHeight,
            )
            assertEquals("Switching density must not reload the folder", requestsBefore, server.requestCount)

            click("entry_d35")
            waitForDepth(1)

            click("nav_settings")
            waitFor(hasTestTag("settings_list"))
            compose.onNode(hasTestTag("settings_list")).performScrollToNode(hasTestTag("density_comfortable"))
            waitFor(hasTestTag("density_comfortable") and isSelected())

            compose.onNode(hasTestTag("settings_list")).performScrollToNode(hasTestTag("density_compact"))
            click("density_compact")
            waitFor(hasTestTag("density_compact") and isSelected())
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.settings.settings.first().browseDensity == BrowseDensity.COMPACT }
            }

            click("nav_browse")
            waitForDepth(1)
            assertEquals(compactHeight, boundsOf("d01").height, 1f)
            click("sort_button")
            waitFor(hasTestTag("density_compact") and isSelected())
        }
    }

    @Test
    fun hideDotfilesTogglesWithoutReloadShowsEmptyStateAndSyncsWithSettings() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (val path = request.url.encodedPath) {
                "/" -> page(path, listOf("docs/", "only-dots/", ".git/", ".env", "readme.txt"))
                "/docs/" -> page(path, listOf("guide.txt"))
                "/only-dots/" -> page(path, listOf(".secret/", ".hidden"))
                else -> MockResponse(code = 404)
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForDepth(0)
            waitFor(hasTestTag("entry_.env"))
            waitFor(hasTestTag("entry_.git"))
            waitFor(hasTestTag("entry_readme.txt"))
            val requestsBefore = server.requestCount

            // Root has 2 dotfiles; SortMenu shows the count and toggling hides them without reloading.
            click("sort_button")
            waitFor(hasTestTag("hide_dotfiles") and hasText("Hide dotfiles (2)"))
            compose.onNode(hasTestTag("hide_dotfiles")).assertIsNotSelected()

            click("hide_dotfiles")
            compose.waitUntil(TIMEOUT) {
                !exists(hasTestTag("entry_.env")) && !exists(hasTestTag("entry_.git"))
            }
            waitFor(hasTestTag("entry_readme.txt"))
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.settings.settings.first().hideDotfiles }
            }
            assertEquals("Hiding dotfiles must not reload the folder", requestsBefore, server.requestCount)

            // Toggling off restores dotfiles without reloading.
            click("sort_button")
            waitFor(hasTestTag("hide_dotfiles") and hasText("Hide dotfiles (2)") and isSelected())
            click("hide_dotfiles")
            waitFor(hasTestTag("entry_.env"))
            waitFor(hasTestTag("entry_.git"))
            compose.waitUntil(TIMEOUT) {
                runBlocking { !app.graph.settings.settings.first().hideDotfiles }
            }
            assertEquals("Showing dotfiles must not reload the folder", requestsBefore, server.requestCount)

            // Enable again, then open a dotfile-only subfolder to verify the hidden-dotfiles empty state.
            click("sort_button")
            waitFor(hasTestTag("hide_dotfiles") and isNotSelected())
            click("hide_dotfiles")
            compose.waitUntil(TIMEOUT) { !exists(hasTestTag("entry_.env")) }
            assertEquals(requestsBefore, server.requestCount)

            click("entry_only-dots")
            waitForDepth(1)
            waitFor(hasTestTag("browse_empty") and hasText("2 hidden dotfiles in this folder."))

            // Subfolder with no dotfiles shows plain "Hide dotfiles" without a count.
            click("browse_up")
            waitForDepth(0)
            click("entry_docs")
            waitForDepth(1)
            waitFor(hasTestTag("entry_guide.txt"))
            click("sort_button")
            waitFor(hasTestTag("hide_dotfiles") and hasText("Hide dotfiles") and isSelected())
            // Close the menu by clicking an already-selected sort option, then return to root.
            click("sort_name")
            click("browse_up")
            waitForDepth(0)

            // Two-way sync with Settings: Settings reflects Browse's toggle, and toggling there updates Browse.
            click("nav_settings")
            waitFor(hasTestTag("settings_list"))
            compose.onNode(hasTestTag("settings_list")).performScrollToNode(hasTestTag("hide_dotfiles"))
            waitFor(hasTestTag("hide_dotfiles"))
            compose.onNode(hasTestTag("hide_dotfiles")).assertIsOn()

            click("hide_dotfiles")
            compose.onNode(hasTestTag("hide_dotfiles")).assertIsOff()
            compose.waitUntil(TIMEOUT) {
                runBlocking { !app.graph.settings.settings.first().hideDotfiles }
            }

            click("nav_browse")
            waitForDepth(0)
            waitFor(hasTestTag("entry_.env"))
            waitFor(hasTestTag("entry_.git"))
            click("sort_button")
            waitFor(hasTestTag("hide_dotfiles") and hasText("Hide dotfiles (2)") and isNotSelected())
            click("sort_name")

            click("nav_settings")
            waitFor(hasTestTag("settings_list"))
            compose.onNode(hasTestTag("settings_list")).performScrollToNode(hasTestTag("hide_dotfiles"))
            click("hide_dotfiles")
            compose.onNode(hasTestTag("hide_dotfiles")).assertIsOn()
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.settings.settings.first().hideDotfiles }
            }

            click("nav_browse")
            waitForDepth(0)
            compose.waitUntil(TIMEOUT) {
                !exists(hasTestTag("entry_.env")) && !exists(hasTestTag("entry_.git"))
            }
            click("sort_button")
            waitFor(hasTestTag("hide_dotfiles") and hasText("Hide dotfiles (2)") and isSelected())
        }
    }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
