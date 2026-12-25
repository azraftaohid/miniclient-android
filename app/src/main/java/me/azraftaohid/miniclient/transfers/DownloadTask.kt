package me.azraftaohid.miniclient.transfers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.ArchiveFormat
import me.azraftaohid.miniclient.protocol.Download
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.ResumePoint
import me.azraftaohid.miniclient.storage.DownloadsFolder
import me.azraftaohid.miniclient.storage.UnfinishedDownload

/**
 * Learns that more bytes have arrived.
 *
 * `position` is where in the whole file they end, `size` that of the whole file, or null if the server did not say, and
 * `count` how many they are.
 */
internal typealias OnReceived = (position: Long, size: Long?, count: Int) -> Unit

/** Tries once to download a file, or a folder as an archive. [TransferEngine] decides what happens after a failure. */
internal class DownloadTask(
    private val files: RemoteFiles,
    private val downloads: DownloadsFolder,
    private val queue: TransferQueue,
) {
    /**
     * Returns when the transfer is [TransferState.COMPLETED] and its file is visible (`INV-21`), or was removed.
     * Otherwise it throws a [ServerException]. When it ends in any way, nothing goes on writing to the file.
     *
     * @param onReceived called on a background thread
     */
    suspend fun run(id: String, onReceived: OnReceived) = withContext(Dispatchers.IO) {
        val item = queue.find(id) ?: return@withContext
        if (item.uri != null && downloads.isPublished(item.uri)) {
            // The app was killed after it had published the file, and before it could write that down.
            queue.update(id) { it.copy(state = TransferState.COMPLETED, message = null) }
            return@withContext
        }
        val attempt = Attempt(item, onReceived)
        try {
            attempt.run()
        } finally {
            attempt.close()
        }
    }

    private inner class Attempt(private val item: TransferItem, private val onReceived: OnReceived) {
        /** Null until the server has answered with a file, unless an earlier attempt has left one. */
        private var file: UnfinishedDownload? = item.uri?.let(downloads::open)

        suspend fun run() {
            val api = files.transferApi(item.serverId, item.path, isFolder = item.kind != TransferKind.DOWNLOAD_FILE)
            val format = item.kind.archive
            if (format != null) downloadArchive(api, format) else downloadFile(api)
            publish()
        }

        fun close() {
            try {
                file?.close()
            } catch (_: ServerException) {
                // The next attempt continues after the bytes that it finds. This must not hide why the attempt ended.
            }
        }

        private suspend fun downloadFile(api: MiniserveApi) {
            val isPage = item.kind == TransferKind.DOWNLOAD_PAGE
            val left = file
            if (left != null && left.length > 0 && item.etag != null) {
                val resume = ResumePoint(left.length, item.etag)
                val isDone = api.downloadFile(item.path, resume, isPage) { answer ->
                    // Upstream also continues with the rest of another version (N-7, INV-20).
                    val isRest = answer.position == resume.position && answer.info.etag == resume.etag
                    if (isRest) receive(answer, left) else if (answer.position == 0L) startOver(answer)
                    isRest || answer.position == 0L
                }
                if (isDone) return
            }
            api.downloadFile(item.path, isPage = isPage) { startOver(it) }
        }

        /** Archives always start from zero, because the server builds a new one each time (`OD-12`). */
        private suspend fun downloadArchive(api: MiniserveApi, format: ArchiveFormat) {
            ArchiveCheck.of(format).use { check ->
                api.downloadArchive(item.path, format) { startOver(it, check) }
                if (file?.length == 0L || check?.isComplete() == false) throw ServerException(ServerError.BrokenArchive)
            }
        }

        private suspend fun startOver(answer: Download, check: ArchiveCheck? = null) {
            // Otherwise a cancellation could leave a file that nobody knows.
            val target = withContext(NonCancellable) {
                val empty = file?.also { it.restart() }
                    ?: downloads.create(item.name, FileTypes.mimeType(item.name, answer.info.contentType))
                file = empty
                // After the old bytes are gone and before the new ones come. After a kill, the tag must never belong to
                // another version than the bytes.
                queue.updateStored(item.id) {
                    it.copy(
                        uri = empty.uri,
                        // A weak tag can be the same for two versions.
                        etag = answer.info.etag?.takeUnless { tag -> tag.startsWith("W/") },
                        size = answer.info.size,
                    )
                }
                empty
            }
            receive(answer, target, check)
        }

        private fun receive(answer: Download, target: UnfinishedDownload, check: ArchiveCheck? = null) {
            val size = answer.info.size
            answer.read { bytes, count ->
                target.write(bytes, count)
                check?.add(bytes, count)
                onReceived(target.length, size, count)
            }
            // A server may answer with less than it was asked for. The next attempt gets the rest.
            if (size != null && target.length != size) throw ServerException(ServerError.ConnectionLost)
        }

        private suspend fun publish() {
            val target = checkNotNull(file) { "Nothing was downloaded" }
            // Otherwise a power failure could damage a file that is shown as complete.
            target.sync()
            target.close()
            withContext(NonCancellable) {
                downloads.publish(target.uri)
                queue.update(item.id) {
                    it.copy(state = TransferState.COMPLETED, message = null, size = target.length)
                }
            }
        }
    }
}
