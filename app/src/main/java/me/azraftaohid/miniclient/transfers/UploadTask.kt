package me.azraftaohid.miniclient.transfers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.isRenamedUploadName
import me.azraftaohid.miniclient.core.renamedUploadName
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.protocol.ChangeResult
import me.azraftaohid.miniclient.protocol.FileInfo
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.protocol.UploadFile

/**
 * The names to which the app is uploading right now. Two uploads could otherwise find the same name free, and the
 * second would replace the first without asking (`INV-22`).
 */
internal class UploadNames {
    private val claimed = MutableStateFlow(emptySet<RemoteRef>())

    fun tryClaim(file: RemoteRef): Boolean {
        while (true) {
            val names = claimed.value
            if (file in names) return false
            if (claimed.compareAndSet(names, names + file)) return true
        }
    }

    /** Waits until no other upload has the name. Call this only without having claimed another one. */
    suspend fun claim(file: RemoteRef) {
        while (!tryClaim(file)) claimed.first { file !in it }
    }

    fun release(file: RemoteRef) = claimed.update { it - file }

    operator fun contains(file: RemoteRef): Boolean = file in claimed.value
}

/**
 * Uploads one file. It can be tried several times, and calculates the hash only once. [TransferEngine] decides what
 * happens after a failure.
 *
 * It never deletes anything on the server, and never downloads the file to check it. The server has compared the hash
 * (`B-7`), and the headers tell the rest.
 */
