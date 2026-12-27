package me.azraftaohid.miniclient.ui.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferItem
import me.azraftaohid.miniclient.transfers.TransferKind
import me.azraftaohid.miniclient.transfers.TransferProgress
import me.azraftaohid.miniclient.transfers.TransferState

internal enum class TransferFilter(val label: String) {
    ALL("All"),
    UNFINISHED("Active / Waiting"),
    COMPLETED("Completed"),

    /** Also those that were cancelled, because they can be repeated in the same way. */
    FAILED("Failed");

    fun matches(state: TransferState): Boolean = when (this) {
        ALL -> true
        UNFINISHED -> state.isUnfinished
        COMPLETED -> state == TransferState.COMPLETED
        FAILED -> state == TransferState.FAILED || state == TransferState.CANCELLED
    }
}

/**
 * @property progress null unless the transfer is moving right now
 * @property server name of the server, or null if it is not known
 */
internal data class TransferRow(val item: TransferItem, val progress: TransferProgress?, val server: String?) {
    val isDownload: Boolean get() = item.kind != TransferKind.UPLOAD
    val canCancel: Boolean get() = item.state.isUnfinished
    val canOpen: Boolean get() = isDownload && item.state == TransferState.COMPLETED && item.uri != null

    /** Also for what waits, if the user does not want to. */
    val canRetry: Boolean
        get() = item.state in setOf(
            TransferState.RETRYING, TransferState.WAITING_FOR_NETWORK, TransferState.PAUSED, TransferState.FAILED,
            TransferState.CANCELLED,
        )

    /** Between 0 and 1, or null if the size is not known. */
    val fraction: Float?
        get() = progress?.run { totalBytes?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) } }

    /** What is happening, in a few words. */
    val status: String
        get() = when (item.state) {
            TransferState.QUEUED -> "Waiting for its turn"
            TransferState.HASHING -> listOfNotNull("Preparing", amount).joinToString(" • ")
            TransferState.RUNNING -> {
                val speed = progress?.let { "${FileTypes.formatBytes(it.bytesPerSecond)}/s" }
                listOfNotNull(amount ?: "Connecting", speed).joinToString(" • ")
            }
            TransferState.RETRYING -> "Trying again soon"
            TransferState.WAITING_FOR_NETWORK -> "Waiting for the network"
            TransferState.PAUSED -> "Waiting"
            TransferState.NEEDS_DECISION -> "Waiting for your decision"
            TransferState.COMPLETED -> if (isDownload) "Saved to Downloads/MiniClient" else "Uploaded"
            TransferState.FAILED -> "Failed"
            TransferState.CANCELLED -> "Cancelled"
        }

    /** Size and server shown on a separate metadata line below [status]. */
    val meta: String?
        get() = listOfNotNull(size.takeIf { progress == null }, server)
            .joinToString(" • ")
            .ifEmpty { null }

    /** Why it is waiting or has failed, or what the user should know about how it was completed. */
    val message: String?
        get() = item.message
            ?: "The app cannot check whether a .tar archive is complete."
                .takeIf { item.kind == TransferKind.DOWNLOAD_TAR && item.state == TransferState.COMPLETED }

    private val size: String? get() = item.size?.let(FileTypes::formatBytes)
    private val amount: String?
        get() = progress?.run {
            FileTypes.formatBytes(bytes) + totalBytes?.let { " of ${FileTypes.formatBytes(it)}" }.orEmpty()
        }
}

/** @property rows null until they have been read. The newest comes first. */
internal data class TransfersState(val rows: List<TransferRow>? = null, val filter: TransferFilter = TransferFilter.ALL) {
    val visible: List<TransferRow> get() = rows.orEmpty().filter { filter.matches(it.item.state) }
    val hasUnfinished: Boolean get() = rows.orEmpty().any { it.item.state.isUnfinished }
    val hasEnded: Boolean get() = rows.orEmpty().any { !it.item.state.isUnfinished }
}

internal enum class FileUse { OPEN, SHARE }

/**
 * The user wants another app to have a downloaded file.
 *
 * @property uri null if the file is not there any more
 */
internal data class FileRequest(val use: FileUse, val uri: String?, val mimeType: String)

/** All uploads and downloads. The work itself goes on without this. */
internal class TransfersViewModel(private val transfers: TransferEngine, servers: ServerStore) : ViewModel() {
    private val filter = MutableStateFlow(TransferFilter.ALL)
    private val currentRequest = MutableStateFlow<FileRequest?>(null)

    /** The screen passes the file on, and calls [finishRequest]. */
    val request: StateFlow<FileRequest?> = currentRequest.asStateFlow()

    val state: StateFlow<TransfersState> =
        combine(transfers.items, transfers.progress, servers.servers, filter) { items, progress, all, filter ->
            val names = all.associate { it.id to it.name }
            TransfersState(items.asReversed().map { TransferRow(it, progress[it.id], names[it.serverId]) }, filter)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TransfersState())

    fun show(filter: TransferFilter) {
        this.filter.value = filter
    }

    fun cancel(id: String) = launch { transfers.cancel(id) }

    fun cancelAll() = launch { transfers.cancelUnfinished() }

    fun retry(id: String) = launch { transfers.retry(id) }

    /** Answers the question about a name that was taken after the upload had been started (`INV-22`). */
    fun decide(id: String, choice: ExistingName) = launch { transfers.decide(id, choice) }

    /** Completed downloads stay on the phone. */
    fun clearFinished() = launch { transfers.clearEnded() }

    fun use(item: TransferItem, use: FileUse) = launch {
        currentRequest.value = FileRequest(use, transfers.downloadedFile(item.id), FileTypes.mimeType(item.name))
    }

    fun finishRequest() {
        currentRequest.value = null
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
