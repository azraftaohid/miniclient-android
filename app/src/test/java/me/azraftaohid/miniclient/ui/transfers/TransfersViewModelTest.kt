package me.azraftaohid.miniclient.ui.transfers

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.editing.FakeMiniserve
import me.azraftaohid.miniclient.editing.quickWebServer
import me.azraftaohid.miniclient.protocol.address
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferItem
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferProgress
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.ui.browse.BrowseSetup
import me.azraftaohid.miniclient.ui.browse.awaitLoaded
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class TransfersViewModelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val nas = FakeMiniserve()
    private val server = quickWebServer(nas)
    private lateinit var app: BrowseSetup
    private lateinit var screen: TransfersViewModel

    @Before
    fun start() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        server.start()
        app = BrowseSetup(folder.root)
        app.save(server.address())
        screen = TransfersViewModel(app.transfers, app.servers)
    }

    @After
    fun stop() {
        screen.viewModelScope.cancel()
        app.close()
        server.close()
        Dispatchers.resetMain()
    }

    private fun await(condition: (TransfersState) -> Boolean): TransfersState = runBlocking {
        withTimeout(10_000) { screen.state.first(condition) }
    }

    /** Waits until the transfers have these states. The newest comes first. */
    private fun awaitStates(vararg states: TransferState) =
        await { state -> state.rows?.map { it.item.state } == states.toList() }

    private fun download(name: String) = runBlocking {
        app.transfers.download(RemoteRef("a", RemotePath(listOf(name))), TransferKind.DOWNLOAD_FILE, name)
    }

    private fun upload(name: String) = runBlocking {
        app.transfers.upload(app.sources.add(name, "new".toByteArray()), RemoteRef("a", RemotePath.ROOT))
    }

    @Test
    fun `transfers are filtered by how they stand`() {
        nas.files["a.txt"] = "a"
        download("a.txt")
        awaitStates(TransferState.COMPLETED)
        download("missing.txt")
        awaitStates(TransferState.FAILED, TransferState.COMPLETED)
        upload("a.txt")
        val state = awaitStates(TransferState.NEEDS_DECISION, TransferState.FAILED, TransferState.COMPLETED)
        assertEquals(setOf("NAS"), state.rows?.map { it.server }?.toSet())
        assertTrue(state.hasUnfinished && state.hasEnded)

        val expected = mapOf(
            TransferFilter.ALL to listOf("a.txt", "missing.txt", "a.txt"),
            TransferFilter.UNFINISHED to listOf("a.txt"),
            TransferFilter.COMPLETED to listOf("a.txt"),
            TransferFilter.FAILED to listOf("missing.txt"),
        )
        for ((filter, names) in expected) {
            screen.show(filter)
            assertEquals("$filter", names, await { it.filter == filter }.visible.map { it.item.name })
        }
    }

    @Test
    fun `retrying, cancelling and clearing`() {
        val id = download("a.txt")
        awaitStates(TransferState.FAILED)
        nas.files["a.txt"] = "a"
        screen.retry(id)
        awaitStates(TransferState.COMPLETED)

        nas.files["b.txt"] = "old"
        val first = upload("b.txt")
        upload("b.txt")
        awaitStates(TransferState.NEEDS_DECISION, TransferState.NEEDS_DECISION, TransferState.COMPLETED)
        screen.cancel(first)
        awaitStates(TransferState.NEEDS_DECISION, TransferState.CANCELLED, TransferState.COMPLETED)
        screen.cancelAll()
        awaitStates(TransferState.CANCELLED, TransferState.CANCELLED, TransferState.COMPLETED)

        screen.clearFinished()
        awaitStates()
        assertEquals("The file stays", listOf("a.txt"), app.downloads.published.map { it.name })
        assertEquals("old", nas.files["b.txt"])
    }

    @Test
    fun `a name that was taken in the meantime is asked about here`() {
        nas.files["a.txt"] = "old"
        val id = upload("a.txt")
        val row = awaitStates(TransferState.NEEDS_DECISION).visible.single()
        assertEquals(ServerError.NameTaken("a.txt").message, row.message)
        assertEquals("old", nas.files["a.txt"])
        screen.decide(id, ExistingName.REPLACE)
        awaitStates(TransferState.COMPLETED)
        assertEquals("new", nas.files["a.txt"])
    }

    @Test
    fun `a downloaded file is passed on only if it is still there`() {
        nas.files["a.md"] = "a"
        download("a.md")
        val row = awaitStates(TransferState.COMPLETED).visible.single()
        assertTrue(row.canOpen)

        fun request(use: FileUse): FileRequest {
            screen.use(row.item, use)
            return runBlocking { withTimeout(10_000) { screen.request.first { it != null } } }.let(::requireNotNull)
                .also { screen.finishRequest() }
        }
        assertEquals(FileRequest(FileUse.OPEN, row.item.uri, "text/markdown"), request(FileUse.OPEN))
        assertEquals(FileRequest(FileUse.SHARE, row.item.uri, "text/markdown"), request(FileUse.SHARE))
        assertNull(screen.request.value)

        // The user has deleted it.
        app.downloads.unpublish(requireNotNull(row.item.uri))
        assertNull(request(FileUse.OPEN).uri)
    }

    // What the folder screen starts (`R-19`, `R-20`, `PROT-04`)

    @Test
    fun `files and folders are downloaded under their own names`() {
        nas.files["a.txt"] = "a"
        val root = app.open().also { it.awaitLoaded() }
        root.download(root.state.value.visibleEntries().single { it.name == "a.txt" })
        assertEquals("a", awaitStates(TransferState.COMPLETED).run { app.downloads.published.single().readText() })

        // The answer does not matter here.
        root.downloadArchive(ArchiveFormat.TAR_GZ)
        nas.folders += "sub"
        app.open(RemotePath(listOf("sub"))).also { it.awaitLoaded() }.downloadArchive(ArchiveFormat.ZIP)
        val items = await { it.rows?.size == 3 }.rows.orEmpty().map { it.item }
        assertEquals(listOf("sub.zip", "NAS.tar.gz", "a.txt"), items.map { it.name })
        assertEquals(listOf(TransferKind.DOWNLOAD_ZIP, TransferKind.DOWNLOAD_TAR_GZ), items.take(2).map { it.kind })
        assertEquals(listOf(RemotePath(listOf("sub")), RemotePath.ROOT), items.take(2).map { it.path })
    }

    @Test
    fun `a single file and a website are downloaded from the address itself`() {
        val headers = MockResponse.Builder().setHeader("Content-Type", "text/plain")
            .setHeader("Content-Disposition", "inline; filename=\"Real name.txt\"").body("x").build()
        nas.instead = { headers }
        app.open().also { it.awaitLoaded() }.downloadPage()
        awaitStates(TransferState.COMPLETED)
        assertEquals("Real name.txt", app.downloads.published.single().name)

        nas.instead = { headers.newBuilder().setHeader("Content-Type", "text/html").build() }
        app.open().also { it.awaitLoaded() }.downloadPage()
        val item = await { it.rows?.size == 2 }.rows.orEmpty().first().item
        assertEquals(TransferKind.DOWNLOAD_PAGE to "NAS.html", item.kind to item.name)
    }

    // The words on the cards (`INV-25`)

    private fun row(
        state: TransferState,
        kind: TransferKind = TransferKind.DOWNLOAD_FILE,
        message: String? = null,
        progress: TransferProgress? = null,
        size: Long? = 2_048,
        server: String? = null,
    ) = TransferRow(
        TransferItem("1", "a", RemotePath.ROOT, kind, "x", state, message, size = size), progress, server = server,
    )

    @Test
    fun `status and metadata are separated cleanly`() {
        val completedDownload = row(TransferState.COMPLETED, TransferKind.DOWNLOAD_FILE, server = "NAS")
        assertEquals("Saved to Downloads/MiniClient", completedDownload.status)
        assertEquals("2.0 KiB • NAS", completedDownload.meta)

        val completedUpload = row(TransferState.COMPLETED, TransferKind.UPLOAD, server = "NAS")
        assertEquals("Uploaded", completedUpload.status)
        assertEquals("2.0 KiB • NAS", completedUpload.meta)

        for (state in listOf(
            TransferState.NEEDS_DECISION,
            TransferState.CANCELLED,
            TransferState.PAUSED,
            TransferState.QUEUED,
        )) {
            assertEquals("$state", "2.0 KiB • NAS", row(state, server = "NAS").meta)
        }

        assertEquals("NAS", row(TransferState.FAILED, size = null, server = "NAS").meta)
        assertNull(row(TransferState.FAILED, size = null, server = null).meta)

        val half = TransferProgress(1_024, 2_048, bytesPerSecond = 512)
        for (state in listOf(TransferState.RUNNING, TransferState.HASHING)) {
            assertEquals("$state with server", "NAS", row(state, progress = half, server = "NAS").meta)
            assertNull("$state without server", row(state, progress = half, server = null).meta)
        }
    }

    @Test
    fun `progress shows amount and speed`() {
        val half = TransferProgress(1_024, 2_048, bytesPerSecond = 512)
        val running = row(TransferState.RUNNING, progress = half)
        assertEquals("1.0 KiB of 2.0 KiB • 512 B/s", running.status)
        assertEquals(0.5f, running.fraction)
        assertEquals("Preparing • 1.0 KiB of 2.0 KiB", row(TransferState.HASHING, progress = half).status)
        val archive = row(TransferState.RUNNING, progress = half.copy(totalBytes = null))
        assertEquals("1.0 KiB • 512 B/s" to null, archive.status to archive.fraction)
        assertEquals("Connecting", row(TransferState.RUNNING).status)
    }

    @Test
    fun `every state says something, and offers what is possible`() {
        for (state in TransferState.entries) {
            val row = row(state)
            assertTrue("$state", row.status.isNotBlank())
            assertEquals("$state", state.isUnfinished, row.canCancel)
            assertTrue("$state", !state.isUnfinished || row.canRetry || state.isActive || state == TransferState.NEEDS_DECISION)
        }
        val paused = row(TransferState.PAUSED, message = TransferEngine.TAP_MESSAGE)
        assertEquals("Waiting" to TransferEngine.TAP_MESSAGE, paused.status to paused.message)
        val broken = row(TransferState.FAILED, message = ServerError.BrokenArchive.message)
        assertEquals(ServerError.BrokenArchive.message, broken.message)
    }

    @Test
    fun `a tar archive says that it cannot be checked`() {
        assertNotNull(row(TransferState.COMPLETED, TransferKind.DOWNLOAD_TAR).message)
        for (kind in TransferKind.entries - TransferKind.DOWNLOAD_TAR) {
            assertNull("$kind", row(TransferState.COMPLETED, kind).message)
        }
    }
}
