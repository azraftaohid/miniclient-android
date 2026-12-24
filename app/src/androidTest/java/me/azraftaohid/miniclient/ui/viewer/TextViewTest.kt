package me.azraftaohid.miniclient.ui.viewer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

/** The largest text that the app shows, in the real app (`VIEW-03`, `INV-23`). */
@RunWith(AndroidJUnit4::class)
class TextViewTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var original: Settings

    /** 4 MiB in 65,536 lines of 64 characters. Three of them have the word that is searched. */
    private val largeText = (1..LINES).joinToString("") { line ->
        val word = if (line in listOf(10, 40_000, LINES)) "Needle" else "hay"
        "val line$line = \"$word\" // ".padEnd(63, '.') + "\n"
    }

    /** One line, like a minified script. */
    private val longLine = "x".repeat(1_000_000) + "Needle" + "y".repeat(1_000_000)

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.url.encodedPath
                return when (request.url.encodedPath) {
                    "/" -> rootPage()
                    "/large.kt" -> file(largeText)
                    "/long.js" -> file(longLine)
                    else -> MockResponse(code = 404)
                }
            }
        }
        server.start()
        app.graph.servers.save(
            ServerProfile(
                "text-test", "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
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
        val rows = listOf("large.kt", "long.js").joinToString("") {
            """<tr class="entry-type-file"><td><a class="file" href="/$it">$it</a></td></tr>"""
        }
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body("<h1 class=\"title\"><bdi>x</bdi></h1><table><tr><th class=\"name\"></th></tr>$rows</table>")
            .build()
    }

    /** Slow enough that a second request would be sent if anything asked for one. */
    private fun file(text: String) = MockResponse.Builder()
        .setHeader("Content-Type", "text/plain")
        .setHeader("Content-Disposition", "inline; filename=\"a\"")
        .headersDelay(500, TimeUnit.MILLISECONDS)
        .body(text)
        .build()

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) { exists(matcher) }
        compose.waitForIdle()
    }

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    /** The count is part of the text field, so it is merged with it for screen readers. */
    private fun waitForCount(text: String) {
        val count = hasTestTag("find_count") and hasText(text)
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(count, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun assertRowIsVisible(row: Int) {
        waitFor(hasTestTag("row_$row"))
        compose.onNode(hasTestTag("row_$row")).assertIsDisplayed()
    }

    private fun contentRequests(path: String) = requests.count { it == path }

    @Test
    fun theLargestFileIsReadOnceAndSearched() {
        assertEquals(4 * 1024 * 1024, largeText.length)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            click("entry_large.kt")
            waitFor(hasTestTag("viewer_loading"))
            scenario.recreate()
            assertRowIsVisible(0)
            scenario.recreate()
            assertRowIsVisible(0)
            assertEquals(1, contentRequests("/large.kt"))

            click("viewer_find")
            compose.onNode(hasTestTag("find_field")).performTextInput("needle")
            waitForCount("1 / 3")
            assertRowIsVisible(9)
            click("find_next")
            waitForCount("2 / 3")
            assertRowIsVisible(39_999)
            scenario.recreate()
            waitForCount("2 / 3")
            assertRowIsVisible(39_999)
            click("find_next")
            assertRowIsVisible(LINES - 1)
            click("find_next")
            waitForCount("1 / 3")
            assertRowIsVisible(9)
            click("find_previous")
            waitForCount("3 / 3")
            assertRowIsVisible(LINES - 1)

            compose.onNode(hasTestTag("find_field")).performTextReplacement("no such text")
            waitForCount("0 matches")
            click("find_close")
            click("viewer_find")
            compose.onNode(hasTestTag("find_field")).performTextInput("line40000 ")
            waitForCount("1 / 1")
            assertRowIsVisible(39_999)
            assertEquals("Nothing was loaded again", 1, contentRequests("/large.kt"))

            // The Browse tab is still selected, and leads back to the folder.
            click("nav_browse")
            waitFor(hasTestTag("browse_list"))
        }
    }

    @Test
    fun theLargestFileScrollsWithoutBlocking() {
        ActivityScenario.launch(MainActivity::class.java).use {
            click("entry_large.kt")
            assertRowIsVisible(0)
            for (wrap in listOf(false, true)) {
                if (wrap) click("viewer_wrap")
                val longest = longestBlockDuring {
                    repeat(15) { compose.onNode(hasTestTag("viewer_text")).performTouchInput { swipeUp(durationMillis = 60) } }
                    compose.waitForIdle()
                    assertTrue("It did not scroll", !exists(hasTestTag("row_0")))
                    repeat(5) { compose.onNode(hasTestTag("viewer_text")).performTouchInput { swipeDown(durationMillis = 60) } }
                    compose.waitForIdle()
                }
                // Android shows the "not responding" dialog after 5 seconds.
                assertTrue("The main thread was blocked for $longest ms", longest < 2_000)
            }
        }
    }

    @Test
    fun oneVeryLongLineIsShownAndSearched() {
        ActivityScenario.launch(MainActivity::class.java).use {
            click("entry_long.js")
            assertRowIsVisible(0)
            click("viewer_find")
            compose.onNode(hasTestTag("find_field")).performTextInput("needle")
            waitForCount("1 / 1")
            assertRowIsVisible(1_000)
            click("viewer_wrap")
            waitFor(hasTestTag("viewer_text"))
        }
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
        const val TIMEOUT = 20_000L
        const val LINES = 65_536
    }
}
