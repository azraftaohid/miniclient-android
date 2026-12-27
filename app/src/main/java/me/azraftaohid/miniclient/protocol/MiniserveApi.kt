package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.percentDecodeOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSink

/** What an address or folder turned out to be (Blueprint section 5.3). */
sealed interface ServerPage {
    data class Folder(val listing: Listing) : ServerPage

    /** The address leads to one file, for example because the server shares nothing else. */
    data class File(val info: FileInfo) : ServerPage

    /** The server shows its own web page instead of a listing. */
    data class Website(val info: FileInfo) : ServerPage
}

/**
 * What the response headers say about a file.
 *
 * @property name null if the server sent none that is usable
 * @property size in bytes, or null if unknown
 */
data class FileInfo(val name: String?, val contentType: String?, val size: Long?, val etag: String?)

class FileContent(val info: FileInfo, val bytes: ByteArray)

/**
 * Where an interrupted download can continue.
 *
 * @property position the number of bytes that are already there
 * @property etag of the version that they belong to. It must be a strong one.
 */
class ResumePoint(val position: Long, val etag: String)

/**
 * The answer to a download, before its content is read.
 *
 * Upstream continues at a [ResumePoint] even if the file has changed (`N-7`), so the caller has to compare the tag and
 * [position] itself (`B-10`).
 *
 * @property info describes the whole file, also if only the rest of it follows
 * @property position where in the file the content begins, or null if the server did not say. If it equals the size,
 *   there is nothing left to send.
 */
class Download internal constructor(val info: FileInfo, val position: Long?, private val body: ResponseBody) {
    /** Reads the content to its end, and passes on each piece with its length. Blocks. */
    fun read(onBytes: (ByteArray, Int) -> Unit) {
        val source = body.source()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = source.read(buffer)
            if (count < 0) return
            onBytes(buffer, count)
        }
    }
}

/**
 * One file for a player, which decides itself which parts of it to read, and when.
 *
 * @property url contains no password (`INV-1`)
 * @property calls for requests to [url] only. They fail with a [ServerException] unless the answer is the file, or a
 *   part of it (`INV-19`). If the connection breaks while the content is read, any [IOException] is possible.
 */
class FileStream internal constructor(val url: String, val calls: Call.Factory)

/**
 * Every request to one miniserve. All functions throw [ServerException] if they fail.
 *
 * @param root the path of the server's root in URLs, from [Listing.root]. Until a listing has been
 *   loaded, the address itself takes its place.
 */
