package me.azraftaohid.miniclient.ui.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Images, PDFs and other files in the real app (`R-12` to `R-14`, `VIEW-04`, `SEC-04`, `PROT-04`). */
@RunWith(AndroidJUnit4::class)
class MediaViewTest {

    @get:Rule
    val compose = createComposeRule()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val previews = app.cacheDir.resolve(MiniClientApp.PREVIEW_FOLDER)
    private val server = MockWebServer()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private val files = mutableMapOf<String, () -> MockResponse>()
    private lateinit var original: Settings

    @Before
    fun start() = runBlocking {
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        previews.deleteRecursively()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                requests += "${request.method} $path"
                val response = files[path]?.invoke() ?: return if (path == "/") rootPage() else MockResponse(code = 404)
                if (request.method != "HEAD") return response
                // The server would send the body otherwise.
                return MockResponse.Builder().headers(response.headers).build()
            }
        }
        server.start()
        // The last opened server is shown when the app starts.
        app.graph.servers.save(
            ServerProfile(
                "media-test", "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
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
        val rows = files.keys.joinToString("") {
            """<tr class="entry-type-file"><td><a class="file" href="$it">$it</a></td></tr>"""
        }
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body("<h1 class=\"title\"><bdi>x</bdi></h1><table><tr><th class=\"name\"></th></tr>$rows</table>")
            .build()
    }

    private fun file(bytes: ByteArray, type: String, name: String = "x"): MockResponse = MockResponse.Builder()
        .setHeader("Content-Type", type)
        .setHeader("Content-Disposition", "inline; filename=\"$name\"")
        .body(Buffer().write(bytes))
        .build()

    // Things to look at

    private fun jpeg(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply { eraseColor(Color.GREEN) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    /** Every page is red up to its edges. */
    private fun pdf(vararg sizes: Pair<Int, Int>): ByteArray {
        val document = PdfDocument()
        sizes.forEachIndexed { index, (width, height) ->
            val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
            page.canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.RED })
            document.finishPage(page)
        }
        return ByteArrayOutputStream().also(document::writeTo).toByteArray().also { document.close() }
    }

    /** Writes a PDF by hand, to make mistakes that [PdfDocument] would not make. */
    private fun rawPdf(vararg objects: String, trailer: String = ""): ByteArray {
        val text = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { index, content ->
            text.length.also { text.append("${index + 1} 0 obj\n$content\nendobj\n") }
        }
        val table = text.length
        text.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { text.append("%010d 00000 n \n".format(it)) }
        text.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R $trailer >>\nstartxref\n$table\n%%EOF\n")
        return text.toString().toByteArray()
    }

    private val catalog = "<< /Type /Catalog /Pages 2 0 R >>"
    private val goodPage = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 100] >>"

    /** Its second page does not exist. */
    private val pdfWithDamagedPage = rawPdf(catalog, "<< /Type /Pages /Kids [3 0 R 9 0 R 3 0 R] /Count 3 >>", goodPage)

    private val pdfWithPassword = "11".repeat(32).let { key ->
        rawPdf(
            catalog, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>", goodPage,
            trailer = "/Encrypt << /Filter /Standard /V 1 /R 2 /O <$key> /U <$key> /P -4 >> /ID [<11> <11>]",
        )
    }

    // Finding things on the screen

    private fun exists(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitUntil(TIMEOUT) { exists(matcher) }
        compose.waitForIdle()
    }

    private fun waitForText(tag: String, text: String) = waitFor(hasTestTag(tag) and hasText(text, substring = true))

    private fun click(tag: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performClick()
    }

    private fun open(path: String) {
        waitFor(hasTestTag("browse_list"))
        val name = "entry_${path.removePrefix("/")}"
        compose.onNode(hasTestTag("browse_list")).performScrollToNode(hasTestTag(name))
        click(name)
    }

    private fun goBack() {
        click("viewer_back")
        waitFor(hasTestTag("browse_list"))
        compose.waitUntil(TIMEOUT) { !exists(hasTestTag("viewer_back")) }
    }

    private fun previewFiles() = previews.walkTopDown().filter { it.isFile }.toList()

    private fun waitForNoPreviews() = compose.waitUntil(TIMEOUT) { previews.list().orEmpty().isEmpty() }

    private fun zoom(): String = compose.onNode(hasTestTag("viewer_image")).fetchSemanticsNode()
        .config[SemanticsProperties.StateDescription]

    private fun count(request: String) = requests.count { it == request }

    // Images

    @Test
    fun largeImagesAreMadeSmallerWithTheSameProportions() {
        fun sizeOf(width: Int, height: Int) = decodeImageOrNull(jpeg(width, height))?.run { this.width to this.height }
        assertEquals(4096 to 2048, sizeOf(6000, 3000))
        assertEquals(512 to 4096, sizeOf(1000, 8000))
        assertEquals("Smaller ones stay as they are", 4096 to 10, sizeOf(4096, 10))
        assertNull(decodeImageOrNull("not an image".toByteArray()))
    }

    @Test
    fun anImageZoomsAndIsLoadedOnce() {
        val photo = jpeg(5000, 2500)
        files["/photo.jpg"] = { file(photo, "image/jpeg") }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open("/photo.jpg")
            waitFor(hasTestTag("viewer_image"))
            assertEquals("Zoom 100%", zoom())
            compose.onNode(hasTestTag("viewer_image")).performTouchInput { doubleClick() }
            compose.waitForIdle()
            assertEquals("Zoom 300%", zoom())
            compose.onNode(hasTestTag("viewer_image")).performTouchInput { doubleClick() }
            compose.waitForIdle()
            assertEquals("Zoom 100%", zoom())
            repeat(3) {
                compose.onNode(hasTestTag("viewer_image")).performTouchInput {
                    pinch(percentOffset(.45f, .5f), percentOffset(.1f, .5f), percentOffset(.55f, .5f), percentOffset(.9f, .5f))
                }
            }
            compose.waitForIdle()
            assertEquals("Zoom 600%", zoom())

            scenario.recreate()
            waitFor(hasTestTag("viewer_image"))
            assertEquals(1, count("GET /photo.jpg"))
            assertEquals("Images are never stored", emptyList<Any>(), previewFiles())
        }
    }

    @Test
    fun imagesThatCannotBeShownSayWhy() {
        files["/broken.png"] = { file("broken".toByteArray(), "image/png") }
        files["/huge.png"] = {
            file(ByteArray(0), "image/png").newBuilder().setHeader("Content-Length", Limits.LOAD_IMAGE + 1).build()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            open("/broken.png")
            waitForText("other_file_reason", "This image is damaged")
            goBack()
            open("/huge.png")
            waitForText("other_file_reason", "larger than the limit of 50.0 MiB")
        }
    }

    // PDFs

    @Test
    fun wideAndTallPagesKeepTheirProportions() {
        val sizes = listOf(2000 to 200, 200 to 2000, 595 to 842)
        val file = app.cacheDir.resolve("pages.pdf").apply { writeBytes(pdf(*sizes.toTypedArray())) }
        try {
            runBlocking {
                val pages = checkNotNull(PdfPages.openOrNull(file))
                assertEquals(sizes.size, pages.count)
                sizes.forEachIndexed { index, (width, height) ->
                    val bitmap = checkNotNull(pages.render(index))
                    assertEquals(width.toDouble() / height, bitmap.width.toDouble() / bitmap.height, 0.01 * width / height)
                    assertTrue(bitmap.width <= PdfPages.MAX_WIDTH && bitmap.height <= PdfPages.MAX_HEIGHT)
                    // The page fills the bitmap in both directions, so its content is not distorted either.
                    for (x in listOf(2, bitmap.width - 3)) for (y in listOf(2, bitmap.height - 3)) {
                        assertEquals("Page $index at $x, $y", Color.RED, bitmap.getPixel(x, y))
                    }
                }
                pages.close()
                pages.close()
                assertNull(pages.render(0))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun aPdfIsLoadedOnceAndDeletedAfterLeaving() {
        val content = pdf(2000 to 200, 200 to 2000)
        files["/report.pdf"] = { file(content, "application/pdf") }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            open("/report.pdf")
            waitFor(hasContentDescription("Page 1"))
            compose.onNode(hasTestTag("pdf_position")).assertTextEquals("Page 1 of 2")
            assertEquals(1, previewFiles().size)
            click("pdf_next")
            waitFor(hasContentDescription("Page 2"))
            scenario.recreate()
            waitFor(hasContentDescription("Page 2"))
            assertEquals(1, count("GET /report.pdf"))
            assertEquals(1, previewFiles().size)
            goBack()
            waitForNoPreviews()

            open("/report.pdf")
            waitFor(hasContentDescription("Page 1"))
            runBlocking { app.graph.serverRemover.remove("media-test") }
            waitForNoPreviews()
        }
    }

    @Test
    fun aPdfShowsProgressAndCanBeCancelled() {
        val content = pdf(200 to 200)
        val padded = content + ByteArray(1_000_000) { ' '.code.toByte() }
        var isSlow = true
        files["/slow.pdf"] = {
            if (isSlow) {
                file(padded, "application/pdf").newBuilder().throttleBody(50_000, 200, TimeUnit.MILLISECONDS).build()
            } else {
                file(content, "application/pdf")
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            open("/slow.pdf")
            waitFor(hasTestTag("preview_progress"))
            waitFor(hasText(" of ", substring = true))
            compose.waitUntil(TIMEOUT) { previewFiles().singleOrNull()?.let { it.length() > 0 } == true }
            click("preview_cancel")
            waitForText("other_file_reason", "cancelled")
            waitForNoPreviews()

            isSlow = false
            click("preview_accept")
            waitFor(hasContentDescription("Page 1"))
            goBack()
            waitForNoPreviews()

            // Leaving does the same as Cancel.
            isSlow = true
            open("/slow.pdf")
            compose.waitUntil(TIMEOUT) { previewFiles().size == 1 }
            goBack()
            waitForNoPreviews()
        }
    }

    @Test
    fun aPdfOver100MiBAsksFirst() {
        var isAnnounced = true
        val content = pdf(200 to 200)
        files["/large.pdf"] = {
            val length = if (isAnnounced) Limits.PDF_WITHOUT_ASKING + 1 else content.size.toLong()
            file(content, "application/pdf").newBuilder().setHeader("Content-Length", length).build()
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            open("/large.pdf")
            waitForText("other_file_reason", "larger than 100 MiB")
            assertEquals(0, count("GET /large.pdf"))
            assertEquals(emptyList<Any>(), previewFiles())
            // The rest of the test does not need the 100 MiB.
            isAnnounced = false
            click("preview_accept")
            waitFor(hasContentDescription("Page 1"))
        }
    }

    @Test
    fun damagedPagesAndFilesSayWhy() {
        files["/page.pdf"] = { file(pdfWithDamagedPage, "application/pdf") }
        files["/broken.pdf"] = { file("%PDF-1.4 broken".toByteArray(), "application/pdf") }
        files["/secret.pdf"] = { file(pdfWithPassword, "application/pdf") }
        ActivityScenario.launch(MainActivity::class.java).use {
            open("/page.pdf")
            waitFor(hasContentDescription("Page 1"))
            click("pdf_next")
            waitFor(hasTestTag("pdf_page_error"))
            compose.onNode(hasTestTag("pdf_position")).assertTextEquals("Page 2 of 3")
            click("pdf_next")
            waitFor(hasContentDescription("Page 3"))
            goBack()
            for (path in listOf("/broken.pdf", "/secret.pdf")) {
                open(path)
                waitForText("other_file_reason", "damaged or protected with a password")
                waitForNoPreviews()
                goBack()
            }
        }
    }

    // Single files and other types

    @Test
    fun theOnlyFileOfAServerIsPreviewedUnderItsRealName() {
        val content = pdf(300 to 100)
        files["/"] = { file(content, "application/pdf", name = "Annual report.pdf") }
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor(hasText("Annual report.pdf"))
            click("single_file_preview")
            waitFor(hasContentDescription("Page 1"))
            assertNotNull(compose.onNode(hasText("Annual report.pdf")).fetchSemanticsNode())
            assertEquals(1, previewFiles().size)
            click("viewer_back")
            waitFor(hasTestTag("single_file_card"))
            waitForNoPreviews()
        }
    }

    @Test
    fun otherTypesAreDescribed() {
        files["/app.apk"] = { file(ByteArray(2048), "application/octet-stream") }
        ActivityScenario.launch(MainActivity::class.java).use {
            open("/app.apk")
            waitForText("other_file_facts", "2.0 KiB • application/vnd.android.package-archive")
            waitFor(hasTestTag("open_in_browser"))
            assertEquals(0, count("GET /app.apk"))
        }
    }

    private companion object {
        const val TIMEOUT = 20_000L
    }
}
