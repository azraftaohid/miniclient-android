package me.azraftaohid.miniclient.transfers

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.storage.JsonStore

/**
 * What a transfer does, and in which direction.
 *
 * @property archive the format if a folder is downloaded as an archive
 */
@Serializable
enum class TransferKind(internal val archive: ArchiveFormat? = null) {
    DOWNLOAD_FILE,

    /** The page that a website shows for a folder. */
    DOWNLOAD_PAGE,
    DOWNLOAD_ZIP(ArchiveFormat.ZIP),
    DOWNLOAD_TAR_GZ(ArchiveFormat.TAR_GZ),

    /** The app cannot tell whether the server has finished such an archive (`B-11`). */
    DOWNLOAD_TAR(ArchiveFormat.TAR),
    UPLOAD;

    companion object {
        fun of(format: ArchiveFormat): TransferKind = entries.first { it.archive == format }
    }
}

/** @property isUnfinished whether the transfer goes on by itself, or as soon as what it waits for has happened */
@Serializable
enum class TransferState(val isUnfinished: Boolean) {
    /** Waits until fewer than three others are running. */
    QUEUED(true),

    /** Reads the file on the phone to calculate its hash, before an upload can begin. */
    HASHING(true),
    RUNNING(true),

    /** Waits a few seconds after the connection has failed. */
    RETRYING(true),

    /** The connection has failed too often. */
    WAITING_FOR_NETWORK(true),

    /** Was interrupted, and waits until the app is told to continue. */
    PAUSED(true),

    /** The name of an upload exists already, and the user has to choose what happens (`OD-18`). */
    NEEDS_DECISION(true),
    COMPLETED(false),
    FAILED(false),
    CANCELLED(false);

    /** Whether the app is working on it right now, or will be in a moment. All others wait for something else. */
    val isActive: Boolean get() = this == QUEUED || this == HASHING || this == RUNNING || this == RETRYING
}

/** What to do if the folder already has something with the name of an upload (`OD-18`). */
@Serializable
enum class ExistingName {
    ASK,

    /** Chooses the first free name with a number, as miniserve would (`B-25`). */
    KEEP_BOTH,

    /** Never deletes anything. Not every server allows this. */
    REPLACE,
    SKIP,
}

/**
 * @property source address of the file on the phone
 * @property attempt what the app last tried to send. It may or may not have arrived.
 */
@Serializable
data class UploadDetails(val source: String, val ifExists: ExistingName, val attempt: UploadAttempt? = null)

/**
 * What the app needs to find out whether an upload has arrived.
 *
 * @property name under which it was sent
 * @property isReplacing whether there was a file with this name
 * @property replacedTag the ETag of that file, or null if the server sent none
 * @property copies names in the folder that look like renamed copies of [name], but were there before (`B-25`)
 */
@Serializable
data class UploadAttempt(
    val name: String,
    val sha256: String,
    val isReplacing: Boolean,
    val replacedTag: String?,
    val copies: List<String>,
)

/**
 * One transfer as it is stored. It never holds a password or a URL of the server (`INV-1`).
 *
 * @property id the only thing that identifies a transfer (`INV-16`)
 * @property path of the file or folder on the server. For an upload, this is the folder that receives the file.
 * @property name what the file is called on the phone, unless Android has to change it. For an upload, this is its
 *   name on the server, which can change until it is completed.
 * @property message why the transfer is waiting or has failed, or what is special about how it was completed
 * @property uri of a download's file in Android's Downloads folder, as soon as there is one. If the transfer is not completed,
 *   the file can be incomplete or gone.
 * @property etag of the version that the unfinished file belongs to, or null if it cannot be continued
 * @property size of the whole file in bytes, or null if it is not known
 * @property upload null for downloads
 */
@Serializable
data class TransferItem(
    val id: String,
    val serverId: String,
    val path: RemotePath,
    val kind: TransferKind,
    val name: String,
    val state: TransferState = TransferState.QUEUED,
    val message: String? = null,
    val uri: String? = null,
    val etag: String? = null,
    val size: Long? = null,
    val upload: UploadDetails? = null,
)

/**
 * The transfers, in the order in which they were added. They are never part of a backup.
 *
 * Every change is made in memory first. If the phone's storage is full, which a download can cause itself, the change
 * is only there until the next one is written. Create only one queue per folder.
 */
class TransferQueue(noBackupFiles: File, scope: CoroutineScope = JsonStore.defaultScope()) {
    private val store = JsonStore(
        file = noBackupFiles.resolve(PATH),
        noBackupFiles = noBackupFiles,
        serializer = ListSerializer(TransferItem.serializer()),
        default = emptyList(),
        scope = scope,
    )
    private val access = Mutex()

    /** Null until the file was read. */
    private val current = MutableStateFlow<List<TransferItem>?>(null)

    val items: Flow<List<TransferItem>> = flow {
        access.withLock { load() }
        emitAll(current.filterNotNull())
    }

    suspend fun find(id: String): TransferItem? = items.first().find { it.id == id }

    suspend fun add(item: TransferItem) {
        change { it + item }
    }

    /** Does nothing and returns null if the transfer was removed. */
    suspend fun update(id: String, transform: (TransferItem) -> TransferItem): TransferItem? =
        updateOne(id, mustBeStored = false, transform)

    /** Like [update], but fails with [ServerError.CannotStore] if the change is only in memory. */
    suspend fun updateStored(id: String, transform: (TransferItem) -> TransferItem): TransferItem? =
        updateOne(id, mustBeStored = true, transform)

    suspend fun updateAll(transform: (TransferItem) -> TransferItem) {
        change { it.map(transform) }
    }

    suspend fun remove(ids: Set<String>) {
        change { items -> items.filter { it.id !in ids } }
    }

    private suspend fun updateOne(id: String, mustBeStored: Boolean, transform: (TransferItem) -> TransferItem) =
        change(mustBeStored) { items -> items.map { if (it.id == id) transform(it) else it } }.find { it.id == id }

    private suspend fun load(): List<TransferItem> =
        current.value ?: store.data.first().also { current.value = it }

    private suspend fun change(
        mustBeStored: Boolean = false,
        transform: (List<TransferItem>) -> List<TransferItem>,
    ): List<TransferItem> = access.withLock {
        val items = transform(load())
        current.value = items
        try {
            store.update { items }
        } catch (e: IOException) {
            if (mustBeStored) throw ServerException(ServerError.CannotStore, e)
        }
        items
    }

    companion object {
        /** Below the app's `noBackupFilesDir`. */
        const val PATH = "transfers.json"
    }
}