internal class UploadTask(
    private val id: String,
    private val files: RemoteFiles,
    private val sources: UploadSources,
    private val queue: TransferQueue,
    private val names: UploadNames,
) {
    private var prepared: UploadFile? = null

    /**
     * Returns when the transfer has ended or waits for the user's decision, with its state stored. Otherwise it throws
     * a [ServerException].
     *
     * @param onHashed called on a background thread while the file is being read for its hash
     * @param onSent the same while it is being sent
     */
    suspend fun run(onHashed: OnReceived, onSent: OnReceived) = withContext(Dispatchers.IO) {
        val item = queue.find(id) ?: return@withContext
        val upload = checkNotNull(item.upload) { "Not an upload" }
        val file = prepared ?: prepare(item, upload, onHashed).also { prepared = it }
        queue.update(id) { it.copy(state = TransferState.RUNNING, size = file.size) }
        val attempt = Attempt(item, upload, file, onSent)
        attempt.run(files.transferApi(item.serverId, item.path, isFolder = true))
    }

    /** The server wants the hash before the content, so the file is read twice (`B-7`). */
    private suspend fun prepare(item: TransferItem, upload: UploadDetails, onHashed: OnReceived): UploadFile {
        // Before reading, which can take minutes.
        val empty = UploadFile.of(item.name, ByteArray(0))
        queue.update(id) { it.copy(state = TransferState.HASHING) }
        val size = sources.detailsOf(upload.source).size
        var hashed = 0L
        return UploadFile.prepare(
            empty.name,
            onProgress = { position ->
                // The other app can be wrong about the size.
                onHashed(position, size?.takeIf { it >= position }, (position - hashed).toInt())
                hashed = position
            },
        ) { sources.open(upload.source) }
    }

    /** What the server holds under one name. */
    private class Found(val info: FileInfo?)

    /** What has become of an upload. */
    private sealed interface Outcome {
        data object Stored : Outcome

        /** @property copy null if nobody knows its name */
        data class Renamed(val copy: String?) : Outcome

        data object NotFound : Outcome
    }

    private inner class Attempt(
        private val item: TransferItem,
        private val upload: UploadDetails,
        private val file: UploadFile,
        private val onSent: OnReceived,
    ) {
        private lateinit var api: MiniserveApi
        private val folder = RemoteRef(item.serverId, item.path)

        /** Names that turned out to be taken, although the folder's page does not show them. */
        private val taken = mutableSetOf<String>()

        suspend fun run(api: MiniserveApi) {
            this.api = api
            // The connection may have broken after the server had received everything.
            val last = upload.attempt?.takeIf { it.sha256 == file.sha256 }
            if (last != null && finish(last, outcomeOf(last))) return
            repeat(MOST_NAMES) { if (tryOneName()) return }
            throw ServerException(ServerError.NameTaken(item.name))
        }

        private fun refOf(name: String) = RemoteRef(folder.serverId, folder.path.child(name))

        private suspend fun openFolder(): RemotePage.Folder =
            files.open(folder.serverId, folder.path, Sorting()) as? RemotePage.Folder
                ?: throw ServerException(ServerError.NotMiniserve)

        /** Asks only for the headers. Returns null if there is nothing with this name. */
        private suspend fun look(name: String): Found? = try {
            Found(api.fileInfo(folder.path.child(name)))
        } catch (e: ServerException) {
            when (e.error) {
                ServerError.NotFound -> null
                // For example, a folder.
                ServerError.NotAFile -> Found(info = null)
                else -> throw e
            }
        }

        /** Returns false if another name has to be tried, or the same one again. */
        private suspend fun tryOneName(): Boolean {
            val page = openFolder()
            if (!page.canUpload) throw ServerException(ServerError.UploadsNotAllowed)
            val shown = page.entries.map { it.name }.toSet()
            val name = claimName(shown)
            try {
                // The page may be outdated by now, may leave out files, and may differ only in upper and lower case.
                val found = look(name)
                if (found == null && name !in shown) return send(name, shown, replaced = null)
                when (upload.ifExists) {
                    ExistingName.ASK -> queue.update(id) {
                        it.copy(state = TransferState.NEEDS_DECISION, message = ServerError.NameTaken(name).message)
                    }
                    ExistingName.SKIP -> queue.update(id) {
                        it.copy(state = TransferState.CANCELLED, message = "Skipped, because \"$name\" already exists.")
                    }
                    ExistingName.KEEP_BOTH -> {
                        taken += name
                        return false
                    }
                    ExistingName.REPLACE -> {
                        val isLink = page.entries.any { it.name == name && it.isSymlink }
                        // Replacing a link would leave the file behind it as it was (B-17).
                        if (isLink || found?.info == null) throw ServerException(ServerError.NotReplaceable(name))
                        return send(name, shown, replaced = found.info)
                    }
                }
                return true
            } finally {
                names.release(refOf(name))
            }
        }

        private suspend fun claimName(shown: Set<String>): String {
            if (upload.ifExists != ExistingName.KEEP_BOTH) return item.name.also { names.claim(refOf(it)) }
            val numbered = generateSequence(1) { it + 1 }.map { renamedUploadName(item.name, it) }
            return (sequenceOf(item.name) + numbered)
                .first { it !in shown && it !in taken && names.tryClaim(refOf(it)) }
        }

        /**
         * @param replaced the version that the user has agreed to replace, or null if the name is free
         * @return false if somebody else took the free name just now
         */
        private suspend fun send(name: String, shown: Set<String>, replaced: FileInfo?): Boolean {
            val attempt = UploadAttempt(
                name = name,
                sha256 = file.sha256,
                isReplacing = replaced != null,
                replacedTag = replaced?.etag,
                copies = shown.filter { isRenamedUploadName(it, name) },
            )
            // Before the server can act, so that the app still knows after a kill.
            queue.update(id) { it.copy(upload = upload.copy(attempt = attempt)) }
            var sent = 0L
            val result = try {
                api.upload(folder.path, file.named(name)) { position ->
                    onSent(position, file.size, (position - sent).toInt())
                    sent = position
                }
            } catch (e: ServerException) {
                if (e.error !is ServerError.NameTaken) throw e
                // Nothing was stored, so whatever has this name later is not from this upload.
                queue.update(id) { it.copy(upload = upload) }
                if (replaced != null) throw ServerException(ServerError.ReplaceRefused(name))
                taken += name
                return false
            }
            val isConfirmed = result == ChangeResult.CONFIRMED
            // For a free name, the receipt is enough.
            val outcome = if (isConfirmed && replaced == null) Outcome.Stored else outcomeOf(attempt, isConfirmed)
            if (finish(attempt, outcome)) return true
            files.announceUpload(refOf(name))
            throw ServerException(ServerError.NotConfirmed)
        }

        /** @param isConfirmed whether the server said that it has stored the file, under whatever name (`B-6`) */
        private suspend fun outcomeOf(attempt: UploadAttempt, isConfirmed: Boolean = false): Outcome {
            val now = look(attempt.name)?.info
            val hasTags = attempt.replacedTag != null && now?.etag != null
            val isChanged = hasTags && now.etag != attempt.replacedTag
            if (now?.size == file.size && (!attempt.isReplacing || isChanged)) return Outcome.Stored
            val copy = openFolder().entries.map { it.name }.firstOrNull {
                isRenamedUploadName(it, attempt.name) && it !in attempt.copies && refOf(it) !in names &&
                    look(it)?.info?.size == file.size
            }
            return when {
                copy != null -> Outcome.Renamed(copy)
                !isConfirmed -> Outcome.NotFound
                // Stored, but the file with this name is still the old one.
                hasTags && !isChanged -> Outcome.Renamed(copy = null)
                // Without tags, the receipt and the size have to do.
                !hasTags && now?.size == file.size -> Outcome.Stored
                else -> Outcome.NotFound
            }
        }

        /** Returns false if the file has not arrived. */
        private suspend fun finish(attempt: UploadAttempt, outcome: Outcome): Boolean {
            val (name, message) = when (outcome) {
                Outcome.NotFound -> return false
                Outcome.Stored -> attempt.name to null
                is Outcome.Renamed -> {
                    val place = outcome.copy?.let { "as \"$it\"" } ?: "under another name"
                    (outcome.copy ?: attempt.name) to
                        "The server kept the existing \"${attempt.name}\" and stored this file $place."
                }
            }
            withContext(NonCancellable) {
                queue.update(id) { it.copy(state = TransferState.COMPLETED, name = name, message = message) }
                files.announceUpload(refOf(name))
            }
            return true
        }
    }

    private companion object {
        /** Far more than needed, unless the server refuses every name. */
        const val MOST_NAMES = 20
    }
}
