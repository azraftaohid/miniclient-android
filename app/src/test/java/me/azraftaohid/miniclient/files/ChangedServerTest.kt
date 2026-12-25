package me.azraftaohid.miniclient.files

import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.serverErrorOf
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.fileAnswer
import me.azraftaohid.miniclient.ui.browse.page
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
import org.junit.rules.TemporaryFolder

/** The user saves another address and password while a request to the old address is still running (`INV-2`). */
@OptIn(ExperimentalCoroutinesApi::class)
class ChangedServerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val old = MockWebServer()
    private val new = MockWebServer()
    private val sentToOld = Collections.synchronizedList(mutableListOf<String?>())
    private lateinit var app: BrowseSetup

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app = BrowseSetup(folder.root)
        new.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = fileAnswer
        }
        new.start()
        old.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                sentToOld += request.headers["Authorization"]
                if (request.url.encodedPath != "/files/") return fileAnswer
                app.save(new.address(), "me", "new")
                return page("a.txt", root = "/")
            }
        }
        old.start()
        app.save(old.address("/files"), "me", "old")
    }

    @After
    fun stop() {
        app.close()
        old.close()
        new.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `the new password is never sent to the old address`() {
        val file = RemotePath(listOf("files", "a.txt"))
        assertEquals(ServerError.ConnectionLost, serverErrorOf { app.files.readText("a", file) })
        assertEquals(listOf(Credentials.basic("me", "old")), sentToOld.toList())

        assertEquals("x", runBlocking { app.files.readText("a", file) }.text)
        assertEquals(Credentials.basic("me", "new"), new.takeRequest().headers["Authorization"])
    }
}
