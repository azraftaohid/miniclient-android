package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import com.example.data.model.ArchiveType
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.MiniserveEntry
import com.example.data.model.TransferDirection
import com.example.data.model.TransferItem
import com.example.data.model.TransferStatus
import com.example.data.network.MiniserveClient
import com.example.util.DownloadSaver
import com.example.util.FileTypeUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.TimeSource

sealed class RetrySpec {
    data class Download(
        val endpoint: EndpointConnection,
        val targetUrl: String,
        val fileName: String,
        val mimeType: String?,
        val archiveType: ArchiveType? = null,
        val forceDownloadParam: Boolean = true
    ) : RetrySpec()

    data class UploadUri(
        val endpoint: EndpointConnection,
        val uploadActionUrl: String,
        val uri: Uri,
        val fileName: String,
        val mimeType: String?,
        val sizeBytes: Long
    ) : RetrySpec()
}

class TransferQueueCoordinator(
    private val scope: CoroutineScope,
    private val appContext: Context,
    private val client: MiniserveClient,
    private val activeEndpointProvider: () -> EndpointConnection?,
    private val currentListingProvider: () -> DirectoryListing?,
    private val onDirectoryMutated: (String) -> Unit,
    private val emitMessage: (String) -> Unit
) {
    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val retrySpecs = ConcurrentHashMap<String, RetrySpec>()
    private val transferSemaphore = Semaphore(permits = 3)
    private val timeSource = TimeSource.Monotonic

    fun enqueueFileDownload(entry: MiniserveEntry) {
        val endpoint = activeEndpointProvider() ?: return
        enqueueRawDownload(
            endpoint = endpoint,
            fileUrl = entry.href,
            fileName = entry.displayName,
            mimeType = FileTypeUtils.guessMimeType(entry.displayName)
        )
    }

    fun enqueueRawDownload(
        endpoint: EndpointConnection? = activeEndpointProvider(),
        fileUrl: String,
        fileName: String,
        mimeType: String?
    ) {
        val active = endpoint ?: return
        val id = UUID.randomUUID().toString()
        val spec = RetrySpec.Download(
            endpoint = active,
            targetUrl = fileUrl,
            fileName = fileName,
            mimeType = mimeType,
            archiveType = null,
            forceDownloadParam = true
        )
        retrySpecs[id] = spec
        val item = TransferItem(
            id = id,
            fileName = fileName,
            direction = TransferDirection.DOWNLOAD,
            status = TransferStatus.QUEUED,
            remotePath = fileUrl,
            mimeType = mimeType
        )
        prependTransfer(item)
        emitMessage("Downloading $fileName…")
        launchDownloadJob(id, spec)
    }

    fun enqueueArchiveDownload(archiveType: ArchiveType) {
        val endpoint = activeEndpointProvider() ?: return
        val listing = currentListingProvider() ?: return
        val baseName = listing.breadcrumbs.lastOrNull()?.name?.takeIf { it.isNotBlank() && it != "/" }
            ?: "miniserve-folder"
        val safeBase = baseName.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        val archiveName = "$safeBase.${archiveType.extension}"
        val id = UUID.randomUUID().toString()
        val spec = RetrySpec.Download(
            endpoint = endpoint,
            targetUrl = listing.currentUrl,
            fileName = archiveName,
            mimeType = "application/octet-stream",
            archiveType = archiveType,
            forceDownloadParam = false
        )
        retrySpecs[id] = spec
        val item = TransferItem(
            id = id,
            fileName = archiveName,
            direction = TransferDirection.DOWNLOAD,
            status = TransferStatus.QUEUED,
            remotePath = listing.currentUrl,
            mimeType = "application/octet-stream"
        )
        prependTransfer(item)
        emitMessage("Downloading archive $archiveName…")
        launchDownloadJob(id, spec)
    }

    fun enqueueUploads(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val endpoint = activeEndpointProvider() ?: return
        val uploadAction = currentListingProvider()?.capabilities?.uploadAction
        if (uploadAction.isNullOrBlank()) {
            emitMessage("Uploads are disabled on this directory.")
            return
        }

        uris.forEach { uri ->
            val meta = DownloadSaver.queryUriMetadata(appContext, uri)
            val id = UUID.randomUUID().toString()
            val spec = RetrySpec.UploadUri(
                endpoint = endpoint,
                uploadActionUrl = uploadAction,
                uri = uri,
                fileName = meta.displayName,
                mimeType = meta.mimeType,
                sizeBytes = meta.sizeBytes
            )
            retrySpecs[id] = spec
            val item = TransferItem(
                id = id,
                fileName = meta.displayName,
                direction = TransferDirection.UPLOAD,
                totalBytes = meta.sizeBytes,
                status = TransferStatus.QUEUED,
                remotePath = uploadAction,
                mimeType = meta.mimeType
            )
            prependTransfer(item)
            launchUploadJob(id, spec)
        }
        emitMessage("Queued ${uris.size} file${if (uris.size == 1) "" else "s"} for upload")
    }

    private fun launchDownloadJob(id: String, spec: RetrySpec.Download) {
        updateTransfer(id) {
            it.copy(
                status = TransferStatus.QUEUED,
                bytesTransferred = 0L,
                bytesPerSecond = 0L,
                errorMessage = null
            )
        }

        val job = scope.launch(Dispatchers.IO) {
            val myJob = currentCoroutineContext()[Job]
            var myCall: Call? = null

            try {
                transferSemaphore.withPermit {
                    updateTransfer(id) {
                        it.copy(status = TransferStatus.ACTIVE, bytesPerSecond = 0L, errorMessage = null)
                    }

                    val target = runCatching {
                        DownloadSaver.prepareDownloadTarget(appContext, spec.fileName, spec.mimeType)
                    }.getOrElse { err ->
                        updateTransfer(id) {
                            it.copy(
                                status = TransferStatus.FAILED,
                                bytesPerSecond = 0L,
                                errorMessage = err.message ?: "Cannot create download file"
                            )
                        }
                        return@withPermit
                    }

                    val startTimeMark = timeSource.markNow()
                    var lastEmitMark = startTimeMark

                    try {
                        val (bytes, respMime) = client.downloadToStream(
                            endpoint = spec.endpoint,
                            fileUrl = spec.targetUrl,
                            archiveType = spec.archiveType,
                            forceDownloadParam = spec.forceDownloadParam,
                            onCallCreated = { call ->
                                myCall = call
                                activeCalls[id] = call
                            },
                            onProgress = { read, total ->
                                val now = timeSource.markNow()
                                val sinceLastEmitMs = (now - lastEmitMark).inWholeMilliseconds
                                if (sinceLastEmitMs >= 100L || (total > 0L && read >= total)) {
                                    lastEmitMark = now
                                    val elapsedMs = (now - startTimeMark).inWholeMilliseconds.coerceAtLeast(1L)
                                    val speed = (read * 1000L) / elapsedMs
                                    updateTransfer(id) {
                                        it.copy(
                                            bytesTransferred = read,
                                            totalBytes = total,
                                            bytesPerSecond = speed
                                        )
                                    }
                                }
                            },
                            outputProvider = target.openOutputStream
                        )
                        target.finalizeTarget()
                        updateTransfer(id) {
                            it.copy(
                                status = TransferStatus.COMPLETED,
                                bytesTransferred = bytes,
                                totalBytes = if (it.totalBytes > 0) it.totalBytes else bytes,
                                bytesPerSecond = 0L,
                                savedUriString = target.uri?.toString(),
                                savedDisplayPath = target.displayPath,
                                mimeType = respMime ?: spec.mimeType
                            )
                        }
                        emitMessage("Saved ${spec.fileName} to ${target.displayPath}")
                    } catch (ce: CancellationException) {
                        target.abortTarget()
                        throw ce
                    } catch (e: Exception) {
                        target.abortTarget()
                        throw e
                    }
                }
            } catch (ce: CancellationException) {
                if (myJob == null || activeJobs[id] == myJob) {
                    updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED, bytesPerSecond = 0L) }
                }
            } catch (e: Exception) {
                if (myJob == null || activeJobs[id] == myJob) {
                    val currentStatus = _transfers.value.firstOrNull { it.id == id }?.status
                    if (currentStatus != TransferStatus.CANCELLED) {
                        updateTransfer(id) {
                            it.copy(
                                status = TransferStatus.FAILED,
                                bytesPerSecond = 0L,
                                errorMessage = e.message ?: "Download failed"
                            )
                        }
                    }
                }
            } finally {
                myCall?.let { activeCalls.remove(id, it) }
                myJob?.let { activeJobs.remove(id, it) }
            }
        }
        activeJobs[id] = job
    }

    private fun launchUploadJob(id: String, spec: RetrySpec.UploadUri) {
        updateTransfer(id) {
            it.copy(
                status = TransferStatus.QUEUED,
                bytesTransferred = 0L,
                bytesPerSecond = 0L,
                errorMessage = null
            )
        }

        val job = scope.launch(Dispatchers.IO) {
            val myJob = currentCoroutineContext()[Job]
            var myCall: Call? = null

            try {
                transferSemaphore.withPermit {
                    updateTransfer(id) {
                        it.copy(status = TransferStatus.ACTIVE, bytesPerSecond = 0L, errorMessage = null)
                    }

                    val hashAndSize = appContext.contentResolver.openInputStream(spec.uri)?.use { stream ->
                        MiniserveClient.sha256AndSize(stream)
                    }
                    val sha256 = hashAndSize?.first
                    val resolvedLength = if (spec.sizeBytes > 0L) {
                        spec.sizeBytes
                    } else {
                        hashAndSize?.second ?: -1L
                    }

                    updateTransfer(id) {
                        it.copy(
                            sha256Hex = sha256,
                            totalBytes = if (resolvedLength > 0L) resolvedLength else it.totalBytes
                        )
                    }

                    val startTimeMark = timeSource.markNow()
                    var lastEmitMark = startTimeMark

                    client.uploadFile(
                        endpoint = spec.endpoint,
                        uploadActionUrl = spec.uploadActionUrl,
                        fileName = spec.fileName,
                        mimeType = spec.mimeType,
                        contentLength = resolvedLength,
                        sha256Hex = sha256,
                        inputStreamProvider = {
                            appContext.contentResolver.openInputStream(spec.uri)
                                ?: error("Cannot read selected file")
                        },
                        onCallCreated = { call ->
                            myCall = call
                            activeCalls[id] = call
                        },
                        onProgress = { sent, total ->
                            val now = timeSource.markNow()
                            val sinceLastEmitMs = (now - lastEmitMark).inWholeMilliseconds
                            if (sinceLastEmitMs >= 100L || (total > 0L && sent >= total)) {
                                lastEmitMark = now
                                val elapsedMs = (now - startTimeMark).inWholeMilliseconds.coerceAtLeast(1L)
                                val speed = (sent * 1000L) / elapsedMs
                                updateTransfer(id) {
                                    it.copy(
                                        bytesTransferred = sent,
                                        totalBytes = total,
                                        bytesPerSecond = speed
                                    )
                                }
                            }
                        }
                    )

                    updateTransfer(id) {
                        it.copy(
                            status = TransferStatus.COMPLETED,
                            bytesTransferred = if (resolvedLength > 0L) resolvedLength else it.bytesTransferred,
                            totalBytes = if (resolvedLength > 0L) resolvedLength else it.totalBytes,
                            bytesPerSecond = 0L
                        )
                    }
                    emitMessage("Uploaded ${spec.fileName}")
                    onDirectoryMutated(spec.uploadActionUrl)
                }
            } catch (ce: CancellationException) {
                if (myJob == null || activeJobs[id] == myJob) {
                    updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED, bytesPerSecond = 0L) }
                }
            } catch (e: Exception) {
                if (myJob == null || activeJobs[id] == myJob) {
                    val currentStatus = _transfers.value.firstOrNull { it.id == id }?.status
                    if (currentStatus != TransferStatus.CANCELLED) {
                        updateTransfer(id) {
                            it.copy(
                                status = TransferStatus.FAILED,
                                bytesPerSecond = 0L,
                                errorMessage = e.message ?: "Upload failed"
                            )
                        }
                    }
                }
            } finally {
                myCall?.let { activeCalls.remove(id, it) }
                myJob?.let { activeJobs.remove(id, it) }
            }
        }
        activeJobs[id] = job
    }

    fun cancelTransfer(id: String) {
        updateTransfer(id) { it.copy(status = TransferStatus.CANCELLED, bytesPerSecond = 0L) }
        activeCalls.remove(id)?.cancel()
        activeJobs.remove(id)?.cancel()
    }

    fun cancelAllTransfers() {
        val activeIds = _transfers.value
            .filter { it.status == TransferStatus.ACTIVE || it.status == TransferStatus.QUEUED }
            .map { it.id }
        activeIds.forEach { cancelTransfer(it) }
    }

    fun retryTransfer(id: String) {
        val spec = retrySpecs[id] ?: return
        activeCalls.remove(id)?.cancel()
        activeJobs.remove(id)?.cancel()
        when (spec) {
            is RetrySpec.Download -> launchDownloadJob(id, spec)
            is RetrySpec.UploadUri -> launchUploadJob(id, spec)
        }
    }

    fun clearFinishedTransfers() {
        _transfers.update { list ->
            val kept = list.filter { it.status == TransferStatus.ACTIVE || it.status == TransferStatus.QUEUED }
            val keptIds = kept.map { it.id }.toSet()
            retrySpecs.keys.retainAll(keptIds)
            kept
        }
    }

    private fun prependTransfer(item: TransferItem) {
        _transfers.update { listOf(item) + it }
    }

    private fun updateTransfer(id: String, transform: (TransferItem) -> TransferItem) {
        _transfers.update { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }
}
