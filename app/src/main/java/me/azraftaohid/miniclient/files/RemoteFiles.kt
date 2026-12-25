package me.azraftaohid.miniclient.files

import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerAddress
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.TextDocument
import me.azraftaohid.miniclient.core.TypedAddress
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.FileContent
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.Listing
import me.azraftaohid.miniclient.protocol.ListingEntry
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.ServerPage
import me.azraftaohid.miniclient.protocol.UploadFile
import me.azraftaohid.miniclient.protocol.readExternalImage
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo

/** What a location on a server turned out to be (Blueprint section 5.3). */
sealed interface RemotePage {
    /**
     * @property path the folder's location below the server's root
     * @property entries in the order that was asked for
     * @property archiveFormats in which the folder can be downloaded
     * @property acceptedUploads MIME types, or extensions such as `.md`. Empty if the server accepts everything.
     * @property readmeName the README that belongs under the list, or null. It is an ordinary file (`B-23`).
     * @property sizeApiPath for [RemoteFiles.resolveFolderSizes]. It is there even if the server has no sizes (`B-15`).
     */
    data class Folder(
        val path: RemotePath,
        val entries: List<RemoteEntry>,
        val canUpload: Boolean,
        val canCreateFolder: Boolean,
        val canDelete: Boolean,
        val archiveFormats: Set<ArchiveFormat>,
        val acceptedUploads: List<String>,
        val readmeName: String?,
        val sizeApiPath: String?,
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
 * @property isSymlink false can also mean that the server does not mark links (`B-16`)
 * @property symlinkTarget where a symlink leads, if the server says so
 * @property link the URL to copy or share, exactly as the server links to the item, without any password
 */
data class RemoteEntry(
    val name: String,
    val isFolder: Boolean,
    val size: String?,
    val modified: String?,
    val isSymlink: Boolean,
    val symlinkTarget: String?,
    val canDelete: Boolean,
    val link: String,
)

/**
 * What the server says about a file without sending it.
 *
 * @property contentType the MIME type as the server sent it
 * @property size in bytes, or null if unknown
 */
data class RemoteFileInfo(val name: String, val contentType: String?, val size: Long?)

/**
 * The text of a file, for reading it.
 *
 * @property isEditable whether an editor could write the text back without changing anything else (`A-6`, `INV-10`).
 *   If false, some characters can look different from what the author typed.
 * @property size in bytes, as the file is stored
 */
class RemoteText(val text: String, val isEditable: Boolean, val size: Long)

/** Where a link in a document leads. */
sealed interface RemoteLink {
    data class File(val path: RemotePath) : RemoteLink

    data class Folder(val path: RemotePath) : RemoteLink

    /** Not below the root of the document's server. */
    data class External(val url: String) : RemoteLink
}

/**
 * @property tag the same for a file and a link to it, because miniserve builds it from the file's number on the disk.
 *   Two files never have the same one. Null if the server sends none.
 */
class TaggedBytes(val bytes: ByteArray, val tag: String?)

/** @property mimeType always one for images, without parameters */
class RemoteImage(val bytes: ByteArray, val mimeType: String)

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

    /** Whether the server accepts uploads, by the folders that were opened. */
    private val uploadFolders = ConcurrentHashMap<RemoteRef, Boolean>()

    /** What is known about folder sizes, by server ID. */
    private val sizeSupport = ConcurrentHashMap<String, SizeSupport>()

    private class SizeSupport {
        val probe = Mutex()

        /** Null until one folder was asked for. */
        var isOn: Boolean? = null
    }

    private val changes = MutableSharedFlow<RemoteRef>(extraBufferCapacity = 64)

    /** The folders whose content has changed. Every open view of such a folder reloads (`INV-26`). */
    val changedFolders: SharedFlow<RemoteRef> = changes.asSharedFlow()

    private val fileChanges = MutableSharedFlow<RemoteRef>(extraBufferCapacity = 64)

    /** The files that this app has uploaded or deleted, or tried to. An open view of one is outdated (`EDIT-02`). */
    val changedFiles: SharedFlow<RemoteRef> = fileChanges.asSharedFlow()

    suspend fun announceChange(folder: RemoteRef) = changes.emit(folder)

    /** Call this after `transfers` has uploaded [file], or may have. Views of the file and its folder reload. */
    suspend fun announceUpload(file: RemoteRef) {
        fileChanges.emit(file)
        file.path.parent?.let { announceChange(RemoteRef(file.serverId, it)) }
    }

    /** Forgets what the server could do before. Call this whenever the user connects to it. */
    fun startConnection(serverId: String) {
        sizeSupport.remove(serverId)
        uploadFolders.keys.removeIf { it.serverId == serverId }
    }

    /** @param folder null opens the server's saved address (`A-15`) */
    suspend fun open(serverId: String, folder: RemotePath?, sorting: Sorting): RemotePage {
        val server = find(serverId)
        val address = server.address
        if (folder == null) return openAddress(server, sorting).toRemotePage(address).also { rememberUploads(server, it) }
        val root = findRoot(server)
        val page = apiFor(server, root).openFolder(folder, sorting)
        rememberRoot(server, page)
        return page.toRemotePage(address.copy(path = RemotePath(root.segments + folder.segments)))
            .also { rememberUploads(server, it) }
    }

    private fun rememberUploads(server: ServerProfile, page: RemotePage) {
        if (page is RemotePage.Folder) uploadFolders[RemoteRef(server.id, page.path)] = page.canUpload
    }

    /** Whether the server accepts uploads to [folder], or null if the app has not opened it since it connected. */
    fun knownUploadPermission(folder: RemoteRef): Boolean? = uploadFolders[folder]

    /** Like [knownUploadPermission], but opens the folder if necessary. */
    suspend fun canUploadTo(folder: RemoteRef): Boolean = knownUploadPermission(folder)
        ?: ((open(folder.serverId, folder.path, Sorting()) as? RemotePage.Folder)?.canUpload == true)

    /**
     * Asks for a file's name, type and size. The name is the server's own, because an address that leads to a file
     * does not have to contain it (`PROT-04`).
     *
     * @param file the root stands for the server's saved address, if that leads to a file
     */
    suspend fun fileInfo(serverId: String, file: RemotePath): RemoteFileInfo {
        val server = find(serverId)
        val info = apiFor(server, findRootOf(file, server)).fileInfo(file)
        val name = file.name ?: info.name ?: server.address.path.name ?: server.address.host
        return RemoteFileInfo(name, info.contentType, info.size)
    }

    /**
     * Reads an image of up to [Limits.LOAD_IMAGE] into memory. It is never written to the phone (`SEC-04`).
     *
     * @param file as in [fileInfo]
     */
    suspend fun readImage(serverId: String, file: RemotePath): ByteArray = readBytes(serverId, file, Limits.LOAD_IMAGE)

    /**
     * Reads a file into memory, exactly as it is stored. Fails with [ServerError.TooLarge] as soon as there are
     * more than [limitBytes] (`INV-27`).
     *
     * @param file as in [fileInfo]
     */
    suspend fun readBytes(serverId: String, file: RemotePath, limitBytes: Long): ByteArray =
        readTagged(serverId, file, limitBytes).bytes

    /** Like [readBytes], but also tells whether two names stand for the same file. */
    suspend fun readTagged(serverId: String, file: RemotePath, limitBytes: Long): TaggedBytes {
        val server = find(serverId)
        val content = apiFor(server, findRootOf(file, server)).readFile(file, limitBytes)
        return TaggedBytes(content.bytes, content.info.etag)
    }

    /** The file's tag, without reading the file. As long as it stays the same, so does the content. */
    suspend fun tagOf(serverId: String, file: RemotePath): String? {
        val server = find(serverId)
        return apiFor(server, findRootOf(file, server)).fileInfo(file).etag
    }

    /**
     * Writes a file to [target], which must exist and is replaced. If this fails or is cancelled, the caller
     * deletes what was written so far. Fails with [ServerError.TooLarge] as soon as there are more than [limitBytes].
     *
     * @param file as in [fileInfo]
     * @param onProgress receives the number of bytes written so far, on a background thread
     */
    suspend fun copyTo(
        target: File,
        serverId: String,
        file: RemotePath,
        limitBytes: Long,
        onProgress: (Long) -> Unit,
    ) {
        val server = find(serverId)
        val api = apiFor(server, findRootOf(file, server))
        withContext(Dispatchers.IO) {
            val output = try {
                target.outputStream()
            } catch (e: IOException) {
                throw ServerException(ServerError.CannotStore, e)
            }
            // After a cancellation, closing it also stops the thread that may still be writing.
            output.use { api.copyFile(file, it, limitBytes, onProgress) }
        }
    }

    /**
     * Reads a text file of up to [limitBytes]. Fails with [ServerError.TooLarge] as soon as there is more
     * (`INV-27`), and with [ServerError.NotText] if it is not text.
     *
     * @param file as in [fileInfo]
     */
    suspend fun readText(serverId: String, file: RemotePath, limitBytes: Long = Limits.VIEW_TEXT): RemoteText {
        val server = find(serverId)
        val content = apiFor(server, findRootOf(file, server)).readFile(file, limitBytes)
        return withContext(Dispatchers.Default) { decodeText(content.bytes) }
    }

    /**
     * The URL to share [file], without any password (`INV-1`). It is the one in the folder's page, which can lead
     * to another server (`A-17`). A file that no page lists has only its own address.
     */
    suspend fun linkTo(serverId: String, file: RemotePath): String {
        val folder = file.parent
        if (folder != null) {
            val page = try {
                open(serverId, folder, Sorting())
            } catch (e: ServerException) {
                // The server may hide its folders and still share the files in them.
                if (e.error != ServerError.NotFound) throw e
                null
            }
            val entries = (page as? RemotePage.Folder)?.entries.orEmpty()
            entries.find { it.name == file.name && !it.isFolder }?.let { return it.link }
        }
        return documentUrl(serverId, file)
    }

    /**
     * The address of [file] on its own server, without any password (`INV-1`). Relative links in it start there.
     *
     * @param file as in [fileInfo]
     */
    suspend fun documentUrl(serverId: String, file: RemotePath): String {
        val server = find(serverId)
        return server.address.copy(path = RemotePath(findRootOf(file, server).segments + file.segments)).url
    }

    /**
     * Everything needed to send or receive the bytes of [path]. Only for `transfers` and the media player, which
     * stream them themselves (Blueprint section 4.2, rule 4). Everyone else uses the other functions.
     *
     * @param isFolder whether [path] is a folder. Otherwise it is a file as in [fileInfo].
     */
    suspend fun transferApi(serverId: String, path: RemotePath, isFolder: Boolean): MiniserveApi {
        val server = find(serverId)
        return apiFor(server, if (isFolder) findRoot(server) else findRootOf(path, server))
    }

    /** Finds out where an absolute web address leads. Asks the server only if it is one of its own (`B-22`). */
    suspend fun resolveLink(serverId: String, url: String): RemoteLink {
        val server = find(serverId)
        val path = pathOf(url, server) ?: return RemoteLink.External(url)
        val isFolder = path.isRoot || apiFor(server, findRoot(server)).isFolder(path)
        return if (isFolder) RemoteLink.Folder(path) else RemoteLink.File(path)
    }

    /**
     * Reads an image that a document refers to, if it is on the document's own server. It is never written to
     * the phone (`SEC-04`).
     *
     * @return null if the image is somewhere else. Then nothing was requested (`A-4`).
     */
    suspend fun readLinkedImage(serverId: String, url: String): RemoteImage? {
        val server = find(serverId)
        val path = pathOf(url, server) ?: return null
        return apiFor(server, findRoot(server)).readImage(path, Limits.LOAD_IMAGE).toRemoteImage()
    }

    /** Reads an image from any other site, without a password. The user must have asked for it (`A-4`). */
    suspend fun readExternalImage(url: String): RemoteImage =
        clients.readExternalImage(url, Limits.LOAD_IMAGE).toRemoteImage()

    /** Where [url] is below the root of [server], or null if it is not. */
    private suspend fun pathOf(url: String, server: ServerProfile): RemotePath? {
        val typed = TypedAddress.parseOrNull(url) ?: return null
        val address = typed.withScheme(typed.scheme ?: return null)
        if (address.copy(path = server.address.path) != server.address) return null
        val root = findRoot(server).segments
        val segments = address.path.segments
        return if (segments.take(root.size) == root) RemotePath(segments.drop(root.size)) else null
    }

    /** Creates the folder [name] in [parent]. Fails with [ServerError.NameTaken] if it exists (`B-18`). */
    suspend fun createFolder(serverId: String, parent: RemotePath, name: String) =
        change(serverId, parent) { it.createFolder(parent, name) }

    /**
     * Deletes a file, or a folder with everything in it. The user must have confirmed it (`INV-12`).
     *
     * If the item is a symlink, miniserve deletes what it points to (`B-16`).
     *
     * @param lookedAt see [MiniserveApi.delete]
     */
    suspend fun deleteEntry(serverId: String, item: RemotePath, lookedAt: Long? = null) {
        val parent = requireNotNull(item.parent) { "The server's root cannot be deleted" }
        change(serverId, parent, item) { it.delete(item, lookedAt) }
    }

    /**
     * Uploads [content] under the name of [file]. If this succeeds, the server has stored it, but perhaps under
     * another name (`B-6`). If it fails, the server may have stored it too, except after [ServerError.NameTaken].
     * Read the file to find out.
     *
     * If the file exists, the user must have agreed to replace the version that is there.
     *
     * @param lookedAt when the app last asked which version is there, in milliseconds since 1970. The upload fails if
     *   that is too long ago, and never arrives late, because it could replace a newer version.
     */
    suspend fun uploadText(
        serverId: String,
        file: RemotePath,
        content: ByteArray,
        lookedAt: Long = System.currentTimeMillis(),
    ) {
        val parent = requireNotNull(file.parent) { "The server's root is not a file" }
        change(serverId, parent, file) { api ->
            val result = api.upload(parent, UploadFile.of(file.segments.last(), content), lookedAt)
            if (result == ChangeResult.UNCONFIRMED) throw ServerException(ServerError.NotConfirmed)
        }
    }

    /**
     * After a failure too, nobody knows what the server did. Then the folder shows it (`B-19`).
     *
     * @param file what is changed, if an open view can show it
     */
    private suspend fun change(
        serverId: String,
        folder: RemotePath,
        file: RemotePath? = null,
        block: suspend (MiniserveApi) -> Unit,
    ) {
        val server = find(serverId)
        val api = apiFor(server, findRoot(server))
        try {
            block(api)
        } finally {
            withContext(NonCancellable) {
                file?.let { fileChanges.emit(RemoteRef(serverId, it)) }
                announceChange(RemoteRef(serverId, folder))
            }
        }
    }

    /**
     * Asks for the sizes of [folders], each with everything in it, and emits every size as it arrives.
     *
     * The first request of a connection finds out whether the server calculates sizes. If it does not, there
     * are no more requests until [startConnection] (`B-15`, `PROT-07`).
     *
     * @param sizeApiPath from [RemotePage.Folder.sizeApiPath]
     */
    fun resolveFolderSizes(
        serverId: String,
        sizeApiPath: String,
        folders: List<RemotePath>,
    ): Flow<Pair<RemotePath, String>> = channelFlow {
        val first = folders.firstOrNull() ?: return@channelFlow
        val server = find(serverId)
        val api = apiFor(server, findRoot(server))
        val support = sizeSupport.computeIfAbsent(serverId) { SizeSupport() }
        val isFirstDone = support.probe.withLock {
            if (support.isOn != null) return@withLock false
            // Finishes even if the user moves on. Otherwise the next folder would have to ask again.
            val size = withContext(NonCancellable) { api.folderSizeOrNull(sizeApiPath, first) }
            support.isOn = size != null
            if (size != null) send(first to size)
            true
        }
        if (support.isOn != true) return@channelFlow

        val slots = Semaphore(SIZE_REQUESTS)
        for (folder in if (isFirstDone) folders.drop(1) else folders) {
            launch { slots.withPermit { api.folderSizeOrNull(sizeApiPath, folder) }?.let { send(folder to it) } }
        }
    }

    /** A size is never worth an error message. */
    private suspend fun MiniserveApi.folderSizeOrNull(sizeApiPath: String, folder: RemotePath): String? = try {
        folderSize(sizeApiPath, folder)
    } catch (_: ServerException) {
        null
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

    /** An address that leads to a file is the root for that file, so there is nothing to look for. */
    private suspend fun findRootOf(file: RemotePath, server: ServerProfile): RemotePath =
        if (file.isRoot) server.address.path else findRoot(server)

    private fun rememberRoot(server: ServerProfile, page: ServerPage) {
        if (page is ServerPage.Folder) roots[server.id] = KnownRoot(server.address, page.listing.root)
    }

    private suspend fun find(serverId: String): ServerProfile =
        servers.find(serverId) ?: throw ServerException(ServerError.NotFound)

    private suspend fun apiFor(server: ServerProfile, root: RemotePath): MiniserveApi {
        val access = passwords.accessTo(server)
        // The user can have changed the server since it was looked up. ServerSaver stores a new address before its new
        // password, so if the address is still the same, the password belongs to it (`INV-2`).
        if (find(server.id).address != server.address) throw ServerException(ServerError.ConnectionLost)
        return MiniserveApi(clients, access, root)
    }

    private companion object {
        /** How many folder sizes are calculated at the same time. Each can read a whole disk. */
        const val SIZE_REQUESTS = 4
    }
}

private fun FileContent.toRemoteImage() =
    RemoteImage(bytes, info.contentType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT))

private fun decodeText(bytes: ByteArray): RemoteText {
    TextDocument.decodeOrNull(bytes)?.let { return RemoteText(it.text, isEditable = true, bytes.size.toLong()) }
    if (0.toByte() in bytes) throw ServerException(ServerError.NotText)
    // Any byte is a character here, so nothing is left out.
    return RemoteText(bytes.toString(Charsets.ISO_8859_1), isEditable = false, bytes.size.toLong())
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
    archiveFormats = archiveFormats,
    acceptedUploads = acceptedUploads,
    readmeName = readmeName?.takeIf(RemotePath::isValidName),
    sizeApiPath = sizeApiPath,
)

private fun ListingEntry.toRemoteEntry() = RemoteEntry(
    name = name,
    isFolder = isFolder,
    size = size,
    modified = modifiedAgo ?: modified,
    isSymlink = isSymlink,
    symlinkTarget = symlinkTarget,
    canDelete = canDelete,
    link = link,
)
