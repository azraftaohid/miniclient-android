package me.azraftaohid.miniclient.ui.editor

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.ui.MiniClientUi
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The editor in the real app: rotation, a restart by Android, and the largest text (`EDIT-05`, `INV-17`, `VIEW-03`). */
@RunWith(AndroidJUnit4::class)
class EditorRestoreTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()
    private val files = ConcurrentHashMap<String, String>()
    @Volatile private var failsUploads = false
    @Volatile private var failsReads = false
    private lateinit var original: Settings

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        files["a.txt"] = "old"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
        app.graph.servers.save(
            ServerProfile(
                SERVER_ID, "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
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

    // A server that overwrites

    private fun answer(request: RecordedRequest): MockResponse {
        val name = request.url.pathSegments.last()
        return when {
            request.method == "POST" -> if (failsUploads) MockResponse(code = 500) else upload(request)
            name.isEmpty() -> rootPage()
            failsReads -> MockResponse(code = 500)
            else -> files[name]?.let(::file) ?: MockResponse(code = 404)
        }
    }

    private fun upload(request: RecordedRequest): MockResponse {
        val body = requireNotNull(request.body).utf8()
        val name = body.substringAfter("filename=\"").substringBefore('"')
        files[name] = body.substringAfter("\r\n\r\n").substringBeforeLast("\r\n--")
        return MockResponse.Builder().code(303).setHeader("Location", requireNotNull(request.headers["Referer"])).build()
    }

    private fun rootPage(): MockResponse {
        val rows = files.keys.sorted().joinToString("") {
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

    // The screen

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun node(tag: String) = compose.onNode(hasTestTag(tag))

    private fun waitFor(tag: String) {
        compose.waitUntil(TIMEOUT) { exists(tag) }
        compose.waitForIdle()
    }

    private fun waitUntilGone(tag: String) {
        compose.waitUntil(TIMEOUT) { !exists(tag) }
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        waitFor(tag)
        node(tag).performClick()
    }

    private fun edit(name: String) {
        click("menu_$name")
        click("edit_$name")
    }

    private fun textOf(tag: String): String {
        waitFor(tag)
        return node(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    }

    private fun save() {
        node("editor_save").performClick()
        waitUntilGone("editor_status")
    }

    private fun ActivityScenario<MainActivity>.rotate(field: String = "editor_text") {
        var wasLandscape = false
        var before: MainActivity? = null
        onActivity {
            before = it
            wasLandscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            it.requestedOrientation = if (wasLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
        compose.waitUntil(TIMEOUT) {
            var isRotated = false
            onActivity {
                val isLandscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                isRotated = it !== before && isLandscape != wasLandscape
            }
            isRotated
        }
        waitFor(field)
    }

    @Test
    fun aRenamedNewFileSurvivesRotation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("folder_actions")
            click("new_file")
            waitFor("editor_text")
            node("editor_name").performTextReplacement("renamed.md")
            node("editor_text").performTextInput("never saved")
            // At once, without waiting for the draft.
            scenario.rotate()
            assertEquals("never saved", textOf("editor_text"))
            assertEquals("renamed.md", textOf("editor_name"))
            save()
            assertEquals("never saved", files["renamed.md"])
        }
    }

    @Test
    fun aNewFileThatWasSavedOnceSurvivesRotation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("folder_actions")
            click("new_file")
            waitFor("editor_text")
            node("editor_text").performTextInput("one")
            waitFor("editor_status")
            save()
            waitUntilGone("editor_name")
            assertEquals("one", files["notes.md"])
            node("editor_text").performTextReplacement("one two")
            scenario.rotate()
            assertEquals("one two", textOf("editor_text"))
        }
    }

    @Test
    fun textSurvivesRotationAfterAFailedSave() {
        failsUploads = true
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            edit("a.txt")
            waitFor("editor_text")
            node("editor_text").performTextReplacement("mine")
            node("editor_save").performClick()
            waitFor("editor_notice")
            scenario.rotate()
            assertEquals("mine", textOf("editor_text"))
            node("editor_undo").performClick()
            assertEquals("The undo history survives too", "old", textOf("editor_text"))
            assertEquals("old", files["a.txt"])
        }
    }

    @Test
    fun aFailedLoadCannotBeSaved() {
        failsReads = true
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            edit("a.txt")
            waitFor("server_error")
            node("editor_save").assertIsNotEnabled()
            scenario.recreate()
            waitFor("server_error")
            node("editor_save").assertIsNotEnabled()
            click("editor_back")
            waitFor("browse_list")
        }
    }

    @Test
    fun afterARestartTheTextReturnsAndOpeningTheFileAsks() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { MiniClientUi(app.graph) }
        edit("a.txt")
        waitFor("editor_text")
        node("editor_text").performTextReplacement("unsaved")
        val drafts = app.graph.drafts
        compose.waitUntil(TIMEOUT) {
            runBlocking { drafts.listFor(SERVER_ID) }.singleOrNull()?.document?.text == "unsaved"
        }
        val requests = server.requestCount

        restoration.emulateSavedInstanceStateRestore()
        assertEquals("unsaved", textOf("editor_text"))
        assertTrue("No question", !exists("draft_question"))
        assertEquals("The file is not read again", requests, server.requestCount)

        click("editor_back")
        click("leave_keep")
        waitFor("browse_list")
        edit("a.txt")
        click("draft_resume")
        assertEquals("unsaved", textOf("editor_text"))

        click("editor_back")
        click("leave_keep")
        edit("a.txt")
        click("draft_discard")
        assertEquals("old", textOf("editor_text"))
        click("editor_back")
        waitFor("browse_list")
        assertTrue("Nothing is left", runBlocking { drafts.listFor(SERVER_ID) }.isEmpty())
    }

    @Test
    fun theLargestTextCanBeTypedInto() {
        // 20,000 lines and 1 MiB.
        val large = (1..LINES).joinToString("") { "line $it ".padEnd(if (it <= 8_576) 52 else 51, '.') + "\n" }
        assertEquals(1024 * 1024, large.length)
        files["a.txt"] = large
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            edit("a.txt")
            val opening = longestBlockDuring { waitFor("editor_long_text") }
            waitFor("editor_gutter")
            node("editor_save").assertIsEnabled()

            node("editor_long_text").performTouchInput { click(center) }
            compose.waitUntil(TIMEOUT) { longText(scenario).second }
            val typing = longestBlockDuring {
                // Real key presses, one letter at a time.
                InstrumentationRegistry.getInstrumentation().sendStringSync("typed\n")
                compose.waitForIdle()
            }
            assertEquals(large.length + 6, longText(scenario).first.length)
            assertTrue("typed\n" in longText(scenario).first)

            val scrolling = longestBlockDuring {
                repeat(10) { node("editor_long_text").performTouchInput { swipeUp(durationMillis = 60) } }
                compose.waitForIdle()
            }
            scenario.rotate("editor_long_text")
            assertTrue("After the rotation", "typed\n" in longText(scenario).first)
            repeat(6) { node("editor_undo").performClick() }
            compose.waitForIdle()
            assertEquals("After the undo", large, longText(scenario).first)
            compose.waitUntil(TIMEOUT) {
                runBlocking { app.graph.drafts.listFor(SERVER_ID) }.single().let { it.isLoaded && !it.isDirty }
            }

            // Android shows the "not responding" dialog after 5 seconds.
            val times = "Opening: $opening ms, typing: $typing ms, scrolling: $scrolling ms"
            assertTrue(times, opening < 4_000 && typing < 1_000 && scrolling < 1_000)
        }
    }

    /** The text in Android's own field, and whether it has the focus. */
    private fun longText(scenario: ActivityScenario<MainActivity>): Pair<String, Boolean> {
        fun find(view: View): EditText? = view as? EditText
            ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        var found = "" to false
        scenario.onActivity { activity -> find(activity.window.decorView)?.let { found = it.text.toString() to it.isFocused } }
        return found
    }

    /** The longest time in milliseconds for which the main thread did not answer. */
    private fun longestBlockDuring(action: () -> Unit): Long {
        val longest = AtomicLong()
        val main = Handler(Looper.getMainLooper())
        val watcher = thread {
            try {
                while (true) {
                    val sent = SystemClock.uptimeMillis()
                    val answered = CountDownLatch(1)
                    main.post { answered.countDown() }
                    answered.await()
                    longest.accumulateAndGet(SystemClock.uptimeMillis() - sent, ::maxOf)
                    Thread.sleep(20)
                }
            } catch (_: InterruptedException) {
                // The action is over.
            }
        }
        action()
        watcher.interrupt()
        watcher.join()
        return longest.get()
    }

    private companion object {
        const val SERVER_ID = "editor-test"
        const val TIMEOUT = 20_000L
        const val LINES = 20_000
    }
}
