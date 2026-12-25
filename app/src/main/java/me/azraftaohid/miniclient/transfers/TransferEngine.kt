package me.azraftaohid.miniclient.transfers

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.storage.DownloadsFolder

/**
 * @property bytes how much of the file is on the phone
 * @property totalBytes null if the server did not say, as with archives
 */
data class TransferProgress(val bytes: Long, val totalBytes: Long?, val bytesPerSecond: Long)

/**
 * Runs the transfers, three at a time. It does not depend on a screen or a service.
 *
 * Transfers that were unfinished when the app was closed become [TransferState.PAUSED]. Nothing runs again until
 * [continueUnfinished], because Android may have started the app only for a short job (`A-11`).
 *
 * A change that was begun always finishes, even if its caller is cancelled.
 *
 * @param queue create only one engine for it
 * @param scope must not be cancelled while the app lives, and not be the one of the [queue]. If that were cancelled, a
 *   transfer could wait forever to write its last state.
 * @param wait waits before another attempt
 */
class TransferEngine(
    private val queue: TransferQueue,
    private val files: RemoteFiles,
    private val downloads: DownloadsFolder,
    private val sources: UploadSources,
    private val scope: CoroutineScope,
    private val time: TimeSource = TimeSource.Monotonic,
    private val wait: suspend (Duration) -> Unit = { delay(it) },
) {
    private val downloadTask = DownloadTask(files, downloads, queue)
    private val uploadNames = UploadNames()
    private val slots = Semaphore(SLOTS)

    /** Keeps the functions below from overtaking each other. The jobs never wait for it, so it may wait for them. */
    private val control = Mutex()
    private val jobs = ConcurrentHashMap<String, Job>()

    private val restored = scope.launch {
        queue.updateAll {
            // A question stays one.
            val wasRunning = it.state.isUnfinished && it.state != TransferState.NEEDS_DECISION
            if (wasRunning) it.copy(state = TransferState.PAUSED, message = PAUSED_MESSAGE) else it
        }
    }

    /** In the order in which they were added. */
    val items: Flow<List<TransferItem>> = flow {
        restored.join()
        emitAll(queue.items)
    }

    /** Whether any transfer is active, so that Android must not stop the app. */
    val hasWork: Flow<Boolean> = items.map { all -> all.any { it.state.isActive } }.distinctUntilChanged()

    /** Whether [recover] can be of use if the app is killed. A question only the user can answer does not count. */
    val needsRecovery: Flow<Boolean> = items
        .map { all -> all.any { it.state.isUnfinished && it.state != TransferState.NEEDS_DECISION } }
        .distinctUntilChanged()

    private val running = MutableStateFlow(emptyMap<String, TransferProgress>())

    /** By the ID of the transfer, and only for those that are receiving. Each changes at most every 100 ms. */
    val progress: StateFlow<Map<String, TransferProgress>> = running.asStateFlow()

    /**
     * Adds a download and starts it as soon as possible.
     *
     * @param source for [TransferKind.DOWNLOAD_FILE], the root stands for the server's address if that leads to a file.
     *   For all others, this is a folder.
     * @param name what to call the file on the phone. For an archive, this is the name of the folder, and gets the
     *   extension of the archive.
     * @return the ID of the transfer
     */
    suspend fun download(source: RemoteRef, kind: TransferKind, name: String): String {
        require(kind != TransferKind.UPLOAD) { "Not a download" }
        val id = UUID.randomUUID().toString()
        val fileName = if (kind.archive != null) "$name.${kind.archive.extension}" else name
        exclusively {
            queue.add(TransferItem(id, source.serverId, source.path, kind, fileName))
            start(id)
        }
        return id
    }

    /**
     * Adds an upload and starts it as soon as possible.
     *
     * @param source address of a file that another app has given to this one
     * @param folder receives the file
     * @param name null uses the name that the other app knows
     * @return the ID of the transfer
     */
    suspend fun upload(
        source: String,
        folder: RemoteRef,
        ifExists: ExistingName = ExistingName.ASK,
        name: String? = null,
    ): String {
        val id = UUID.randomUUID().toString()
        exclusively {
            val fileName = withContext(Dispatchers.IO) {
                sources.keepAccess(source)
                name ?: sources.detailsOf(source).name ?: UNKNOWN_NAME
            }
            val details = UploadDetails(source, ifExists)
            queue.add(TransferItem(id, folder.serverId, folder.path, TransferKind.UPLOAD, fileName, upload = details))
            start(id)
        }
        return id
    }

    /** Answers the question of a transfer in [TransferState.NEEDS_DECISION]. Does nothing if there is none. */
    suspend fun decide(id: String, ifExists: ExistingName) = exclusively {
        if (queue.find(id)?.state == TransferState.NEEDS_DECISION) {
            queue.update(id) { it.copy(upload = it.upload?.copy(ifExists = ifExists)) }
            restart(id)
        }
    }

    /** Stops an unfinished transfer and deletes the file of a download on the phone. Does nothing if it has ended in the meantime. */
    suspend fun cancel(id: String) = cancelAll { it.id == id }

    /** Like [cancel], for all transfers that are active. Those that wait for something stay. */
    suspend fun cancelActive() = cancelAll { it.state.isActive }

    /** Like [cancel], for all transfers that have not ended. */
    suspend fun cancelUnfinished() = cancelAll { it.state.isUnfinished }

    private suspend fun cancelAll(isMeant: (TransferItem) -> Boolean) = exclusively {
        for (item in stop(isMeant).filter { it.state.isUnfinished }) {
            queue.update(item.id) { it.copy(state = TransferState.CANCELLED, message = null) }
            deleteFile(item)
        }
    }

    /**
     * Stops all active transfers because Android does not let the app go on in the background (`A-12`). They keep what
     * they have, and wait for [continueUnfinished].
     *
     * This goes on even if the caller ends, because Android gives a service only a few seconds.
     *
     * @param message why they wait
     */
    fun pauseInBackground(message: String = BACKGROUND_MESSAGE): Job = scope.launch {
        exclusively {
            for (item in stop { it.state.isActive }.filter { it.state.isActive }) {
                queue.update(item.id) { it.copy(state = TransferState.PAUSED, message = message) }
            }
        }
    }

    /** Ends the jobs of these transfers, and returns what has become of them. */
    private suspend fun stop(isMeant: (TransferItem) -> Boolean): List<TransferItem> {
        val ids = queue.items.first().filter(isMeant).map { it.id }.toSet()
        val active = ids.mapNotNull { jobs[it] }
        active.forEach { it.cancel() }
        active.joinAll()
        // Read again, because a job can have created a file or completed until now.
        return queue.items.first().filter { it.id in ids }
    }

    /** Starts a transfer again that has failed, was cancelled or is waiting. It continues where that is possible. */
    suspend fun retry(id: String) = exclusively {
        when (queue.find(id)?.state) {
            null, TransferState.QUEUED, TransferState.HASHING, TransferState.RUNNING, TransferState.COMPLETED -> Unit
            else -> {
                // Otherwise it would only be skipped again.
                queue.update(id) { item ->
                    val upload = item.upload?.takeIf { it.ifExists == ExistingName.SKIP } ?: return@update item
                    item.copy(upload = upload.copy(ifExists = ExistingName.ASK))
                }
                restart(id)
            }
        }
    }

    /** Starts everything that waits, also what the app was doing when it was closed. */
    suspend fun continueUnfinished() = restartAll(TransferState.PAUSED, TransferState.WAITING_FOR_NETWORK)

    /**
     * Like [continueUnfinished], but only for what can go on while the app is closed (`A-11`). Android soon stops it
     * again, so everything large that starts from zero each time would never end. It waits for [continueUnfinished].
     *
     * @return whether the user has to be told, because something has begun to wait for that
     */
    suspend fun recover(): Boolean {
        var hasNewWaiting = false
        exclusively {
            val waiting = setOf(TransferState.PAUSED, TransferState.WAITING_FOR_NETWORK)
            for (item in queue.items.first().filter { it.state in waiting }) {
                if (canGoOnAlone(item)) {
                    restart(item.id)
                } else if (item.message != TAP_MESSAGE) {
                    queue.update(item.id) { it.copy(state = TransferState.PAUSED, message = TAP_MESSAGE) }
                    hasNewWaiting = true
                }
            }
        }
        return hasNewWaiting
    }

    private suspend fun canGoOnAlone(item: TransferItem): Boolean {
        if (item.kind.archive != null) return false
        val source = item.upload?.source ?: return true
        // It has no size if the app was killed before the hash was complete.
        val size = item.size ?: withContext(Dispatchers.IO) { sources.detailsOf(source).size }
        return size != null && size <= Limits.UPLOAD_WITHOUT_ASKING
    }

    /** Starts what has given up on the network. Call this when the phone has one again. */
    suspend fun networkAvailable() = restartAll(TransferState.WAITING_FOR_NETWORK)

    /** The address of a downloaded file in Android's Downloads, or null if it is not there, or not any more. */
    suspend fun downloadedFile(id: String): String? {
        val uri = queue.find(id)?.takeIf { it.state == TransferState.COMPLETED }?.uri ?: return null
        return withContext(Dispatchers.IO) { uri.takeIf(downloads::isPublished) }
    }

    /** How many transfers of this server are running or waiting. */
    suspend fun countUnfinished(serverId: String): Int =
        items.first().count { it.serverId == serverId && it.state.isUnfinished }

    /** Stops and forgets all transfers of a server (`INV-8`). Only completed files stay on the phone. */
    suspend fun deleteForServer(serverId: String) = forget { it.serverId == serverId }

    /** Forgets all transfers that have ended. Only completed files stay on the phone. */
    suspend fun clearEnded() = forget { !it.state.isUnfinished }

    private suspend fun forget(isMeant: (TransferItem) -> Boolean) = exclusively {
        val items = stop(isMeant)
        items.filter { it.state != TransferState.COMPLETED }.forEach { deleteFile(it) }
        queue.remove(items.map { it.id }.toSet())
        items.forEach { releaseSource(it) }
    }

    private suspend fun exclusively(block: suspend () -> Unit) {
        restored.join()
        control.withLock {
            // Otherwise a transfer could be left without a job and never go on.
            withContext(NonCancellable) { block() }
        }
    }

    private suspend fun restartAll(vararg states: TransferState) = exclusively {
        queue.items.first().filter { it.state in states }.forEach { restart(it.id) }
    }

    private suspend fun restart(id: String) {
        // It can still be waiting, or be about to end after it has written its last state.
        jobs[id]?.cancelAndJoin()
        val item = queue.update(id) {
            if (it.state == TransferState.COMPLETED) it else it.copy(state = TransferState.QUEUED, message = null)
        }
        if (item?.state == TransferState.QUEUED) start(id)
    }

    private fun start(id: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) { run(id) }
        // Before the job can do anything, so that it is never missing here while it runs (XFER-03).
        jobs[id] = job
        job.invokeOnCompletion { jobs.remove(id, job) }
        job.start()
    }

    private suspend fun run(id: String) {
        try {
            transfer(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A mistake in the app. If this closed it, the same transfer would do it again after the next start.
            fail(id, "The app could not handle this transfer" + (e.message?.let { ": $it" } ?: "."), deletesFile = true)
        }
    }

    /** Tries until the transfer has ended or waits for the network. */
    private suspend fun transfer(id: String) {
        val upload = if (queue.find(id)?.kind == TransferKind.UPLOAD) {
            UploadTask(id, files, sources, queue, uploadNames)
        } else {
            null
        }
        var failures = 0
        var failuresWithoutProgress = 0
        var furthest = 0L
        while (true) {
            var reached = 0L
            val error = slots.withPermit { attempt(id, upload) { reached = it } }
            if (error == null) {
                queue.find(id)?.takeIf { it.state == TransferState.COMPLETED }?.let { releaseSource(it) }
                return
            }
            if (!error.meansNoConnection) return fail(id, error.message, deletesFile = error.isAboutStorage)

            failures++
            // An archive or upload starts from zero each time, so it has to get further than ever before.
            failuresWithoutProgress = if (reached > furthest) 0 else failuresWithoutProgress + 1
            furthest = maxOf(furthest, reached)
            if (failuresWithoutProgress == MOST_FAILURES) {
                queue.update(id) { it.copy(state = TransferState.WAITING_FOR_NETWORK, message = error.message) }
                return
            }
            queue.update(id) { it.copy(state = TransferState.RETRYING, message = error.message) }
            wait(retryDelays[minOf(failures, retryDelays.size) - 1])
            queue.update(id) { it.copy(state = TransferState.QUEUED, message = null) }
        }
    }

    /**
     * Returns why the attempt has failed, or null if the transfer has ended, waits for a decision or was removed.
     *
     * @param upload null for a download
     */
    private suspend fun attempt(id: String, upload: UploadTask?, onReached: (Long) -> Unit): ServerError? {
        queue.update(id) { it.copy(state = TransferState.RUNNING, message = null) } ?: return null
        val display = ProgressDisplay(id)
        val onMoved: OnReceived = { position, size, count ->
            onReached(position)
            display.show(position, size, count)
        }
        return try {
            // Calculating a hash gets no closer to the server.
            if (upload != null) upload.run(onHashed = display::show, onSent = onMoved) else downloadTask.run(id, onMoved)
            null
        } catch (e: ServerException) {
            e.error
        } finally {
            display.close()
        }
    }

    /** Publishes the [progress] of one attempt. */
    private inner class ProgressDisplay(private val id: String) {
        private var meter = ProgressMeter(time)
        private var last = 0L
        private var isClosed = false

        @Synchronized
        fun show(position: Long, size: Long?, count: Int) {
            // After a cancellation, OkHttp's thread can still report a last piece.
            if (isClosed) return
            // An upload begins again at zero after its hash was calculated.
            if (position <= last) meter = ProgressMeter(time)
            last = position
            meter.add(position, size, count)?.let { now -> running.update { it + (id to now) } }
        }

        @Synchronized
        fun close() {
            isClosed = true
            running.update { it - id }
        }
    }

    /** @param deletesFile otherwise [retry] can continue it, unless it is an archive */
    private suspend fun fail(id: String, message: String, deletesFile: Boolean) {
        val item = queue.find(id) ?: return
        // First, because a full phone may need this space to write the state.
        if (deletesFile || item.kind.archive != null) deleteFile(item)
        queue.update(id) { it.copy(state = TransferState.FAILED, message = message) }
    }

    /** Another upload can still need the same file. */
    private suspend fun releaseSource(item: TransferItem) {
        val source = item.upload?.source ?: return
        val isNeeded = queue.items.first()
            .any { it.id != item.id && it.upload?.source == source && it.state != TransferState.COMPLETED }
        if (!isNeeded) withContext(Dispatchers.IO) { sources.releaseAccess(source) }
    }

    /** Only downloads have one. The file of an upload belongs to the user. */
    private suspend fun deleteFile(item: TransferItem) {
        val uri = item.uri ?: return
        withContext(Dispatchers.IO) { downloads.deleteUnfinished(uri) }
    }

    companion object {
        const val PAUSED_MESSAGE = "The app was closed before this was complete."
        const val BACKGROUND_MESSAGE = "Paused in background — open MiniClient to continue"
        const val TAP_MESSAGE = "Tap notification to restart large transfer"

        /** For a file whose app does not tell its name. */
        private const val UNKNOWN_NAME = "upload"

        private const val SLOTS = 3
        private const val MOST_FAILURES = 5

        /** After the first, second and every later failure. */
        private val retryDelays = listOf(2, 4, 8, 16, 32, 60).map { it.seconds }

        /**
         * Whether the same request can succeed later. Android also reports a secure connection that breaks in the
         * middle of a file as a failure of HTTPS.
         */
        private val ServerError.meansNoConnection: Boolean
            get() = this is ServerError.UnknownHost || this is ServerError.Unreachable ||
                this == ServerError.ConnectionLost || this == ServerError.SecureConnectionFailed

        private val ServerError.isAboutStorage: Boolean
            get() = this == ServerError.CannotStore || this is ServerError.DownloadRefused
    }
}

