package me.azraftaohid.miniclient.ui.browse

import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.protocol.approved
import me.azraftaohid.miniclient.protocol.httpsServer
import me.azraftaohid.miniclient.protocol.redirect
import me.azraftaohid.miniclient.protocol.trusting
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.passwordNeeded
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.whileFull
import me.azraftaohid.miniclient.ui.common.nameProblem
import me.azraftaohid.miniclient.ui.editor.EditorLaunch
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Credentials
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class BrowseViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val authority = HeldCertificate.Builder().certificateAuthority(0).build()
    private val certificate = HeldCertificate.Builder().commonName("nas").build()
    private val http = MockWebServer()
    private val https = httpsServer(certificate)

    private lateinit var app: BrowseSetup
    private val servers get() = app.servers
    private val passwords get() = app.passwords
    private val settings get() = app.settings
    private val files get() = app.files

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        http.start()
        app = BrowseSetup(folder.root, HttpClients(trusting(authority)))
    }

    @After
    fun stop() {
        app.close()
        http.close()
        https.close()
        Dispatchers.resetMain()
    }

    private fun save(
        server: MockWebServer = http,
        path: String = "",
        user: String = "",
        password: String = "",
        approved: ApprovedCertificate? = null,
    ) = app.save(server.address(path), user, password, approved)

    private fun open(path: RemotePath? = null, serverId: String? = "a") = app.open(path, serverId)

    private fun MockWebServer.next(): RecordedRequest = requireNotNull(takeRequest(10, TimeUnit.SECONDS))

    /** Answers every request with [answer], depending on the path. */
    private fun MockWebServer.serve(answer: (RecordedRequest) -> MockResponse) {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
    }

    private val rootPage = page("b.txt", "Sub/", "a.md")

    // Opening

    @Test
    fun `a folder opens at the saved address and its place below the root is found`() {
        save(path = "/pre/docs")
        http.enqueue(page("x", root = "/pre/"))
        val viewModel = open()
        val state = viewModel.awaitLoaded()
        assertEquals(RemotePath(listOf("docs")), state.path)
        assertEquals(state.path, state.startPath)
        assertEquals("/pre/docs/", http.next().url.encodedPath)

        http.enqueue(page("y", root = "/pre/"))
        assertEquals(listOf("y"), open(RemotePath(listOf("other"))).awaitLoaded().names())
        assertEquals("/pre/other/", http.next().url.encodedPath)
        assertNotNull(runBlocking { servers.find("a") }?.lastConnectedAt)
    }

    @Test
    fun `after a restart a deeper folder finds the root by itself`() {
        save(path = "/pre")
        http.serve { page(it.url.encodedPath.trim('/'), root = "/pre/".takeIf { _ -> it.url.encodedPath != "/pre/" }) }
        val state = open(RemotePath(listOf("docs"))).awaitLoaded()
        assertEquals("/pre/", http.next().url.encodedPath)
        assertEquals("/pre/docs/", http.next().url.encodedPath)
        assertEquals(RemotePath.ROOT, state.startPath)
    }

    @Test
    fun `a single file has its real name and a website its address`() {
        save()
        http.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "application/pdf")
                .setHeader("Content-Disposition", "inline; filename=\"report.pdf\"").body("12345").build(),
        )
        val viewModel = open()
        assertEquals(RemotePage.SingleFile("report.pdf", "application/pdf", 5), viewModel.awaitLoaded().page)

        http.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "text/html")
                .setHeader("Content-Disposition", "inline; filename=\"index.html\"").body("<h1>Hi</h1>").build(),
        )
        viewModel.refresh()
        assertEquals(RemotePage.Website(http.address().url), viewModel.await { it.page is RemotePage.Website }.page)
    }

    @Test
    fun `an address of a file opens although it is not a folder`() {
        save(path = "/docs/a.txt")
        http.serve { if (it.url.encodedPath.endsWith("/")) MockResponse(code = 404) else fileAnswer }
        assertEquals("a.txt", (open().awaitLoaded().page as RemotePage.SingleFile).name)
    }

    @Test
    fun `without a server nothing is open, also after it is deleted`() {
        assertTrue(open(serverId = null).state.value.isClosed)
        assertTrue(open(serverId = "gone").await { it.isClosed }.isClosed)
        save()
        http.enqueue(rootPage)
        val viewModel = open()
        viewModel.awaitLoaded()
        runBlocking { servers.delete("a") }
        assertNull(viewModel.await { it.isClosed }.page)
    }

    // Sorting and filtering

    @Test
    fun `sorting is asked from the server in the order that the label says`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        viewModel.awaitLoaded()
        assertEquals("sort=name&order=desc", http.next().url.query)

        viewModel.setSorting { it.copy(direction = SortDirection.DESC) }
        assertEquals("sort=name&order=asc", http.next().url.query)
        viewModel.setSorting { it.copy(field = SortField.SIZE) }
        assertEquals("sort=size&order=desc", http.next().url.query)
        viewModel.setSorting { it.copy(direction = SortDirection.ASC) }
        assertEquals("sort=size&order=asc", http.next().url.query)
        viewModel.setSorting { it.copy(field = SortField.DATE) }
        assertEquals("sort=date&order=asc", http.next().url.query)
        assertEquals(Sorting(SortField.DATE), runBlocking { settings.settings.first() }.sorting)
    }

    @Test
    fun `folders first is saved and needs no request`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        assertEquals(listOf("Sub", "b.txt", "a.md"), viewModel.awaitLoaded().names())
        viewModel.setSorting { it.copy(foldersFirst = false) }
        assertEquals(listOf("b.txt", "Sub", "a.md"), viewModel.await { it.sorting?.foldersFirst == false }.names())
        assertFalse(runBlocking { settings.settings.first() }.sorting.foldersFirst)

        // The settings screen can change it too.
        runBlocking { settings.update { it.copy(sorting = Sorting()) } }
        assertEquals("Sub", viewModel.await { it.sorting?.foldersFirst == true }.names().first())
        assertEquals(1, http.requestCount)
    }

    @Test
    fun `density is observed and saved without reloading the folder`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        assertEquals(BrowseDensity.DEFAULT, viewModel.awaitLoaded().density)

        viewModel.setDensity(BrowseDensity.COMPACT)
        assertEquals(BrowseDensity.COMPACT, viewModel.await { it.density == BrowseDensity.COMPACT }.density)
        assertEquals(BrowseDensity.COMPACT, runBlocking { settings.settings.first() }.browseDensity)

        // The settings screen can change it too.
        runBlocking { settings.update { it.copy(browseDensity = BrowseDensity.COMFORTABLE) } }
        assertEquals(BrowseDensity.COMFORTABLE, viewModel.await { it.density == BrowseDensity.COMFORTABLE }.density)
        assertEquals(1, http.requestCount)
    }

    @Test
    fun `hide dotfiles filters entries, syncs with settings, and works with foldersFirst and filter`() {
        save()
        http.serve { page(".env", "b.txt", ".git/", "Sub/", "a.md") }
        val viewModel = open()
        val loaded = viewModel.awaitLoaded()
        assertFalse(loaded.hideDotfiles)
        assertEquals(2, loaded.dotfileCount)
        assertEquals(listOf(".git", "Sub", ".env", "b.txt", "a.md"), loaded.names())

        // Toggling on hides dot-prefixed files and folders without reloading, while preserving dotfileCount.
        viewModel.setHideDotfiles(true)
        val hidden = viewModel.await { it.hideDotfiles }
        assertEquals(listOf("Sub", "b.txt", "a.md"), hidden.names())
        assertEquals(2, hidden.dotfileCount)
        assertTrue(runBlocking { settings.settings.first() }.hideDotfiles)

        // Works with foldersFirst = false and filter.
        viewModel.setSorting { it.copy(foldersFirst = false) }
        assertEquals(listOf("b.txt", "Sub", "a.md"), viewModel.await { it.sorting?.foldersFirst == false }.names())
        viewModel.setFilter("e")
        assertEquals(emptyList<String>(), viewModel.state.value.names())
        assertEquals(2, viewModel.state.value.dotfileCount)

        // Changing in SettingsStore updates BrowseState and reveals matching dotfiles immediately.
        runBlocking { settings.update { it.copy(hideDotfiles = false) } }
        val shown = viewModel.await { !it.hideDotfiles }
        assertEquals(listOf(".env"), shown.names())
        assertEquals(2, shown.dotfileCount)
        viewModel.setFilter("")
        assertEquals(listOf(".env", "b.txt", ".git", "Sub", "a.md"), viewModel.state.value.names())
        assertEquals(1, http.requestCount)
    }

    @Test
    fun `upload and createFile still see hidden dotfiles for clash and draft checks`() {
        save()
        http.serve { page(".env", "notes.md", "a.txt") }
        runBlocking {
            settings.update { it.copy(hideDotfiles = true) }
            // An unsaved draft for .env, which exists on the server but is hidden by hideDotfiles.
            app.drafts.create(RemoteRef("a", RemotePath(listOf(".env"))), TextDocument("secret=1"))
        }
        val viewModel = open()
        val loaded = viewModel.awaitLoaded()
        assertTrue(loaded.hideDotfiles)
        assertEquals(listOf("notes.md", "a.txt"), loaded.names())

        // Uploading a file with the same name as a hidden dotfile still raises an existing-name clash.
        val source = app.sources.add(".env", "new".toByteArray())
        viewModel.upload(listOf(source))
        val question = runBlocking { withTimeout(10_000) { viewModel.uploads.question.first { it != null } } }
        assertEquals(listOf(".env"), question?.files?.map { it.name })
        viewModel.uploads.dismiss()

        // createFile sees .env in the unfiltered folder entries, so .env's draft is not treated as a new-file draft.
        viewModel.createFile()
        val launch = runBlocking { withTimeout(10_000) { viewModel.editor.state.first { it != null } } }
        val opened = launch as EditorLaunch.Open
        val draft = runBlocking { app.drafts.find(opened.draftId) }
        assertEquals(RemotePath(listOf("notes-2.md")), draft?.path)
    }

    @Test
    fun `folder size requests skip dotfolders while hidden and fetch them lazily when unhidden`() {
        save()
        val api = "/__miniserve_internal/api"
        val sizeRequests = Collections.synchronizedList(mutableListOf<String>())
        val folderRequests = AtomicInteger()
        http.serve { request ->
            if (request.method == "POST") {
                val body = requireNotNull(request.body).utf8()
                sizeRequests += body
                MockResponse(body = if (".git" in body) "4.0 KiB" else "1.5 KiB")
            } else {
                folderRequests.incrementAndGet()
                page("Sub/", ".git/", "a.txt", sizeApi = api)
            }
        }
        runBlocking { settings.update { it.copy(hideDotfiles = true) } }

        val viewModel = open()
        val withSubSize = viewModel.await { it.folderSizes == mapOf("Sub" to "1.5 KiB") }
        assertTrue(withSubSize.hideDotfiles)
        assertEquals(1, folderRequests.get())
        assertEquals(listOf("""{"DirSize":"/Sub"}"""), sizeRequests)

        // Unhiding lazily fetches .git's size without reloading the folder HTML.
        viewModel.setHideDotfiles(false)
        val withBothSizes = viewModel.await { it.folderSizes.size == 2 }
        assertEquals(mapOf("Sub" to "1.5 KiB", ".git" to "4.0 KiB"), withBothSizes.folderSizes)
        assertEquals(1, folderRequests.get())
        assertEquals(listOf("""{"DirSize":"/Sub"}""", """{"DirSize":"/.git"}"""), sizeRequests)

        // Re-hiding and unhiding again does not re-request already resolved sizes.
        viewModel.setHideDotfiles(true)
        viewModel.await { it.hideDotfiles }
        viewModel.setHideDotfiles(false)
        viewModel.await { !it.hideDotfiles }
        assertEquals(1, folderRequests.get())
        assertEquals(2, sizeRequests.size)
    }

    @Test
    fun `an empty filter always shows everything, and no filter needs a request`() {
        save()
        http.serve { rootPage }
        val viewModel = open()
        val all = viewModel.awaitLoaded().names()
        fun shown() = viewModel.state.value.names()

        viewModel.toggleFilter()
        assertEquals(all, shown())
        viewModel.setFilter("S")
        assertEquals(listOf("Sub"), shown())
        viewModel.setFilter("SUBx")
        assertEquals(emptyList<String>(), shown())
        // Backspace, one letter at a time.
        for (text in listOf("SUB", "SU", "S")) {
            viewModel.setFilter(text)
            assertEquals(listOf("Sub"), shown())
        }
        viewModel.setFilter("")
        assertEquals(all, shown())
        viewModel.setFilter("a.md")
        assertEquals(listOf("a.md"), shown())
        viewModel.toggleFilter()
        assertEquals(all, shown())
        assertEquals(1, http.requestCount)
    }

    // Loading

    @Test
    fun `an older load neither ends the newer one nor replaces its result`() {
        save()
        http.enqueue(page("first"))
        val viewModel = open()
        viewModel.awaitLoaded()

        http.enqueue(page("old").newBuilder().headersDelay(1, TimeUnit.SECONDS).build())
        http.enqueue(page("new").newBuilder().headersDelay(2, TimeUnit.SECONDS).build())
        repeat(2) {
            http.next()
            viewModel.refresh()
        }
        http.next()
        // By now the first answer would have arrived.
        Thread.sleep(1_300)
        assertTrue(viewModel.state.value.isLoading)
        assertTrue(viewModel.state.value.isRefreshing)
        assertEquals(listOf("first"), viewModel.state.value.names())
        assertEquals(listOf("new"), viewModel.await { !it.isLoading }.names())
    }

    @Test
    fun `a failed refresh keeps the list, and trying again removes the error`() {
        save()
        http.enqueue(rootPage)
        val viewModel = open()
        viewModel.awaitLoaded()
        http.enqueue(MockResponse(code = 404))
        viewModel.refresh()
        val failed = viewModel.awaitFailure()
        assertEquals(ServerError.NotFound, failed.failure?.error)
        assertEquals(3, failed.names().size)
        assertFalse(failed.isRefreshing)
        http.enqueue(rootPage)
        viewModel.refresh()
        viewModel.await { !it.isLoading && it.failure == null }
    }

    @Test
    fun `only the views of a changed folder load again`() {
        save()
        http.serve { if (it.url.encodedPath == "/") rootPage else page("x", root = "/") }
        val root = open()
        root.awaitLoaded()
        val sub = open(RemotePath(listOf("Sub")))
        sub.awaitLoaded()
        repeat(2) { http.next() }

        runBlocking {
            files.announceChange(RemoteRef("other", RemotePath.ROOT))
            files.announceChange(RemoteRef("a", RemotePath(listOf("Sub", "deep"))))
            files.announceChange(RemoteRef("a", RemotePath(listOf("Sub"))))
        }
        assertEquals("/Sub/", http.next().url.encodedPath)
        runBlocking { files.announceChange(RemoteRef("a", RemotePath.ROOT)) }
        assertEquals("/", http.next().url.encodedPath)
        root.await { !it.isLoading }
        sub.await { !it.isLoading }
        assertEquals(4, http.requestCount)
    }

    // Questions

    @Test
    fun `a new password is saved once the server accepts it`() {
        save(user = "me", password = "old")
        http.serve { if (it.headers["Authorization"] == Credentials.basic("you", "new")) rootPage else passwordNeeded }
        val viewModel = open()
        fun awaitQuestion() = viewModel.await { it.question != null }.question as ConnectionResult.EnterPassword
        val question = awaitQuestion()
        assertTrue(question.wasRefused)
        assertEquals("me", question.attempt.user)

        viewModel.enterPassword("you", "wrong")
        assertTrue(awaitQuestion().wasRefused)
        assertEquals("old", runBlocking { passwords.find("a") })

        viewModel.enterPassword("you", "new")
        assertNull(viewModel.awaitLoaded().failure)
        assertEquals("new", runBlocking { passwords.find("a") })
        assertEquals("you", runBlocking { servers.find("a") }?.user)
    }

    @Test
    fun `a password or an order that cannot be stored is reported, and nothing changes`() {
        save(user = "me", password = "old")
        http.serve { if (it.headers["Authorization"] == Credentials.basic("me", "new")) rootPage else passwordNeeded }
        val viewModel = open()
        viewModel.await { it.question != null }
        folder.root.resolve(PasswordStore.PATH).whileFull {
            viewModel.enterPassword("me", "new")
            assertEquals(ServerError.CannotStore, viewModel.awaitFailure().failure?.error)
        }
        assertEquals("old", runBlocking { passwords.find("a") })
        viewModel.refresh()
        viewModel.await { it.question != null }
        viewModel.enterPassword("me", "new")
        assertNull(viewModel.awaitLoaded().failure)

        folder.root.resolve(SettingsStore.PATH).whileFull {
            viewModel.setSorting { it.copy(field = SortField.SIZE) }
            assertEquals(ServerError.CannotStore, viewModel.await { it.failure != null }.failure?.error)
        }
        assertEquals(Sorting(), viewModel.state.value.sorting)
        assertNotNull(viewModel.state.value.page)

        viewModel.refresh()
        assertNull(viewModel.await { !it.isLoading && it.failure == null }.failure)
        folder.root.resolve(SettingsStore.PATH).whileFull {
            viewModel.setDensity(BrowseDensity.COMPACT)
            assertEquals(ServerError.CannotStore, viewModel.await { it.failure != null }.failure?.error)
        }
        assertEquals(BrowseDensity.DEFAULT, viewModel.state.value.density)

        viewModel.refresh()
        assertNull(viewModel.await { !it.isLoading && it.failure == null }.failure)
        folder.root.resolve(SettingsStore.PATH).whileFull {
            viewModel.setHideDotfiles(true)
            assertEquals(ServerError.CannotStore, viewModel.await { it.failure != null }.failure?.error)
        }
        assertFalse(viewModel.state.value.hideDotfiles)
    }

    @Test
    fun `a dismissed password question returns when trying again`() {
        save(user = "me")
        http.serve { passwordNeeded }
        val viewModel = open()
        val question = viewModel.await { it.question != null }.question as ConnectionResult.EnterPassword
        assertFalse("Nothing was refused, because there is no password", question.wasRefused)
        viewModel.dismissQuestion()
        assertNotNull(viewModel.awaitFailure().failure)
        viewModel.refresh()
        viewModel.await { it.question != null }
    }

    @Test
    fun `a server that moved to HTTPS is updated only when asked`() {
        save(user = "me", password = "secret")
        http.serve { redirect(https.url("/").toString(), 301) }
        https.serve { if (it.headers["Authorization"] == null) passwordNeeded else rootPage }
        val viewModel = open()
        assertEquals(ServerError.NowUsesHttps(https.address().copy(host = http.hostName)), viewModel.awaitFailure().failure?.error)
        assertEquals(0, https.requestCount)

        viewModel.updateToHttps()
        assertTrue(viewModel.await { it.question != null }.question is ConnectionResult.ApproveCertificate)
        assertEquals(http.address(), runBlocking { servers.find("a") }?.address)

        viewModel.accept()
        val state = viewModel.await { it.page != null && !it.isLoading }
        assertNull(state.failure)
        val saved = requireNotNull(runBlocking { servers.find("a") })
        assertEquals(https.address(), saved.address)
        assertEquals(certificate.approved(), saved.approvedCertificate)
        assertNull("The first request has no password", https.next().headers["Authorization"])
    }

    @Test
    fun `a changed certificate is asked about`() {
        save(https, approved = HeldCertificate.Builder().build().approved())
        https.serve { rootPage }
        val viewModel = open()
        val question = viewModel.await { it.question != null }.question as ConnectionResult.ApproveCertificate
        assertTrue(question.problem is ServerError.ChangedCertificate)
        assertEquals(0, https.requestCount)
        viewModel.accept()
        viewModel.awaitLoaded()
        assertEquals(certificate.approved(), runBlocking { servers.find("a") }?.approvedCertificate)
    }

    // Changing the folder

    @Test
    fun `nothing is deleted before the user confirms it, and the list refreshes afterwards`() {
        save()
        var names = listOf("Sub/", "a.md")
        http.serve {
            if (it.method == "POST") names = listOf("Sub/")
            if (it.method == "POST") receiptFor(it) else page(*names.toTypedArray())
        }
        val viewModel = open()
        val entry = viewModel.awaitLoaded().visibleEntries().single { it.name == "a.md" }

        viewModel.askToDelete(entry)
        assertEquals(FolderAction.Delete(entry), viewModel.state.value.action)
        viewModel.dismissAction()
        viewModel.confirmDelete()
        assertNull(viewModel.state.value.action)
        assertEquals(1, http.requestCount)

        viewModel.askToDelete(entry)
        viewModel.confirmDelete()
        assertEquals(listOf("Sub"), viewModel.await { it.names().size == 1 && it.action == null }.names())
        http.next()
        assertEquals("/rm?path=/a.md", http.next().target)
        assertEquals("/", http.next().url.encodedPath)
    }

    @Test
    fun `a symlink is asked about with what would really be deleted`() {
        save()
        val rows = """<tr class="entry-type-file"><td><a class="symlink" href="/link">link</a>""" +
            """<a class="file">../outside.txt</a></td></tr>"""
        http.enqueue(pageWithRows(rows))
        val viewModel = open()
        val entry = viewModel.awaitLoaded().visibleEntries().single()
        viewModel.askToDelete(entry)
        val asked = viewModel.state.value.action as FolderAction.Delete
        val warning = requireNotNull(symlinkWarning(asked.entry))
        assertTrue(warning, "\"../outside.txt\"" in warning && "outside the shared folder" in warning)
        assertNotNull(symlinkWarning(entry.copy(symlinkTarget = null)))
        assertNull(symlinkWarning(entry.copy(isSymlink = false)))
        assertEquals("Only the list was loaded", 1, http.requestCount)
    }

    @Test
    fun `a refused delete says why and loads the folder again`() {
        save()
        http.serve { if (it.method == "POST") MockResponse(code = 403) else rootPage }
        val viewModel = open()
        viewModel.askToDelete(viewModel.awaitLoaded().visibleEntries().first())
        viewModel.confirmDelete()
        val action = viewModel.await { it.action?.error != null }.action as FolderAction.Delete
        assertEquals(ServerError.Http(403, null), action.error)
        assertFalse(action.isRunning)
        // The list, the delete, the check whether the item is gone, and the refresh.
        repeat(4) { http.next() }
    }

    @Test
    fun `a new folder appears, and a name that is taken is refused`() {
        save()
        var names = listOf("Sub/")
        http.serve {
            if (it.method == "POST") names = listOf("Sub/", "new/")
            if (it.method == "POST") receiptFor(it) else page(*names.toTypedArray())
        }
        val viewModel = open()
        viewModel.awaitLoaded()
        viewModel.askForNewFolder()
        viewModel.createFolder("Sub")
        assertEquals(ServerError.NameTaken("Sub"), viewModel.await { it.action?.error != null }.action?.error)
        assertEquals(listOf("Sub"), viewModel.state.value.names())
        viewModel.createFolder("new")
        assertEquals(listOf("Sub", "new"), viewModel.await { it.names().size == 2 && it.action == null }.names())
    }

    @Test
    fun `names that miniserve reads differently are refused while typing`() {
        listOf("", "new folder", "a%2Fb", ".hidden", "ü").forEach { assertNull(it, nameProblem(it)) }
        listOf("a/b", "a\\b", ".", "..").forEach { assertNotNull(it, nameProblem(it)) }
    }
}
