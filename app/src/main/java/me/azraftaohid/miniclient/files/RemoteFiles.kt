package me.azraftaohid.miniclient.files

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.Listing
import me.azraftaohid.miniclient.protocol.ListingEntry
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.ServerPage
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo

/** What a location on a server turned out to be (Blueprint section 5.3). */
sealed interface RemotePage {
    /**
     * @property path the folder's location below the server's root
     * @property entries in the order that was asked for
     */
    data class Folder(
        val path: RemotePath,
        val entries: List<RemoteEntry>,
        val canUpload: Boolean,
        val canCreateFolder: Boolean,
        val canDelete: Boolean,
        val hasArchives: Boolean,
    ) : RemotePage

    /**
     * The location is one file, for example because the server shares nothing else.
     *
     * @property contentType the MIME type as the server sent it
     * @property size in bytes, or null if unknown
     */
    data class SingleFile(val name: String, val contentType: String?, val size: Long?) : RemotePage

    /** The server shows its own web page at [url] instead of a folder. */
    data class Website(val url: String) : RemotePage
}

/**
 * @property size as the server writes it, or null for folders
 * @property modified how long ago the item was changed, or the date if the server does not say
 * @property symlinkTarget where a symlink leads, if the server says so
 */
data class RemoteEntry(
    val name: String,
    val isFolder: Boolean,
    val size: String?,
    val modified: String?,
    val isSymlink: Boolean,
    val symlinkTarget: String?,
)

/**
 * The only way for screens to read or change what is on a server (Blueprint section 3.2). Paths are relative
 * to the server's root, which can be above the saved address. All functions throw [ServerException] if they fail.
 */
class RemoteFiles(
    private val servers: ServerStore,
    private val passwords: PasswordStore,
    private val clients: HttpClients,
) {
    private class KnownRoot(val address: ServerAddress, val root: RemotePath)

    /** By server ID. Only a folder's page tells where the root is (`B-4`). */
    private val roots = ConcurrentHashMap<String, KnownRoot>()

    private val changes = MutableSharedFlow<RemoteRef>(extraBufferCapacity = 64)

    /** The folders whose content has changed. Every open view of such a folder reloads (`INV-26`). */
    val changedFolders: SharedFlow<RemoteRef> = changes.asSharedFlow()

    suspend fun announceChange(folder: RemoteRef) = changes.emit(folder)

    /** @param folder null opens the server's saved address (`A-15`) */
    suspend fun open(serverId: String, folder: RemotePath?, sorting: Sorting): RemotePage {
        val server = find(serverId)
        val address = server.address
        if (folder == null) return openAddress(server, sorting).toRemotePage(address)
        val root = findRoot(server)
        val page = apiFor(server, root).openFolder(folder, sorting)
        rememberRoot(server, page)
        return page.toRemotePage(address.copy(path = RemotePath(root.segments + folder.segments)))
    }

    /** Where the saved address of [server] is below its root, or null as long as nobody knows. */
    fun startPathOf(server: ServerProfile): RemotePath? {
        val root = knownRoot(server) ?: return null
        return RemotePath(server.address.path.segments.drop(root.segments.size))
    }

    private suspend fun openAddress(server: ServerProfile, sorting: Sorting): ServerPage {
        val api = apiFor(server, server.address.path)
        val page = try {
            api.openFolder(RemotePath.ROOT, sorting)
        } catch (e: ServerException) {
            // The address can lead to a file, which does not have to exist as a folder.
            if (e.error != ServerError.NotFound || server.address.path.isRoot) throw e
            api.openAddress()
        }
        rememberRoot(server, page)
        return page
    }

    private fun knownRoot(server: ServerProfile): RemotePath? =
        roots[server.id]?.takeIf { it.address == server.address }?.root
            // The root is never below the address.
            ?: RemotePath.ROOT.takeIf { server.address.path.isRoot }

    /** After Android has restarted the app, a folder can be opened before the address was. */
    private suspend fun findRoot(server: ServerProfile): RemotePath =
        knownRoot(server) ?: (openAddress(server, Sorting()) as? ServerPage.Folder)?.listing?.root ?: server.address.path

    private fun rememberRoot(server: ServerProfile, page: ServerPage) {
        if (page is ServerPage.Folder) roots[server.id] = KnownRoot(server.address, page.listing.root)
    }

    private suspend fun find(serverId: String): ServerProfile =
        servers.find(serverId) ?: throw ServerException(ServerError.NotFound)

    private suspend fun apiFor(server: ServerProfile, root: RemotePath) =
        MiniserveApi(clients, passwords.accessTo(server), root)
}

/** @param address where the page was found */
private fun ServerPage.toRemotePage(address: ServerAddress): RemotePage = when (this) {
    is ServerPage.Folder -> listing.toFolder()
    is ServerPage.File ->
        RemotePage.SingleFile(info.name ?: address.path.name ?: address.host, info.contentType, info.size)
    is ServerPage.Website -> RemotePage.Website(address.url)
}

private fun Listing.toFolder() = RemotePage.Folder(
    path = path,
    // Names identify the items on the screen, so a broken page must not repeat one.
    entries = entries.distinctBy { it.name }.map { it.toRemoteEntry() },
    canUpload = canUpload,
    canCreateFolder = canCreateFolder,
    canDelete = canDelete,
    hasArchives = archiveFormats.isNotEmpty(),
)

private fun ListingEntry.toRemoteEntry() = RemoteEntry(
    name = name,
    isFolder = isFolder,
    size = size,
    modified = modifiedAgo ?: modified,
    isSymlink = isSymlink,
    symlinkTarget = symlinkTarget,
)
