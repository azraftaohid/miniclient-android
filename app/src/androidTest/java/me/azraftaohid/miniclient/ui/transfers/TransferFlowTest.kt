package me.azraftaohid.miniclient.ui.transfers

import android.Manifest
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.transfers.TransferItem
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Downloads in the real app, from the folder and the viewer to the Transfers screen (`R-19`, `R-20`). */
@RunWith(AndroidJUnit4::class)
class TransferFlowTest {

    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()
    private val content = ByteArray(200_000) { it.toByte() }

    /** The second half of a file arrives only after its gate has opened. */
    private val gates = listOf("data.bin", "other.bin").associateWith { CountDownLatch(1) }
    private lateinit var original: Settings

    /** The app forgets them when the list is cleared. */
    private val downloaded = mutableSetOf<Uri>()

    @Before
    fun start() = runBlocking {
        // Otherwise Android asks for it above the app as soon as there is a transfer.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation
                .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        clear()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.url.encodedPath == "/" && request.url.queryParameter("download") == null -> folderPage()
                request.url.queryParameter("download") == "tar" -> file(ByteArray(2_048))
                request.method == "HEAD" -> file(ByteArray(0))
                else -> file(content, gates.getValue(request.url.pathSegments.last()))
            }
        }
        server.start()
        // The last opened server is shown when the app starts.
        app.graph.servers.save(
            ServerProfile(
                "transfer-flow", "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
                createdAt = 1, lastConnectedAt = 1,
            ),
        )
    }

    @After
    fun stop() = runBlocking {
        gates.values.forEach { it.countDown() }
        downloaded += items().mapNotNull { it.uri?.toUri() }
        downloaded.forEach { app.contentResolver.delete(it, null, null) }
        clear()
        server.close()
        app.graph.settings.update { original }
    }

    private suspend fun clear() {
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }
        app.graph.transfers.cancelUnfinished()
        app.graph.transfers.clearEnded()
    }

    private suspend fun items(): List<TransferItem> = app.graph.transfers.items.first()

    private fun folderPage(): MockResponse {
        val rows = gates.keys.joinToString("") {
            """<tr class="entry-type-file"><td><a class="file" href="/$it">$it</a></td></tr>"""
        }
        val archives = listOf("tar_gz", "tar").joinToString("") { """<a href="?download=$it">$it</a>""" }
        val toolbar = """<div class="toolbar"><div data-tool="download">$archives</div></div>"""
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body("<h1 class=\"title\"><bdi>nas</bdi></h1>$toolbar<table><tr><th class=\"name\"></th></tr>$rows</table>")
            .build()
    }

    private fun file(bytes: ByteArray, gate: CountDownLatch? = null): MockResponse {
        val body = object : MockResponseBody {
            override val contentLength = bytes.size.toLong()

            override fun writeTo(sink: BufferedSink) {
                val half = bytes.size / 2
                sink.write(bytes, 0, half)
                sink.flush()
                gate?.await(30, TimeUnit.SECONDS)
                sink.write(bytes, half, bytes.size - half)
            }
        }
        return MockResponse.Builder().setHeader("Content-Type", "application/octet-stream")
            .setHeader("Content-Disposition", "attachment; filename=\"file\"").body(body).build()
    }

    private fun count(matcher: SemanticsMatcher, isUnmerged: Boolean = false) =
        compose.onAllNodes(matcher, isUnmerged).fetchSemanticsNodes().size

    private fun waitFor(matcher: SemanticsMatcher, isUnmerged: Boolean = false) =
        compose.waitUntil(TIMEOUT) { count(matcher, isUnmerged) == 1 }

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    private fun waitForText(tag: String, text: String) = waitFor(hasTestTag(tag) and hasText(text, substring = true))

    /** Checks the card of a completed download, and the file. */
    private fun checkCompleted(name: String, expected: ByteArray) {
        waitForText("status_$name", "Saved to Downloads/MiniClient")
        compose.onNode(hasTestTag("status_$name")).assertIsDisplayed()
        for ((action, description) in listOf("open_$name" to "Open $name", "share_$name" to "Share $name")) {
            compose.onNode(hasTestTag(action))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertContentDescriptionEquals(description)
        }
        val uri = requireNotNull(runBlocking { items() }.single { it.name == name }.uri).toUri()
        downloaded += uri
        assertArrayEquals(expected, app.contentResolver.openInputStream(uri).use { requireNotNull(it).readBytes() })
        app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null).use {
            requireNotNull(it).moveToFirst()
            assertEquals("Visible to other apps", 0, it.getInt(0))
        }
    }

    @Test
    fun aFileFromTheFolderAndOneFromTheViewerArriveInDownloads() {
        ActivityScenario.launch(MainActivity::class.java).use {
            click("menu_data.bin")
            click("download_data.bin")
            waitFor(hasTestTag("transfers_badge"), isUnmerged = true)

            click("entry_other.bin")
            waitFor(hasTestTag("other_file_card"))
            click("viewer_download")
            compose.waitUntil(TIMEOUT) { runBlocking { items() }.size == 2 }

            click("nav_transfers")
            for (name in gates.keys) waitForText("status_$name", " of 195 KiB")
            click("transfer_filter_completed")
            compose.waitUntil(TIMEOUT) { count(hasTestTag("status_data.bin")) == 0 }
            for ((name, gate) in gates) {
                gate.countDown()
                checkCompleted(name, content)
            }

            click("transfers_clear")
            waitFor(hasText("No transfers"))
        }
    }

    @Test
    fun aTarArchiveSaysThatItCannotBeChecked() {
        ActivityScenario.launch(MainActivity::class.java).use {
            click("folder_actions")
            waitFor(hasTestTag("archive_tar_gz"))
            assertEquals("Only what the server offers", 0, count(hasTestTag("archive_zip")))
            compose.onNode(hasTestTag("archive_tar_note"), useUnmergedTree = true).assertIsDisplayed()
            waitFor(hasTestTag("archive_tar") and hasText("cannot be checked", substring = true))
            click("archive_tar")

            click("nav_transfers")
            checkCompleted("NAS.tar", ByteArray(2_048))
            waitForText("message_NAS.tar", "cannot check")
        }
    }

    private companion object {
        const val TIMEOUT = 15_000L
    }
}
