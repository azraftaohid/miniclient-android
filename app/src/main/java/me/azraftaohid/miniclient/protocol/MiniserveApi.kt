package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.core.percentDecodeOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody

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
 * Every request to one miniserve. All functions throw [ServerException] if they fail.
 *
 * @param root the path of the server's root in URLs, from [Listing.root]. Until a listing has been
 *   loaded, the address itself takes its place.
 */
class MiniserveApi(
    clients: HttpClients,
    private val access: ServerAccess,
    private val root: RemotePath = access.address.path,
) {
    private val client = clients.clientFor(access)
    private val serverUrl = access.address.url.toHttpUrl()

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
            val isHtml = response.body.contentType()?.let { it.type == "text" && it.subtype == "html" } == true
            when {
                response.isFile -> response.fileInfo().let { if (isHtml) ServerPage.Website(it) else ServerPage.File(it) }
                !isHtml -> throw ServerException(ServerError.NotMiniserve)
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

    private suspend fun <T> send(request: Request, read: (Response) -> T): T = try {
        client.newCall(request).await(read)
    } catch (e: ServerException) {
        throw e
    } catch (e: IOException) {
        throw ServerException(connectionError(e), e)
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
    private fun Response.throwIfNotFile(requested: HttpUrl) {
        throwIfFailed()
        if (!isFile || code != 200 || request.url.encodedPath != requested.encodedPath) {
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

        fun Response.fileInfo() = FileInfo(
            name = fileNameFrom(header("Content-Disposition").orEmpty()),
            contentType = header("Content-Type"),
            size = header("Content-Length")?.toLongOrNull(),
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
