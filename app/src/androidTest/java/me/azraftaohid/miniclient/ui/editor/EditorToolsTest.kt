package me.azraftaohid.miniclient.ui.editor

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
import me.azraftaohid.miniclient.storage.Settings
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

/** The symbol bar, find and replace, word wrap and the preview in the real app, for both kinds of text field. */
@RunWith(AndroidJUnit4::class)
class EditorToolsTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()
    private lateinit var original: Settings

    private val texts = mapOf(
        "a.md" to "# Title\n\n" + (1..200).joinToString("") { "line $it needle ${"wide ".repeat(30)}\n" },
        "large.txt" to (1..3_000).joinToString("") { "line $it needle ${"wide ".repeat(30)}\n" },
    )

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.url.pathSegments.last()
                return if (name.isEmpty()) rootPage() else texts[name]?.let(::file) ?: MockResponse(code = 404)
            }
        }
        server.start()
        app.graph.servers.save(
            ServerProfile(
                "tools-test", "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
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

    private fun rootPage(): MockResponse {
        val rows = texts.keys.joinToString("") {
            """<tr class="entry-type-file"><td><a class="file" href="/$it">$it</a></td></tr>"""
        }
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body(
                "<h1 class=\"title\"><bdi>x</bdi></h1><div class=\"toolbar\"><form id=\"file_submit\"></form></div>" +
                    "<table><tr><th class=\"name\"></th></tr>$rows</table>",
            )
            .build()
    }

    private fun file(text: String) = MockResponse.Builder()
        .setHeader("Content-Type", "text/plain")
        .setHeader("Content-Disposition", "inline; filename=\"a\"")
        .body(text)
        .build()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun node(tag: String) = compose.onNode(hasTestTag(tag))

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        node(tag).performClick()
    }

    private fun edit(name: String) {
        click("menu_$name")
        click("edit_$name")
    }

    private fun waitForCount(text: String) =
        waitFor(hasTestTag("editor_find_count") and hasText(text, substring = true))

    private fun shortText() =
        node("editor_text").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun <T> longText(scenario: ActivityScenario<MainActivity>, read: (EditText) -> T): T {
        fun find(view: View): EditText? = view as? EditText
            ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        var result: Result<T>? = null
        scenario.onActivity { result = runCatching { read(checkNotNull(find(it.window.decorView))) } }
        return checkNotNull(result).getOrThrow()
    }

    @Test
    fun theToolsWorkInAShortText() {
        val text = texts.getValue("a.md")
        ActivityScenario.launch(MainActivity::class.java).use {
            edit("a.md")
            click("editor_menu")
            click("editor_find")
            waitFor(hasTestTag("editor_find_field"))
            node("editor_find_field").performTextInput("needle")
            waitForCount("1 / 200")
            click("editor_find_previous")
            waitForCount("200 / 200")
            node("editor_replace_field").performTextInput("pin")
            click("editor_replace_all")
            waitForCount("Replaced 200 occurrences")
            assertEquals(text.replace("needle", "pin"), shortText())
            click("editor_undo")
            waitForCount("/ 200")
            assertEquals(text, shortText())
            click("editor_find_close")

            click("editor_menu")
            click("editor_wrap")
            compose.waitForIdle()
            node("symbol_$").performScrollTo().performClick()
            compose.waitForIdle()
            // The undo has brought the selected match back, and the symbol replaces it.
            val changed = text.replaceAfterLast("needle", "").removeSuffix("needle") + "$" + text.substringAfterLast("needle")
            assertEquals(changed, shortText())

            click("editor_tab_preview")
            waitFor(hasTestTag("editor_preview"))
            waitFor(hasTestTag("markdown_view"))
            click("editor_tab_edit")
            waitFor(hasTestTag("editor_text"))
            assertEquals(changed, shortText())
        }
    }

    @Test
    fun theToolsWorkInALongText() {
        val text = texts.getValue("large.txt")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            edit("large.txt")
            waitFor(hasTestTag("editor_long_text"))
            click("editor_menu")
            click("editor_find")
            waitFor(hasTestTag("editor_find_field"))
            node("editor_find_field").performTextInput("needle")
            waitForCount("1 / 3000")
            click("editor_find_previous")
            waitForCount("3000 / 3000")
            assertTrue("It scrolled to the match", longText(scenario) { (it.parent.parent as View).scrollY } > 10_000)
            assertEquals("needle", longText(scenario) { it.text.substring(it.selectionStart, it.selectionEnd) })

            for (wraps in listOf(true, false)) {
                click("editor_menu")
                click("editor_wrap")
                compose.waitForIdle()
                assertEquals(wraps, longText(scenario) { it.lineCount > 5_000 })
            }

            node("editor_replace_field").performTextInput("pin")
            click("editor_replace_all")
            waitForCount("Replaced 3000 occurrences")
            assertEquals(text.replace("needle", "pin"), longText(scenario) { it.text.toString() })
            click("editor_undo")
            compose.waitForIdle()
            assertEquals(text, longText(scenario) { it.text.toString() })
            node("editor_undo").assertExists()
            click("symbol_{")
            compose.waitForIdle()
            assertFalse(text == longText(scenario) { it.text.toString() })
        }
    }

    private companion object {
        const val TIMEOUT = 20_000L
    }
}
