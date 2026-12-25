package me.azraftaohid.miniclient.ui.viewer

import android.graphics.Color
import android.media.AudioManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Audio and video in the real app, from a server with a password and a self-signed certificate (`R-25`). */
@RunWith(AndroidJUnit4::class)
class PlaybackTest {

    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as MiniClientApp
    private val audio = app.getSystemService(AudioManager::class.java)
    private val server = MockWebServer()
    private val files = mutableMapOf<String, ByteArray>()
    private lateinit var original: Settings

    /** The first byte that each `GET` for a media file asked for. */
    private val starts = Collections.synchronizedList(mutableListOf<Int>())

    /** Requests for media that did not have the password. */
    private val refused = Collections.synchronizedList(mutableListOf<String>())

    @Volatile
    private var isGone = false

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        val certificate = HeldCertificate.Builder().commonName("nas").build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        server.start()
        // The last opened server is shown when the app starts.
        app.graph.passwords.save("playback-test", "secret")
        app.graph.servers.save(
            ServerProfile(
                "playback-test", "NAS", ServerAddress(Scheme.HTTPS, server.hostName, server.port), user = "me",
                approvedCertificate = ApprovedCertificate(certificate.certificate.encoded),
                createdAt = 1, lastConnectedAt = 1,
            ),
        )
    }

    @After
    fun stop() = runBlocking {
        deleteServers()
        server.close()
        app.graph.settings.update { original }
    }

    private suspend fun deleteServers() =
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.url.encodedPath
        if (request.headers["Authorization"] != Credentials.basic("me", "secret")) {
            refused += path
            return MockResponse(code = 401)
        }
        if (path == "/") return rootPage()
        val content = files[path] ?: return MockResponse(code = 404)
        val response = MockResponse.Builder()
            .setHeader("Content-Type", "application/octet-stream")
            .setHeader("Content-Disposition", "attachment; filename=\"x\"")
            .setHeader("Accept-Ranges", "bytes")
        if (request.method == "HEAD") return response.setHeader("Content-Length", content.size).build()

        val start = request.headers["Range"]?.removePrefix("bytes=")?.substringBefore('-')?.toInt()
        starts += start ?: 0
        if (isGone) return MockResponse(code = 404)
        if (start != null) {
            response.code(206).setHeader("Content-Range", "bytes $start-${content.size - 1}/${content.size}")
        }
        // Slow enough that the end is still missing when a test goes there.
        return response.body(Buffer().write(content, start ?: 0, content.size - (start ?: 0)))
            .throttleBody(60_000, 200, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun rootPage(): MockResponse {
        val rows = files.keys.joinToString("") {
            """<tr class="entry-type-file"><td><a class="file" href="$it">$it</a></td></tr>"""
        }
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body("<h1 class=\"title\"><bdi>x</bdi></h1><table><tr><th class=\"name\"></th></tr>$rows</table>")
            .build()
    }

    // Finding things on the screen

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(TIMEOUT) { exists(matcher) }

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    private fun open(path: String) {
        waitFor(hasTestTag("browse_list"))
        val name = "entry_${path.removePrefix("/")}"
        compose.onNode(hasTestTag("browse_list")).performScrollToNode(hasTestTag(name))
        click(name)
        waitFor(hasTestTag("viewer_media"))
    }

    /** In seconds. */
    private fun position(): Int = compose.onNode(hasTestTag("media_position")).fetchSemanticsNode()
        .config[SemanticsProperties.Text].single().text.split(':').fold(0) { sum, part -> sum * 60 + part.toInt() }

    private fun waitForPosition(condition: (Int) -> Boolean) = compose.waitUntil(TIMEOUT) { condition(position()) }

    private fun waitForPlayButton(label: String) = waitFor(hasTestTag("media_play") and hasContentDescription(label))

    private fun seekTo(seconds: Int) {
        waitFor(hasTestTag("media_slider") and isEnabled())
        compose.onNode(hasTestTag("media_slider")).performSemanticsAction(SemanticsActions.SetProgress) { it(seconds * 1000f) }
    }

    /** Nothing plays or loads any more. Every player has threads of its own until it is released. */
    private fun waitForRelease() = compose.waitUntil(TIMEOUT) { playerThreads().isEmpty() }

    private fun goBack() {
        click("viewer_back")
        waitForRelease()
        waitFor(hasTestTag("browse_list"))
        // What the viewer still has to clean up needs the main thread. After the end of a test, it would not get that.
        compose.waitUntil(TIMEOUT) { !exists(hasTestTag("viewer_back")) }
        compose.waitForIdle()
    }

    private fun playerThreads() = Thread.getAllStackTraces().keys.map { it.name }
        // All players share this one, and it never ends.
        .filter { it.startsWith("ExoPlayer:") && it != "ExoPlayer:BackgroundExecutor" }

    /** Asks Android, because the screen is not updated while the app is in the background. */
    private fun waitForSound(isOn: Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (audio.isMusicActive != isOn) {
            assertTrue("Sound should be on: $isOn", System.nanoTime() < deadline)
            Thread.sleep(100)
        }
    }

    private fun colorAt(bounds: Rect): Int {
        val screen = instrumentation.uiAutomation.takeScreenshot() ?: return Color.BLACK
        return screen.getPixel(bounds.center.x.toInt(), bounds.center.y.toInt())
    }

    private fun isRed(color: Int) = Color.red(color) > 120 && Color.green(color) < 90 && Color.blue(color) < 90

    @Test
    fun aVideoPlaysSeeksAndStopsWhenTheViewerCloses() {
        val video = TestMedia.mp4(seconds = 60, app.cacheDir)
        files["/film.mp4"] = video
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open("/film.mp4")
            waitForPosition { it >= 1 }
            waitForPlayButton("Pause")
            assertTrue(exists(hasTestTag("media_video")))
            assertTrue(exists(hasTestTag("media_duration") and (hasText("1:00") or hasText("0:59"))))
            assertTrue(playerThreads().isNotEmpty())
            val bounds = compose.onNode(hasTestTag("media_video")).fetchSemanticsNode().boundsInWindow
            compose.waitUntil(TIMEOUT) { isRed(colorAt(bounds)) }

            // The player goes on during a rotation, with the same connection.
            val requests = starts.size
            scenario.recreate()
            waitForPlayButton("Pause")
            assertEquals(requests, starts.size)

            seekTo(45)
            waitForPosition { it in 45..50 }
            waitForPosition { it >= 47 }
            val start = starts.drop(requests).first()
            assertTrue("$starts of ${video.size}", start in video.size / 2..video.size * 9 / 10)

            goBack()
            assertEquals(emptyList<String>(), refused)
        }
    }

    @Test
    fun soundPausesInTheBackgroundAndStartsAgainAfterTheEnd() {
        files["/song.wav"] = TestMedia.wav(seconds = 300)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open("/song.wav")
            waitFor(hasTestTag("media_audio"))
            waitForPosition { it >= 1 }

            waitForSound(true)
            scenario.moveToState(Lifecycle.State.CREATED)
            waitForSound(false)
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitForPlayButton("Play")
            // The last correction after the pause.
            compose.mainClock.advanceTimeBy(1_000)
            val paused = position()
            Thread.sleep(3_000)
            compose.mainClock.advanceTimeBy(1_000)
            assertEquals(paused, position())
            assertFalse(audio.isMusicActive)

            seekTo(298)
            click("media_play")
            waitForPlayButton("Pause")
            waitForPlayButton("Play")
            assertTrue("${position()}", position() >= 299)
            click("media_play")
            waitForPosition { it in 1..20 }
            waitForPlayButton("Pause")

            // Deleting the server closes the player too, because it knows the password.
            runBlocking { app.graph.serverRemover.remove("playback-test") }
            waitFor(hasText("Server deleted"))
            waitForRelease()
        }
    }

    @Test
    fun failuresSayWhyAndCanBeRetried() {
        files["/song.wav"] = TestMedia.wav(seconds = 5)
        files["/broken.mp3"] = ByteArray(2_048)
        isGone = true
        ActivityScenario.launch(MainActivity::class.java).use {
            open("/song.wav")
            waitFor(hasTestTag("media_problem"))
            waitFor(hasText("Not found on the server", substring = true))
            assertEquals("A refusal is not repeated", 1, starts.size)
            isGone = false
            click("media_retry")
            waitForPosition { it >= 1 }
            assertFalse(exists(hasTestTag("media_problem")))
            goBack()

            compose.onNode(hasTestTag("browse_list")).performScrollToNode(hasTestTag("entry_broken.mp3"))
            click("entry_broken.mp3")
            waitFor(hasTestTag("other_file_reason") and hasText("This file is damaged", substring = true))
            waitForRelease()
        }
    }

    private companion object {
        const val TIMEOUT = 20_000L
    }
}
