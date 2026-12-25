package me.azraftaohid.miniclient.transfers

import java.io.File
import javax.crypto.SecretKey
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.newKey

/** How many connections are sending or receiving right now. OkHttp's count of calls ends with the headers. */
internal val HttpClients.activeConnections: Int
    get() = external.connectionPool.run { connectionCount() - idleConnectionCount() }

/**
 * Everything behind the transfers, as `AppGraph` builds it.
 *
 * After [close] and [awaitClosed], another setup with the same [root] and [key] is the app after a restart.
 */
internal class TransferSetup(
    root: File,
    val sources: SourcesInMemory = SourcesInMemory(),
    key: SecretKey = newKey(),
    time: TimeSource = TimeSource.Monotonic,
    wait: suspend (Duration) -> Unit = { delay(it) },
) : AutoCloseable {
    private val stores = JsonStore.defaultScope()

    /** As in the app, not the one of the stores. A transfer that writes its last state would wait for itself. */
    private val work = JsonStore.defaultScope()
    val servers = ServerStore(root, root, stores)
    val passwords = PasswordStore(root, SecretBox { key }, stores)
    val clients = HttpClients()
    val files = RemoteFiles(servers, passwords, clients)
    val queue = TransferQueue(root, stores)
    val downloads = DownloadsInFolder(root.resolve("Download"))
    val engine = TransferEngine(queue, files, downloads, sources, work, time, wait)

    private val closed = CompletableDeferred<Unit>()

    init {
        // Runs after the stores have closed their files, because they have registered before.
        stores.coroutineContext.job.invokeOnCompletion { closed.complete(Unit) }
    }

    suspend fun addServer(address: ServerAddress, id: String = "a", user: String = "", password: String = "") {
        servers.save(ServerProfile(id, "NAS", address, user, createdAt = 1))
        if (password.isNotEmpty()) passwords.save(id, password)
    }

    /** Starts a download, and returns its ID. */
    suspend fun download(
        path: RemotePath,
        kind: TransferKind = TransferKind.DOWNLOAD_FILE,
        name: String = requireNotNull(path.name),
        serverId: String = "a",
    ): String = engine.download(RemoteRef(serverId, path), kind, name)

    /** Starts the upload of a new file on the phone, and returns its ID. */
    suspend fun upload(
        name: String,
        content: ByteArray,
        ifExists: ExistingName = ExistingName.ASK,
        folder: RemotePath = RemotePath.ROOT,
    ): String = engine.upload(sources.add(name, content), RemoteRef("a", folder), ifExists)

    /**
     * Fails if the item does not meet [condition] within 30 seconds. On a busy machine, the fork's debug build can need
     * nearly ten for a small `.tar.gz`.
     */
    suspend fun awaitItem(id: String, condition: (TransferItem) -> Boolean): TransferItem =
        withTimeoutOrNull(30_000) {
            engine.items.mapNotNull { items -> items.find { it.id == id } }.first(condition)
        } ?: throw AssertionError("Not what was expected within 30 seconds: ${queue.find(id)}")

    suspend fun awaitState(id: String, state: TransferState): TransferItem = awaitItem(id) { it.state == state }

    /** Waits until the transfer is over, and returns how it ended. */
    suspend fun awaitEnd(id: String): TransferItem = awaitItem(id) { !it.state.isUnfinished }

    /** The queue shows a change before it is on the disk. Without this, a restart could still miss the last one. */
    suspend fun awaitStored() {
        // Waits until the queue has written.
        queue.items.first()
    }

    /** Stops all work and breaks all connections at once, as if Android had killed the app. */
    override fun close() {
        stores.cancel()
        work.cancel()
        // Otherwise the threads would live on for a minute.
        clients.external.dispatcher.executorService.shutdown()
        clients.external.connectionPool.evictAll()
    }

    suspend fun awaitClosed() {
        closed.await()
        work.coroutineContext.job.join()
    }
}
