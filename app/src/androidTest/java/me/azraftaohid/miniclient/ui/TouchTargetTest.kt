package me.azraftaohid.miniclient.ui

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferState
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** On every screen of the real app, everything that can be tapped has at least 48 x 48 dp for itself (`BUILD-05`). */
@RunWith(AndroidJUnit4::class)
class TouchTargetTest {

    @get:Rule
    val compose = createComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()

    /** Keeps one download from ending. */
    private val gate = CountDownLatch(1)
    private lateinit var original: Settings

    /** Completed downloads stay in MediaStore after transfers are cleared. */
    private val downloaded = mutableSetOf<Uri>()

    /** From all screens, so that one run shows everything that has to be changed. */
    private val problems = mutableListOf<String>()

    @Before
    fun start() = runBlocking {
        // Otherwise Android asks for it above the app as soon as there is a transfer.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation
                .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        original = app.graph.settings.settings.first()
        app.graph.settings.update { Settings() }
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                if (path == "/slow.txt") gate.await(60, TimeUnit.SECONDS)
                return when {
                    path.endsWith("/") -> folderPage(path)
                    path.endsWith("/notes.txt") -> file(if (request.method == "HEAD") "" else "one needle\ntwo needles\n")
                    else -> MockResponse(code = 404)
                }
            }
        }
        server.start()
        // The last opened server is shown when the app starts.
        app.graph.servers.save(
            ServerProfile(
                SERVER, "NAS", ServerAddress(Scheme.HTTP, server.hostName, server.port),
                createdAt = 1, lastConnectedAt = 1,
            ),
        )
    }

    @After
    fun stop() = runBlocking {
        gate.countDown()
        downloaded += app.graph.transfers.items.first().mapNotNull { it.uri?.toUri() }
        downloaded.forEach { app.contentResolver.delete(it, null, null) }
        deleteServers()
        app.graph.transfers.cancelUnfinished()
        app.graph.transfers.clearEnded()
        server.close()
        app.graph.settings.update { original }
    }

    /** Also deletes their transfers and drafts. */
    private suspend fun deleteServers() =
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }

    /** Every folder holds the folder `deep` and the file `notes.txt`, and allows everything. */
    private fun folderPage(path: String): MockResponse {
        val root = if (path == "/") "" else "<a href=\"/\">nas</a>/"
        val toolbar = "<div class=\"toolbar\"><form id=\"file_submit\"></form><form id=\"mkdir\"></form>" +
            "<div data-tool=\"download\"><a href=\"?download=zip\">zip</a></div></div>"
        val rows = listOf("deep/" to "directory", "notes.txt" to "file").joinToString("") { (name, kind) ->
            "<tr class=\"entry-type-$kind\"><td><a class=\"$kind\" href=\"$path$name\">$name</a></td>" +
                "<td><form class=\"rm_form\"></form></td></tr>"
        }
        return MockResponse.Builder().setHeader("Content-Type", "text/html")
            .body(
                "<h1 class=\"title\">$root<bdi>x</bdi></h1>$toolbar" +
                    "<table><tr><th class=\"name\"></th><th class=\"actions\"></th></tr>$rows</table>",
            )
            .build()
    }

    private fun file(text: String) = MockResponse.Builder()
        .setHeader("Content-Type", "text/plain")
        .setHeader("Content-Disposition", "inline; filename=\"a\"")
        .body(text)
        .build()

    // Finding things on the screen

    /** Waits until there is exactly one, because two screens are visible while one replaces the other. */
    private fun waitFor(matcher: SemanticsMatcher) {
        compose.waitForIdle()
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        compose.waitForIdle()
    }

    private fun waitFor(tag: String) = waitFor(hasTestTag(tag))

    private fun click(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performClick()
    }

    private fun click(tag: String) = click(hasTestTag(tag))

    private fun type(tag: String, text: String) {
        waitFor(tag)
        compose.onNode(hasTestTag(tag)).performTextInput(text)
    }

    private fun scrollTo(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performScrollTo()
        compose.waitForIdle()
    }

    // Measuring

    /**
     * Buttons, rows, switches and so on. It leaves out text fields, whose height can depend on the keyboard, and the
     * handle of a sheet, which is only 32 dp wide but has a whole line for itself.
     */
    private val isTappable = hasClickAction() and isEnabled() and !hasSetTextAction() and
        SemanticsMatcher.keyNotDefined(SemanticsActions.Dismiss)

    /**
     * Notes everything on this [screen] that is too small or has no name for a screen reader, and those of the
     * [controls] that are not completely visible.
     */
    private fun check(screen: String, vararg controls: String) {
        controls.forEach { waitFor(it) }
        val tappable = compose.onAllNodes(isTappable).fetchSemanticsNodes()
        val expected = controls.associateWith { compose.onNode(hasTestTag(it)).fetchSemanticsNode() }
        compose.runOnIdle {
            for (node in tappable.filter { it.layoutInfo.isPlaced }) {
                if (node.isTooSmall()) problems += "$screen: ${node.describe()} is too small"
                if (node.names().isEmpty()) problems += "$screen: ${node.describe()} has no name"
            }
            for ((tag, node) in expected) {
                if (!node.isWhole()) problems += "$screen: $tag is not completely visible"
            }
        }
    }

    /**
     * Compose enlarges the area that accepts a tap to 48 dp by itself, even over the neighbors. The touch bounds alone
     * would hardly find anything, so the layout has to reserve the space too.
     */
    private fun SemanticsNode.isTooSmall(): Boolean {
        // Half a dp less, because positions are rounded to whole pixels.
        val least = with(layoutInfo.density) { 47.5.dp.toPx() }
        if (layoutInfo.width < least || layoutInfo.height < least) return true
        // What is partly scrolled out of sight accepts taps only in the rest of it, and that is not a mistake.
        return isWhole() && (touchBoundsInRoot.width < least || touchBoundsInRoot.height < least)
    }

    /** Whether neither the window nor anything around the node cuts a part of it off. */
    private fun SemanticsNode.isWhole(): Boolean {
        val visible = boundsInWindow
        return visible.width > size.width - 1 && visible.height > size.height - 1
    }

    private fun SemanticsNode.names(): List<String> =
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun SemanticsNode.describe(): String {
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        val (width, height) = with(layoutInfo.density) { layoutInfo.width.toDp() to layoutInfo.height.toDp() }
        return "$tag ${names()} with $width x $height"
    }

    // The way through the app

    private fun checkAllScreens() {
        checkFolders()
        checkEditor()
        checkViewer()
        checkTransfers()
        checkSettings()
        checkServers()
        assertEquals("", problems.joinToString("\n"))
    }

    private fun checkFolders() {
        waitFor("entry_deep")
        check("Folder", "filter_toggle", "sort_button", "browse_refresh", "folder_actions", "menu_notes.txt")

        click("sort_button")
        check(
            "Sort menu",
            "sort_name",
            "hide_dotfiles",
            "density_compact",
            "density_default",
            "density_comfortable",
        )
        click("sort_name")

        click("filter_toggle")
        type("filter_field", "notes")
        check("Filter", "filter_toggle", "filter_clear")
        click("filter_toggle")

        click("folder_actions")
        check("Folder menu", "upload_files")
        // The sheet can be half open, and this item below the edge of the screen.
        waitFor("new_folder")
        compose.onNode(hasTestTag("new_folder")).performSemanticsAction(SemanticsActions.OnClick)
        check("New folder", "new_folder_dialog")
        click(hasText("Cancel"))

        click("entry_deep")
        waitFor("crumb_1")
        click("entry_deep")
        waitFor("crumb_2")
        waitFor("entry_deep")
        check("Deep folder", "browse_up", "crumb_0", "crumb_1", "crumb_2")

        click("menu_notes.txt")
        check("File menu", "edit_notes.txt", "download_notes.txt")
        click("edit_notes.txt")
    }

    private fun checkEditor() {
        waitFor("editor_text")
        check("Editor", "editor_back", "editor_undo", "editor_redo", "editor_save", "editor_menu", "symbol_indent")

        click("editor_menu")
        check("Editor menu", "editor_find", "editor_wrap")
        click("editor_find")
        type("editor_find_field", "needle")
        waitFor(hasTestTag("editor_find_next") and isEnabled())
        check(
            "Find and replace", "editor_match_case", "editor_find_previous", "editor_find_next", "editor_find_close",
            "editor_replace", "editor_replace_all",
        )
        click("editor_find_close")

        click("symbol_{")
        click("editor_back")
        check("Unsaved changes", "leave_save", "leave_discard", "leave_keep")
        click("leave_discard")
    }

    private fun checkViewer() {
        click("entry_notes.txt")
        waitFor("viewer_text")
        check(
            "Viewer", "viewer_back", "viewer_find", "viewer_wrap", "viewer_edit", "viewer_download", "viewer_share",
            "viewer_copy_all",
        )
        click("viewer_find")
        type("find_field", "needle")
        waitFor(hasTestTag("find_next") and isEnabled())
        check("Find bar", "find_previous", "find_next", "find_close")
        click("find_close")
    }

    private fun checkTransfers() {
        runBlocking {
            val completedId = app.graph.transfers.download(
                RemoteRef(SERVER, RemotePath(listOf("notes.txt"))),
                TransferKind.DOWNLOAD_FILE,
                "notes.txt",
            )
            val completed = withTimeout(TIMEOUT) {
                app.graph.transfers.items.first { items ->
                    items.any { it.id == completedId && it.state == TransferState.COMPLETED && it.uri != null }
                }.single { it.id == completedId }
            }
            val uri = requireNotNull(completed.uri)
            downloaded += uri.toUri()

            val decisionId = app.graph.transfers.upload(
                source = uri,
                folder = RemoteRef(SERVER, RemotePath.ROOT),
                ifExists = ExistingName.ASK,
                name = "notes.txt",
            )
            // The server does not know the first one, and does not answer for the second one.
            val failedId = app.graph.transfers.download(
                RemoteRef(SERVER, RemotePath(listOf("gone.txt"))),
                TransferKind.DOWNLOAD_FILE,
                "gone.txt",
            )
            app.graph.transfers.download(
                RemoteRef(SERVER, RemotePath(listOf("slow.txt"))),
                TransferKind.DOWNLOAD_FILE,
                "slow.txt",
            )
            withTimeout(TIMEOUT) {
                app.graph.transfers.items.first { items ->
                    items.any { it.id == decisionId && it.state == TransferState.NEEDS_DECISION } &&
                        items.any { it.id == failedId && it.state == TransferState.FAILED }
                }
            }
        }
        click("nav_transfers")
        waitFor("transfers_list")
        check("Transfers", "transfers_cancel_all", "transfers_clear", "transfer_filter_all")
        for (tag in listOf(
            "cancel_slow.txt",
            "retry_gone.txt",
            "decide_keep_both_notes.txt",
            "decide_replace_notes.txt",
            "decide_skip_notes.txt",
            "open_notes.txt",
            "share_notes.txt",
        )) {
            compose.onNode(hasTestTag("transfers_list")).performScrollToNode(hasTestTag(tag))
            check("Transfers", tag)
        }
    }

    private fun checkSettings() {
        click("nav_settings")
        waitFor("settings_list")
        check("Settings")
        for (tag in listOf(
            "folders_first",
            "hide_dotfiles",
            "density_compact",
            "density_default",
            "density_comfortable",
            "line_numbers",
            "trust_user_certs",
            "open_certificates",
        )) {
            compose.onNode(hasTestTag("settings_list")).performScrollToNode(hasTestTag(tag))
            check("Settings", tag)
        }
        click("open_certificates")
        waitFor("import_certificate")
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasTestTag("settings_list")).fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()
        check("Certificates", "certificates_back", "import_certificate")
        click("certificates_back")
        waitFor("settings_list")
        compose.waitUntil(TIMEOUT) { compose.onAllNodes(hasTestTag("import_certificate")).fetchSemanticsNodes().isEmpty() }
        compose.waitForIdle()

        compose.onNode(hasTestTag("settings_list")).performScrollToNode(hasTestTag("open_licenses"))
        check("Settings", "open_licenses")
        click("open_licenses")
        waitFor("licenses_list")
        check("Licenses")
    }

    private fun checkServers() {
        click("nav_servers")
        check("Servers", "add_server", "server_card")
        click(hasContentDescription("Delete NAS"))
        check("Delete server", "delete_dialog")
        click(hasText("Cancel"))

        click("add_server")
        waitFor("address_field")
        check("Server form")
        val showPassword = hasText("Add user name and password")
        scrollTo(showPassword)
        click(showPassword)
        scrollTo(hasTestTag("submit_server"))
        check("Server form with a password", "submit_server")
    }

    @Test
    fun everythingIsLargeEnough() {
        ActivityScenario.launch(MainActivity::class.java).use { checkAllScreens() }
    }

    /** Menus and dialogs have a window of their own. They take the font size from the phone, and not from here. */
    @Test
    fun everythingIsLargeEnoughAndVisibleWithTheLargestFont() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                MiniClientUi(app.graph)
            }
        }
        checkAllScreens()
    }

    private companion object {
        const val SERVER = "touch-test"
        const val TIMEOUT = 20_000L
    }
}
