package me.azraftaohid.miniclient.editing

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.ServerRemover
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.transfers.DownloadsInFolder
import me.azraftaohid.miniclient.transfers.SourcesInMemory
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferQueue

/** Everything behind an editor, as `AppGraph` builds it. */
internal class SaveSetup(private val root: File) : AutoCloseable {
    private val scope = JsonStore.defaultScope()
    private val key = newKey()
    val servers = ServerStore(root, root, scope)
    private val passwords = PasswordStore(root, SecretBox { key }, scope)

    val settings = SettingsStore(root, root, scope)
    val clients = HttpClients()
    val files = RemoteFiles(servers, passwords, clients)
    val drafts = DraftStore(root)

    /** If a test changes this to 0 during a request, the saver hears the answer an hour after it has asked. */
    @Volatile var hoursUntilNow = 0
    val saver = DocumentSaver(drafts, files, scope) { System.currentTimeMillis() - hoursUntilNow * 3_600_000L }
    val transfers = TransferEngine(
        TransferQueue(root, scope), files, DownloadsInFolder(root.resolve("downloads")), SourcesInMemory(), scope,
    )
    val remover = ServerRemover(
        servers, passwords, settings, clients, drafts, transfers, root.resolve("preview"), root.resolve("damaged"),
    )

    private val closed = CompletableDeferred<Unit>()

    init {
        // Runs after the stores have closed their files, because they have registered before.
        scope.coroutineContext.job.invokeOnCompletion { closed.complete(Unit) }
    }

    /** Saves the server with the ID `a`. */
    suspend fun addServer(address: ServerAddress, approvedCertificate: ApprovedCertificate? = null) =
        servers.save(ServerProfile("a", "NAS", address, approvedCertificate = approvedCertificate, createdAt = 1))

    /** Opens a file of the server for editing. */
    suspend fun edit(file: RemotePath): Draft {
        val bytes = files.readBytes("a", file, limitBytes = 1_000_000)
        val listing = files.open("a", requireNotNull(file.parent), Sorting()) as RemotePage.Folder
        return drafts.create(
            RemoteRef("a", file),
            requireNotNull(TextDocument.decodeOrNull(bytes)),
            sha256Of(bytes),
            isSymlink = listing.entries.single { it.name == file.name }.isSymlink,
        )
    }

    suspend fun createNew(file: RemotePath): Draft = drafts.create(RemoteRef("a", file), TextDocument(""))

    /** The draft as the app finds it after it was killed. */
    suspend fun storedDraft(id: String): Draft? = DraftStore(root).find(id)

    /**
     * Stops all work and breaks all connections at once, as if Android had killed the app. Another setup can use the
     * same folder after [awaitClosed].
     */
    override fun close() {
        scope.cancel()
        // Otherwise the threads would live on for a minute.
        clients.external.dispatcher.executorService.shutdown()
        clients.external.connectionPool.evictAll()
    }

    suspend fun awaitClosed() = closed.await()
}

internal fun versionOf(content: String) = RemoteVersion(sha256Of(content.toByteArray()))

/** Fails instead of hanging. A `runBlocking` inside [block] would keep the timeout from working. */
internal fun <T> runInTime(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(60_000, block) }
