package me.azraftaohid.miniclient.ui.browse

import androidx.lifecycle.viewModelScope
import java.io.File
import java.net.InetAddress
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.ApprovedCertificate
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.newKey
import me.azraftaohid.miniclient.transfers.DownloadsInFolder
import me.azraftaohid.miniclient.transfers.SourcesInMemory
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferQueue

/** Everything behind the folder screens, as `AppGraph` builds it. The main dispatcher must be set. */
internal class BrowseSetup(root: File, private val clients: HttpClients = HttpClients()) : AutoCloseable {
    private val scope = JsonStore.defaultScope()
    private val key = newKey()
    private val opened = mutableListOf<BrowseViewModel>()

    val servers = ServerStore(root, root, scope)
    val passwords = PasswordStore(root, SecretBox { key }, scope)
    val settings = SettingsStore(root, root, scope)
    val drafts = DraftStore(root)
    val files = RemoteFiles(servers, passwords, clients)

    /** Not the scope of the stores. A transfer that writes its last state would wait for itself. */
    private val work = JsonStore.defaultScope()
    val downloads = DownloadsInFolder(root.resolve("Download"))
    val sources = SourcesInMemory()
    val transfers = TransferEngine(TransferQueue(root, scope), files, downloads, sources, work)

    /** Saves the server with the ID `a`. */
    fun save(
        address: ServerAddress,
        user: String = "",
        password: String = "",
        approved: ApprovedCertificate? = null,
    ) = runBlocking {
        servers.save(ServerProfile("a", "NAS", address, user, approved, createdAt = 1))
        if (password.isNotEmpty()) passwords.save("a", password)
    }

    fun open(path: RemotePath? = null, serverId: String? = "a") = BrowseViewModel(
        serverId, path, files, servers, passwords, settings,
        ServerConnector(clients) { listOf(InetAddress.getByName("192.168.1.5")) },
        ServerSaver(servers, passwords) { clients.evict(passwords.accessTo(it)) },
        drafts, transfers, sources,
    ).also(opened::add)

    override fun close() {
        opened.forEach { it.viewModelScope.cancel() }
        work.cancel()
        scope.cancel()
    }
}

internal fun BrowseViewModel.await(condition: (BrowseState) -> Boolean): BrowseState = runBlocking {
    withTimeout(10_000) { state.first(condition) }
}

internal fun BrowseViewModel.awaitLoaded() = await { it.page != null && !it.isLoading }

internal fun BrowseViewModel.awaitFailure() = await { it.failure != null && !it.isLoading }

/** The names on the screen, in the same order. */
internal fun BrowseState.names(): List<String> = visibleEntries().map { it.name }