/** Measures one attempt. The part that was there before does not count for the speed. */
private class ProgressMeter(private val time: TimeSource) {
    private var lastReport: TimeMark? = null
    private var windowStart: TimeMark? = null
    private var windowBytes = 0L
    private var bytesPerSecond = 0L
    private var hasFullWindow = false

    /** Returns null if the last report was less than 100 ms ago. */
    fun add(position: Long, size: Long?, count: Int): TransferProgress? {
        val start = windowStart
        if (start == null) {
            // Nobody knows how long the first bytes were on their way.
            windowStart = time.markNow()
        } else {
            windowBytes += count
            measure(start.elapsedNow())
        }
        if (lastReport?.let { it.elapsedNow() < REPORT_INTERVAL } == true) return null
        lastReport = time.markNow()
        return TransferProgress(position, size, bytesPerSecond)
    }

    private fun measure(elapsed: Duration) {
        val isFull = elapsed >= WINDOW
        // The first second has no earlier window to show.
        if (elapsed > Duration.ZERO && (isFull || !hasFullWindow)) {
            bytesPerSecond = (windowBytes / elapsed.toDouble(DurationUnit.SECONDS)).toLong()
        }
        if (isFull) {
            hasFullWindow = true
            windowStart = time.markNow()
            windowBytes = 0
        }
    }

    private companion object {
        val REPORT_INTERVAL = 100.milliseconds
        val WINDOW = 1.seconds
    }
}