class MiniserveApi(
    private val clients: HttpClients,
    private val access: ServerAccess,
    private val root: RemotePath = access.address.path,
) {
    private val client = clients.clientFor(access)
    private val serverUrl = access.address.url.toHttpUrl()

    // After an upload, the server may still have to copy the file to another disk. And it builds a whole .zip before it
    // sends the first byte.
    private val patientClient by lazy {
        client.newBuilder().readTimeout(5, TimeUnit.MINUTES).writeTimeout(5, TimeUnit.MINUTES).build()
    }

    /** Whether the server has presented a certificate, trusted or not, and so speaks HTTPS (`A-3`). */
    val hasSeenCertificate: Boolean get() = clients.hasSeenCertificate(access)

    /** Whether the connection had to rely on [ServerAccess.approvedCertificate] instead of CA trust (`INV-4`). */
    val usedApprovedCertificate: Boolean get() = clients.usedApprovedCertificate(access)

    /** Finds out what the server's address leads to, without downloading a shared file. */
    suspend fun openAddress(): ServerPage = open(urlOf(access.address.path.segments))

    /** Loads a folder. Folders that contain an index page can be a [ServerPage.Website]. */
    suspend fun openFolder(folder: RemotePath, sorting: Sorting): ServerPage {
        val url = urlOf(root.segments + folder.segments, isFolder = true).newBuilder()
        sorting.toQueryParameters().forEach { (name, value) -> url.addQueryParameter(name, value) }
        return open(url.build())
    }

    private suspend fun open(url: HttpUrl): ServerPage {
        // Null stands for a viewer page, which needs a second request.
        val page = send(Request.Builder().url(url).build()) { response ->
            response.throwIfFailed()
            when {
                response.isFile ->
                    response.fileInfo().let { if (response.isHtml) ServerPage.Website(it) else ServerPage.File(it) }
                !response.isHtml -> throw ServerException(ServerError.NotMiniserve)
                else -> {
                    val html = response.body.readAtMost(MAX_PAGE_BYTES).decodeToString()
                    when (val parsed = ListingParser.parse(html, response.request.url)) {
                        is HtmlPage.Folder -> ServerPage.Folder(parsed.listing)
                        HtmlPage.Viewer -> null
                        HtmlPage.Other -> throw ServerException(ServerError.NotMiniserve)
                    }
                }
            }
        }
        return page ?: ServerPage.File(fileInfo(url))
    }

    /** Asks for a file's name, type, size and version without reading it. */
    suspend fun fileInfo(file: RemotePath): FileInfo = fileInfo(urlOf(root.segments + file.segments))

    private suspend fun fileInfo(url: HttpUrl): FileInfo = send(fileRequest(url).head().build()) { response ->
        response.throwIfNotFile(url)
        response.fileInfo()
    }

    /** Reads a whole file, or fails with [ServerError.TooLarge] as soon as it exceeds [limitBytes] (`INV-27`). */
    suspend fun readFile(file: RemotePath, limitBytes: Long): FileContent {
        val url = urlOf(root.segments + file.segments)
        return send(fileRequest(url).build()) { response ->
            response.throwIfNotFile(url)
            FileContent(response.fileInfo(), response.body.readAtMost(limitBytes))
        }
    }

    /** Like [readFile], but fails with [ServerError.NotAnImage] before reading anything else. */
    suspend fun readImage(file: RemotePath, limitBytes: Long): FileContent {
        val url = urlOf(root.segments + file.segments)
        return send(fileRequest(url).build()) { response ->
            response.throwIfNotFile(url)
            response.throwIfNotImage()
            FileContent(response.fileInfo(), response.body.readAtMost(limitBytes))
        }
    }

    /**
     * Writes a whole file to [target], which is not closed. Fails with [ServerError.TooLarge] as soon as the file
     * exceeds [limitBytes], and with [ServerError.CannotStore] if writing fails.
     *
     * @param onProgress receives the number of bytes written so far, on a background thread
     */
    suspend fun copyFile(file: RemotePath, target: OutputStream, limitBytes: Long, onProgress: (Long) -> Unit = {}) {
        val url = urlOf(root.segments + file.segments)
        send(fileRequest(url).build()) { response ->
            response.throwIfNotFile(url)
            response.body.copyAtMost(limitBytes, target, onProgress)
        }
    }

    /**
     * Downloads a file, or the rest of it. [read] runs on a thread that it may block, and has always ended when this
     * returns.
     *
     * @param resume asks only for the rest. The server may still send everything, or the rest of another version.
     * @param isPage whether [file] is a folder that shows its index page instead of a list
     */
    suspend fun <T> downloadFile(
        file: RemotePath,
        resume: ResumePoint? = null,
        isPage: Boolean = false,
        read: suspend (Download) -> T,
    ): T {
        val url = urlOf(root.segments + file.segments, isFolder = isPage)
        val request = downloadRequest(url, "true")
        if (resume != null) request.header("Range", "bytes=${resume.position}-").header("If-Range", resume.etag)
        return explainFailures {
            client.newCall(request.build()).awaitToEnd { read(it.toDownload(url, isRest = resume != null)) }
        }
    }

    /**
     * Downloads a folder as an archive, always from its start. An archive that failed on the server ends like a
     * complete one, so the caller has to check its content (`B-11`).
     *
     * @param read as in [downloadFile]
     */
    suspend fun <T> downloadArchive(folder: RemotePath, format: ArchiveFormat, read: suspend (Download) -> T): T {
        val url = urlOf(root.segments + folder.segments, isFolder = true)
        return explainFailures {
            patientClient.newCall(downloadRequest(url, format.queryValue).build()).awaitToEnd { response ->
                val download = response.toDownload(url, isRest = false)
                // A folder with an index page answers with that page.
                if (response.isHtml) throw ServerException(ServerError.NotAFile)
                read(download)
            }
        }
    }

    /** Lets a player read [file] by itself, with the same password and certificate rules as every other request. */
    fun streamFile(file: RemotePath): FileStream {
        val url = urlOf(root.segments + file.segments)
        val checked = client.newBuilder()
        // The first interceptor sees only the last answer, after the redirects.
        checked.interceptors().add(0) { chain ->
            explainFailures {
                val response = chain.proceed(chain.request())
                try {
                    // 416 only says that there is nothing after the position.
                    if (response.code != 416) response.throwIfNotFile(url, mayBeRest = true)
                } catch (e: IOException) {
                    response.close()
                    throw e
                }
                response
            }
        }
        return FileStream(url.newBuilder().addQueryParameter("download", "true").build().toString(), checked.build())
    }

    /** Asks for the file itself (`B-14`) without compression (`B-13`). */
    private fun downloadRequest(url: HttpUrl, download: String): Request.Builder = Request.Builder()
        .url(url.newBuilder().addQueryParameter("download", download).build())
        .header("Accept-Encoding", "identity")

    /** @param isRest whether only the rest of the file was asked for */
    private fun Response.toDownload(requested: HttpUrl, isRest: Boolean): Download {
        val range = contentRange.matchEntire(header("Content-Range").orEmpty())
        val size = range?.groupValues?.get(2)?.toLongOrNull()
        if (isRest && code == 416) {
            // There is nothing after the position. The body is empty, or a proxy's error page.
            val position = size?.takeIf { isFile && comesFrom(requested) }
            return Download(fileInfo().copy(size = size), position, ByteArray(0).toResponseBody())
        }
        throwIfNotFile(requested, mayBeRest = isRest)
        if (code == 206) return Download(fileInfo().copy(size = size), range?.groupValues?.get(1)?.toLongOrNull(), body)
        return Download(fileInfo(), position = 0, body)
    }

    /** Whether [path] is a folder. miniserve redirects a folder without a slash to the same path with one (`B-22`). */
    suspend fun isFolder(path: RemotePath): Boolean =
        send(Request.Builder().url(urlOf(root.segments + path.segments)).head().build()) { response ->
            response.throwIfFailed()
            response.request.url.encodedPath.endsWith("/")
        }

    /**
     * Asks for the size of a folder and everything in it.
     *
     * @param sizeApiPath from [Listing.sizeApiPath]
     * @return the size as the server writes it, or null if this server does not calculate sizes (`B-15`)
     */
    suspend fun folderSize(sizeApiPath: String, folder: RemotePath): String? {
        // The server decodes the path once more. The route prefix must not be part of it.
        val command = buildJsonObject { put("DirSize", "/" + folder.encode()) }
        val request = Request.Builder()
            .url(serverUrl.newBuilder().encodedPath(sizeApiPath).build())
            .post(command.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return send(request) { response ->
            if (response.code == 401) response.throwIfFailed()
            if (!response.isSuccessful) return@send null
            response.body.readAtMost(MAX_MESSAGE_BYTES).decodeToString().trim().takeIf { it.isNotEmpty() && it != "-" }
        }
    }

    /**
     * Uploads [file] into [folder] under its own name. A server that renames duplicates confirms the
     * upload too, so [ChangeResult.CONFIRMED] does not say which name the file has now (`B-6`).
     *
     * A [ServerError.NameTaken] means that the server refuses to overwrite. After a connection error,
     * the file may or may not have been stored.
     *
     * @param lookedAt when the app last asked for the file that this can replace, in milliseconds since 1970. The
     *   upload then reaches the server now or never, see [delete]. Leave it out for large files, because miniserve
     *   would not remove what it has received if the app gives up.
     * @param onProgress receives the number of bytes sent so far, on a background thread
     */
    suspend fun upload(
        folder: RemotePath,
        file: UploadFile,
        lookedAt: Long? = null,
        onProgress: (Long) -> Unit = {},
    ): ChangeResult {
        val job = currentCoroutineContext().job
        val request = changeRequest("upload", folder, lookedAt)
            .header("X-File-Hash", file.sha256)
            .header("X-File-Hash-Function", "SHA256")
            .post(UploadBody(file, job::isActive, onProgress))
        return change(patientClient, request) { response ->
            if (response.code == 409) throw ServerException(ServerError.NameTaken(file.name))
        }
    }

    /**
     * Creates the folder [name] in [parent]. miniserve reports success for a folder that already exists,
     * so this looks first and fails with [ServerError.NameTaken] (`B-18`).
     */
    suspend fun createFolder(parent: RemotePath, name: String) {
        // miniserve would read a backslash as a slash, and create two folders.
        if (!RemotePath.isValidName(name) || '\\' in name) throw ServerException(ServerError.InvalidName(name))
        if (contains(parent, name)) throw ServerException(ServerError.NameTaken(name))
        val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("mkdir", name).build()
        val result = change(client, changeRequest("upload", parent).post(form))
        if (result == ChangeResult.UNCONFIRMED && !contains(parent, name)) {
            throw ServerException(ServerError.NotConfirmed)
        }
    }

    /**
     * Deletes a file, or a folder with everything in it. An item that is already gone counts as deleted,
     * although miniserve answers with an error (`B-19`).
     *
     * If the item is a symlink, miniserve deletes what it points to (`B-16`).
     *
     * @param lookedAt when the app last asked for the file that it wants to delete, in milliseconds since 1970. The
     *   delete then reaches the server now or never, because somebody could store another file under this name: OkHttp
     *   does not send it again by itself when the connection breaks, the phone does not go on sending it after the app
     *   was killed, and it fails if the app was frozen in the meantime. If the app has given up waiting, the delete
     *   can still arrive over HTTP/2, but not after the app's next request.
     *
     *   Send it right after another request. miniserve closes a connection that was idle for five seconds, and if
     *   OkHttp has not noticed that, the delete fails.
     */
    suspend fun delete(item: RemotePath, lookedAt: Long? = null) {
        val parent = requireNotNull(item.parent) { "The server's root cannot be deleted" }
        val body = if (lookedAt == null) ByteArray(0).toRequestBody() else EmptyBodyOnce
        val failure = try {
            if (change(client, changeRequest("rm", item, lookedAt).post(body)) == ChangeResult.CONFIRMED) return
            ServerException(ServerError.NotConfirmed)
        } catch (e: ServerException) {
            e
        }
        val isStillThere = try {
            contains(parent, item.segments.last())
        } catch (e: ServerException) {
            // The refusal says more than the failed check, but "not confirmed" says less.
            throw if (failure.error == ServerError.NotConfirmed) e else failure
        }
        if (isStillThere) throw failure
    }

    private suspend fun contains(folder: RemotePath, name: String): Boolean =
        when (val page = openFolder(folder, Sorting())) {
            is ServerPage.Folder -> page.listing.entries.any { it.name == name }
            // Without a listing, nobody can tell.
            is ServerPage.File, is ServerPage.Website -> throw ServerException(ServerError.NotMiniserve)
        }

    /** The app builds these addresses itself, because those in the page can be wrong (`B-3`, `B-24`). */
    private fun changeRequest(action: String, path: RemotePath, lookedAt: Long? = null): Request.Builder =
        Request.Builder()
            .url(urlOf(root.segments + action).newBuilder().encodedQuery("path=/" + path.encode()).build())
            .tag(NowOrNever::class.java, lookedAt?.let(::NowOrNever))

    private suspend fun change(
        client: OkHttpClient,
        request: Request.Builder,
        checkStatus: (Response) -> Unit = {},
    ): ChangeResult {
        val receipt = MutationReceipt(serverUrl)
        return send(request.header("Referer", receipt.referer).build(), client) { response ->
            checkStatus(response)
            if (response.code >= 400) response.throwIfFailed()
            receipt.check(response)
        }
    }

    private fun urlOf(segments: List<String>, isFolder: Boolean = false): HttpUrl {
        val path = RemotePath(segments).encode()
        return serverUrl.newBuilder()
            .encodedPath(if (isFolder && path.isNotEmpty()) "/$path/" else "/$path")
            .build()
    }

    /** Asks for the file itself (`B-14`) without compression, which would hide its length (`B-13`). */
    private fun fileRequest(url: HttpUrl): Request.Builder = Request.Builder()
        .url(url.newBuilder().addQueryParameter("raw", "true").build())
        .header("Accept-Encoding", "identity")

    private suspend fun <T> send(
        request: Request,
        client: OkHttpClient = this.client,
        read: (Response) -> T,
    ): T = explainFailures { client.newCall(request).await(read) }

    private inline fun <T> explainFailures(block: () -> T): T = try {
        block()
    } catch (e: ServerException) {
        throw e
    } catch (e: IOException) {
        throw ServerException(e.findRejectedCertificate()?.error ?: connectionError(e), e)
    }

    private fun connectionError(e: IOException): ServerError = when (e) {
        is UnknownHostException -> ServerError.UnknownHost(access.address.host)
        is ConnectException, is NoRouteToHostException, is SocketTimeoutException ->
            ServerError.Unreachable(access.address.host)
        is SSLException -> ServerError.SecureConnectionFailed
        else -> ServerError.ConnectionLost
    }

    private fun Response.throwIfFailed() {
        if (isSuccessful) return
        throw ServerException(
            when (code) {
                401 -> if (access.hasCredentials) ServerError.WrongPassword else ServerError.PasswordRequired
                404 -> ServerError.NotFound
                else -> ServerError.Http(code, ErrorPageParser.parse(readMessage(), header("Content-Type")))
            },
        )
    }

    /** Refuses web pages, and answers that were redirected to another path (`INV-19`). */
    private fun Response.throwIfNotFile(requested: HttpUrl, mayBeRest: Boolean = false) {
        throwIfFailed()
        if (!isFile || !(code == 200 || code == 206 && mayBeRest) || !comesFrom(requested)) {
            throw ServerException(ServerError.NotAFile)
        }
    }

    private companion object {
        /** Enough for a folder with more than 15,000 items. */
        const val MAX_PAGE_BYTES = 16L * 1024 * 1024

        /** Far more than miniserve's own error pages need. */
        const val MAX_MESSAGE_BYTES = 256L * 1024

        /** Every file from miniserve has this header, and no page does (`B-12`). */
        val Response.isFile: Boolean get() = header("Content-Disposition") != null

        val Response.isHtml: Boolean
            get() = body.contentType()?.let { it.type == "text" && it.subtype == "html" } == true

        fun Response.comesFrom(requested: HttpUrl): Boolean = request.url.encodedPath == requested.encodedPath

        /** The first position and the size of the whole file. A star stands for either if it is unknown. */
        val contentRange = Regex("""bytes (?:(\d+)-\d+|\*)/(\d+|\*)""")

        fun Response.fileInfo() = FileInfo(
            name = fileNameFrom(header("Content-Disposition").orEmpty()),
            contentType = header("Content-Type"),
            size = header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 },
            etag = header("ETag"),
        )

        fun Response.readMessage(): String = try {
            body.readAtMost(MAX_MESSAGE_BYTES).decodeToString()
        } catch (_: IOException) {
            // The status alone still says what went wrong.
            ""
        }
    }
}

