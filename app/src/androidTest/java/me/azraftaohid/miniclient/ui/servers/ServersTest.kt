package me.azraftaohid.miniclient.ui.servers

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.azraftaohid.miniclient.MainActivity
import me.azraftaohid.miniclient.MiniClientApp
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Adding, opening and deleting servers in the real app. */
@RunWith(AndroidJUnit4::class)
class ServersTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MiniClientApp
    private val server = MockWebServer()

    @Before
    fun start() {
        deleteServers()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.headers["Authorization"] != Credentials.basic("me", "secret")) {
                    MockResponse(code = 401)
                } else {
                    MockResponse.Builder().setHeader("Content-Type", "text/html")
                        .body("<h1 class=\"title\"><bdi>Shared</bdi></h1><table><tr><th class=\"name\"></th></tr></table>")
                        .build()
                }
        }
        server.start()
    }

    @After
    fun stop() {
        server.close()
        deleteServers()
    }

    private fun deleteServers() = runBlocking {
        app.graph.servers.servers.first().forEach { app.graph.serverRemover.remove(it.id) }
    }

    private fun waitFor(matcher: SemanticsMatcher) =
        compose.waitUntil(10_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    private fun click(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performClick()
    }

    private fun type(tag: String, text: String) {
        waitFor(hasTestTag(tag))
        compose.onNode(hasTestTag(tag)).performScrollTo().performTextInput(text)
    }

    private fun openTab(tag: String) {
        click(hasTestTag(tag))
        waitFor(hasTestTag(tag) and isSelected())
    }

    private fun waitForOpened(name: String) {
        waitFor(hasTestTag("nav_browse") and isSelected())
        waitFor(hasText(name))
        waitFor(hasText("Connected. Found a folder: Shared"))
    }

    private fun addServer(name: String) {
        click(hasTestTag("add_server"))
        type("address_field", server.url("/").toString())
        type("name_field", name)
        compose.onNode(hasTestTag("submit_server")).performScrollTo().performClick()
        waitFor(hasTestTag("password_dialog"))
        // The form behind the dialog has the same fields.
        val inDialog = hasAnyAncestor(hasTestTag("password_dialog"))
        compose.onNode(hasTestTag("user_field") and inDialog).performTextInput("me")
        compose.onNode(hasTestTag("password_field") and inDialog).performTextInput("secret")
        click(hasText("Connect") and inDialog)
    }

    @Test
    fun aServerOpensInTheBrowseTabUntilAnotherOneDoes() {
        addServer("First")
        waitForOpened("First")

        // Both tabs keep their own history.
        openTab("nav_servers")
        waitFor(hasTestTag("add_server"))
        openTab("nav_browse")
        waitForOpened("First")

        openTab("nav_servers")
        addServer("Second")
        waitForOpened("Second")
        openTab("nav_settings")
        openTab("nav_browse")
        waitForOpened("Second")

        openTab("nav_servers")
        click(hasText("First"))
        waitForOpened("First")

        openTab("nav_servers")
        click(hasContentDescription("Delete First"))
        waitFor(hasTestTag("delete_dialog"))
        assertEquals(2, runBlocking { app.graph.servers.servers.first().size })
        click(hasText("Delete"))
        compose.waitUntil(10_000) { runBlocking { app.graph.servers.servers.first().size } == 1 }
        openTab("nav_browse")
        waitFor(hasText("No server open"))
    }
}