/** OkHttp sends a request with this body only once, like an [UploadBody]. */
private object EmptyBodyOnce : RequestBody() {
    override fun contentType(): MediaType? = null
    override fun contentLength(): Long = 0
    override fun isOneShot(): Boolean = true
    override fun writeTo(sink: BufferedSink) = Unit
}

/** Reads the whole body, but never more than [limitBytes] and one buffer (`INV-27`). */
internal fun ResponseBody.readAtMost(limitBytes: Long): ByteArray {
    val length = contentLength()
    val source = source()
    if (length > limitBytes) throw ServerException(ServerError.TooLarge(limitBytes))
    // With a known length, the bytes are not held twice.
    if (length >= 0) return ByteArray(length.toInt()).also(source::readFully)
    if (source.request(limitBytes + 1)) throw ServerException(ServerError.TooLarge(limitBytes))
    return source.readByteArray()
}

/** Copies the whole body, but never more than [limitBytes]. */
internal fun ResponseBody.copyAtMost(limitBytes: Long, target: OutputStream, onProgress: (Long) -> Unit) {
    if (contentLength() > limitBytes) throw ServerException(ServerError.TooLarge(limitBytes))
    val source = source()
    val buffer = ByteArray(64 * 1024)
    var copied = 0L
    while (true) {
        val count = source.read(buffer)
        if (count < 0) return
        copied += count
        if (copied > limitBytes) throw ServerException(ServerError.TooLarge(limitBytes))
        try {
            target.write(buffer, 0, count)
        } catch (e: IOException) {
            throw ServerException(ServerError.CannotStore, e)
        }
        onProgress(copied)
    }
}

private val dispositionParameter = Regex(""";\s*([^\s=;"]+)\s*=\s*("(?:\\.|[^"\\])*"|[^;]*)""")

/** The file name in a `Content-Disposition` header, or null if it has none that is valid. */
internal fun fileNameFrom(contentDisposition: String): String? {
    val parameters = dispositionParameter.findAll(contentDisposition)
        .associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }
    val extended = parameters["filename*"]
        ?.takeIf { it.startsWith("UTF-8''", ignoreCase = true) }
        ?.let { percentDecodeOrNull(it.substring("UTF-8''".length)) }
    val name = extended ?: parameters["filename"]?.let { value ->
        if (value.startsWith('"')) value.removeSurrounding("\"").replace(Regex("""\\(.)"""), "$1") else value
    }
    return name?.takeIf(RemotePath::isValidName)
}
