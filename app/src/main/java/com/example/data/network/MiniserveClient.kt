package com.example.data.network

import com.example.data.model.ArchiveType
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.MiniserveCapabilities
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

sealed class MiniserveException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized(message: String = "Authentication required") : MiniserveException(message)
    class Forbidden(message: String = "Operation forbidden by server") : MiniserveException(message)
    class Conflict(message: String = "File already exists on server") : MiniserveException(message)
    class NotFound(message: String = "Path not found on server") : MiniserveException(message)
    class BadRequest(message: String) : MiniserveException(message)
    class Network(message: String, cause: Throwable? = null) : MiniserveException(message, cause)
}

data class RawTextResult(
    val text: String,
    val contentType: String?,
    val sizeBytes: Long,
    val eTag: String?
)

class MiniserveClient {

    suspend fun checkHealth(endpoint: EndpointConnection): Boolean = withContext(Dispatchers.IO) {
        val base = normalizeEndpointUrl(endpoint.baseUrl).toHttpUrlOrNull() ?: return@withContext false
        val client = OkHttpClientFactory.create(endpoint)

        val candidates = listOfNotNull(
            base.newBuilder().addPathSegments("__miniserve_internal/healthcheck").build(),
            base.resolve("/__miniserve_internal/healthcheck")
        ).distinctBy { it.toString() }

        for (url in candidates) {
            val req = Request.Builder().url(url).get().build()
            runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) return@withContext true
                }
            }
        }
        false
    }

    suspend fun fetchListing(
        endpoint: EndpointConnection,
        targetUrl: String? = null,
        sortMethod: SortMethod? = null,
        sortOrder: SortOrder? = null,
        searchQuery: String? = null
    ): DirectoryListing = withContext(Dispatchers.IO) {
        val normalizedBase = normalizeEndpointUrl(endpoint.baseUrl)
        val rawTarget = targetUrl ?: normalizedBase
        val httpUrlBuilder = (rawTarget.toHttpUrlOrNull()
            ?: throw MiniserveException.BadRequest("Invalid URL: $rawTarget")).newBuilder()

        httpUrlBuilder.removeAllQueryParameters("sort")
        httpUrlBuilder.removeAllQueryParameters("order")
        httpUrlBuilder.removeAllQueryParameters("search")
        httpUrlBuilder.removeAllQueryParameters("raw")
        httpUrlBuilder.removeAllQueryParameters("download")

        if (sortMethod != null && sortOrder != null) {
            httpUrlBuilder.addQueryParameter("sort", sortMethod.queryValue)
            httpUrlBuilder.addQueryParameter("order", sortOrder.queryValue)
        }
        if (!searchQuery.isNullOrBlank()) {
            httpUrlBuilder.addQueryParameter("search", searchQuery.trim())
        }

        val requestUrl = httpUrlBuilder.build()
        val client = OkHttpClientFactory.create(endpoint)
        val request = Request.Builder()
            .url(requestUrl)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                mapHttpError(response.code, response.message)
                val finalUrl = response.request.url.toString()
                val contentType = response.header("Content-Type") ?: ""

                if (contentType.contains("text/html", ignoreCase = true)) {
                    val html = response.body?.string().orEmpty()
                    val doc = Jsoup.parse(html, finalUrl)
                    if (MiniserveHtmlParser.isMiniserveDirectoryDocument(doc)) {
                        val effectiveBase = resolveCanonicalBaseUrl(normalizedBase, finalUrl)
                        return@withContext MiniserveHtmlParser.parseDirectoryDocument(
                            doc = doc,
                            currentUrl = finalUrl,
                            baseUrl = effectiveBase
                        )
                    }
                }

                // Single-file or custom index.html fallback
                val fileName = response.request.url.pathSegments.lastOrNull()?.ifBlank { null }
                    ?: response.request.url.host
                DirectoryListing(
                    currentUrl = finalUrl,
                    relativePath = "/",
                    pageTitle = fileName,
                    breadcrumbs = emptyList(),
                    entries = emptyList(),
                    capabilities = MiniserveCapabilities(),
                    isRoot = true,
                    singleFileDetected = true,
                    singleFileContentType = contentType
                )
            }
        } catch (e: MiniserveException) {
            throw e
        } catch (e: IOException) {
            throw MiniserveException.Network(e.message ?: "Connection failed", e)
        }
    }

    suspend fun fetchDirSize(
        endpoint: EndpointConnection,
        apiRouteUrl: String,
        targetPath: String
    ): String? = withContext(Dispatchers.IO) {
        val client = OkHttpClientFactory.create(endpoint)
        val payload = JSONObject().put("DirSize", targetPath).toString()
        val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(apiRouteUrl)
            .header("Accept", "application/json")
            .post(body)
            .build()

        runCatching {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val text = resp.body?.string()?.trim().orEmpty()
                if (text.isBlank() || text == "-") null else text
            }
        }.getOrNull()
    }

    suspend fun fetchRawText(
        endpoint: EndpointConnection,
        fileUrl: String,
        maxBytes: Long = 4L * 1024L * 1024L
    ): RawTextResult = withContext(Dispatchers.IO) {
        val parsed = fileUrl.toHttpUrlOrNull()
            ?: throw MiniserveException.BadRequest("Invalid file URL")
        val rawUrl = parsed.newBuilder()
            .removeAllQueryParameters("download")
            .setQueryParameter("raw", "true")
            .build()

        val client = OkHttpClientFactory.create(endpoint)
        val request = Request.Builder().url(rawUrl).get().build()

        try {
            client.newCall(request).execute().use { resp ->
                mapHttpError(resp.code, resp.message)
                val body = resp.body ?: throw MiniserveException.Network("Empty response body")
                val contentLength = body.contentLength()
                if (contentLength > maxBytes) {
                    throw MiniserveException.BadRequest(
                        "File is too large for inline text viewer (${contentLength / (1024 * 1024)} MB). Download it instead."
                    )
                }
                val bytes = body.bytes()
                if (bytes.size > maxBytes) {
                    throw MiniserveException.BadRequest(
                        "File is too large for inline text viewer. Download it instead."
                    )
                }
                val sniffLen = minOf(bytes.size, 8192)
                if ((0 until sniffLen).any { bytes[it] == 0.toByte() }) {
                    throw MiniserveException.BadRequest("Binary file detected (contains NUL bytes).")
                }
                RawTextResult(
                    text = bytes.toString(Charsets.UTF_8),
                    contentType = resp.header("Content-Type"),
                    sizeBytes = bytes.size.toLong(),
                    eTag = resp.header("ETag")
                )
            }
        } catch (e: MiniserveException) {
            throw e
        } catch (e: IOException) {
            throw MiniserveException.Network(e.message ?: "Failed to fetch file", e)
        }
    }

    suspend fun downloadToStream(
        endpoint: EndpointConnection,
        fileUrl: String,
        archiveType: ArchiveType? = null,
        forceDownloadParam: Boolean = true,
        onCallCreated: (Call) -> Unit = {},
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit,
        outputProvider: suspend () -> OutputStream
    ): Pair<Long, String?> = withContext(Dispatchers.IO) {
        val parsed = fileUrl.toHttpUrlOrNull()
            ?: throw MiniserveException.BadRequest("Invalid download URL")
        val targetBuilder = parsed.newBuilder()
        if (archiveType != null) {
            targetBuilder.setQueryParameter("download", archiveType.queryValue)
        } else if (forceDownloadParam) {
            targetBuilder.setQueryParameter("download", "true")
        }

        val client = OkHttpClientFactory.createForStreaming(endpoint)
        val request = Request.Builder().url(targetBuilder.build()).get().build()
        val call = client.newCall(request)
        onCallCreated(call)

        try {
            call.execute().use { resp ->
                mapHttpError(resp.code, resp.message)
                val body = resp.body ?: throw MiniserveException.Network("Empty response body")
                val totalBytes = body.contentLength()
                val mimeType = resp.header("Content-Type")
                var downloaded = 0L

                outputProvider().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            if (call.isCanceled()) throw IOException("Transfer cancelled")
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, totalBytes)
                        }
                        out.flush()
                    }
                }
                downloaded to mimeType
            }
        } catch (e: MiniserveException) {
            throw e
        } catch (e: IOException) {
            throw MiniserveException.Network(e.message ?: "Download interrupted", e)
        }
    }

    suspend fun uploadFile(
        endpoint: EndpointConnection,
        uploadActionUrl: String,
        fileName: String,
        mimeType: String?,
        contentLength: Long,
        sha256Hex: String?,
        inputStreamProvider: () -> InputStream,
        onCallCreated: (Call) -> Unit = {},
        onProgress: (bytesSent: Long, totalBytes: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        val client = OkHttpClientFactory.createNoRedirect(endpoint)
        val mediaType = (mimeType ?: "application/octet-stream").toMediaTypeOrNull()
        val activeCallRef = AtomicReference<Call?>(null)

        val streamingBody = object : RequestBody() {
            override fun contentType() = mediaType
            override fun contentLength(): Long = contentLength

            override fun writeTo(sink: BufferedSink) {
                inputStreamProvider().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var uploaded = 0L
                    while (true) {
                        if (activeCallRef.get()?.isCanceled() == true) {
                            throw IOException("Transfer cancelled")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        sink.write(buffer, 0, read)
                        uploaded += read
                        onProgress(uploaded, contentLength)
                    }
                }
            }
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file_to_upload", fileName, streamingBody)
            .build()

        val reqBuilder = Request.Builder()
            .url(uploadActionUrl)
            .post(multipart)

        if (!sha256Hex.isNullOrBlank()) {
            reqBuilder.header("X-File-Hash-Function", "SHA256")
            reqBuilder.header("X-File-Hash", sha256Hex)
        }

        try {
            executeMutationStoppingAtSeeOther(
                noRedirectClient = client,
                initialRequest = reqBuilder.build(),
                onCallCreated = { call ->
                    activeCallRef.set(call)
                    onCallCreated(call)
                }
            )
        } catch (e: MiniserveException) {
            throw e
        } catch (e: IOException) {
            throw MiniserveException.Network(e.message ?: "Upload failed", e)
        }
    }

    suspend fun uploadTextContent(
        endpoint: EndpointConnection,
        uploadActionUrl: String,
        fileName: String,
        content: String,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val sha256 = sha256Hex(bytes)
        uploadFile(
            endpoint = endpoint,
            uploadActionUrl = uploadActionUrl,
            fileName = fileName,
            mimeType = "text/plain; charset=utf-8",
            contentLength = bytes.size.toLong(),
            sha256Hex = sha256,
            inputStreamProvider = { bytes.inputStream() },
            onProgress = onProgress
        )
    }

    suspend fun createDirectory(
        endpoint: EndpointConnection,
        mkdirActionUrl: String,
        directoryName: String
    ) = withContext(Dispatchers.IO) {
        val client = OkHttpClientFactory.createNoRedirect(endpoint)
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("mkdir", directoryName)
            .build()

        val request = Request.Builder()
            .url(mkdirActionUrl)
            .post(multipart)
            .build()

        try {
            executeMutationStoppingAtSeeOther(client, request)
        } catch (e: MiniserveException) {
            throw e
        } catch (e: IOException) {
            throw MiniserveException.Network(e.message ?: "Create directory failed", e)
        }
    }

    suspend fun deleteItem(
        endpoint: EndpointConnection,
        rmActionUrl: String
    ) = withContext(Dispatchers.IO) {
        val client = OkHttpClientFactory.createNoRedirect(endpoint)
        val request = Request.Builder()
            .url(rmActionUrl)
            .post("".toRequestBody(null))
            .build()

        try {
            executeMutationStoppingAtSeeOther(client, request)
        } catch (e: MiniserveException) {
            throw e
        } catch (e: IOException) {
            throw MiniserveException.Network(e.message ?: "Delete failed", e)
        }
    }

    private fun executeMutationStoppingAtSeeOther(
        noRedirectClient: okhttp3.OkHttpClient,
        initialRequest: Request,
        onCallCreated: (Call) -> Unit = {}
    ) {
        var currentRequest = initialRequest
        var redirectCount = 0

        while (redirectCount <= 5) {
            val call = noRedirectClient.newCall(currentRequest)
            onCallCreated(call)
            call.execute().use { resp ->
                if (resp.code == 303 || resp.isSuccessful) {
                    return
                }
                if (resp.code in listOf(301, 302, 307, 308)) {
                    val location = resp.header("Location")?.takeIf { it.isNotBlank() }
                    val nextUrl = location?.let { currentRequest.url.resolve(it) }
                    if (nextUrl != null) {
                        val nextBuilder = currentRequest.newBuilder().url(nextUrl)
                        if (resp.code == 301 || resp.code == 302) {
                            nextBuilder.get()
                        }
                        currentRequest = nextBuilder.build()
                        redirectCount++
                        return@use
                    }
                }
                val errBody = runCatching { resp.body?.string() }.getOrNull()
                mapHttpError(resp.code, errBody?.takeIf { it.isNotBlank() } ?: resp.message)
                return
            }
        }
        throw MiniserveException.Network("Too many redirects during server mutation")
    }

    private fun mapHttpError(code: Int, message: String) {
        when (code) {
            in 200..299, 303 -> return
            401 -> throw MiniserveException.Unauthorized()
            403 -> throw MiniserveException.Forbidden(message.ifBlank { "Permission denied by server" })
            404 -> throw MiniserveException.NotFound(message.ifBlank { "Resource not found" })
            409 -> throw MiniserveException.Conflict(
                message.ifBlank { "File already exists (server duplicate policy is set to error)" }
            )
            in 400..499 -> throw MiniserveException.BadRequest("HTTP $code: $message")
            else -> throw MiniserveException.Network("Server returned HTTP $code: $message")
        }
    }

    companion object {
        fun normalizeEndpointUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "http://$trimmed"
            }
            val parsed = withScheme.toHttpUrlOrNull() ?: return withScheme.trimEnd('/')
            val normalizedPath = parsed.encodedPath.trimEnd('/')
            return parsed.newBuilder()
                .encodedPath(if (normalizedPath.isEmpty()) "/" else normalizedPath)
                .build()
                .toString()
                .trimEnd('/')
        }

        fun resolveCanonicalBaseUrl(initialNormalizedBase: String, finalListingUrl: String): String {
            val baseHttp = initialNormalizedBase.toHttpUrlOrNull() ?: return initialNormalizedBase
            val finalHttp = finalListingUrl.toHttpUrlOrNull() ?: return initialNormalizedBase
            if (!baseHttp.host.equals(finalHttp.host, ignoreCase = true)) {
                return initialNormalizedBase
            }
            return baseHttp.newBuilder()
                .scheme(finalHttp.scheme)
                .port(finalHttp.port)
                .build()
                .toString()
                .trimEnd('/')
        }

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(stream: InputStream): String {
            return sha256AndSize(stream).first
        }

        fun sha256AndSize(stream: InputStream): Pair<String, Long> {
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(16 * 1024)
            var totalRead = 0L
            stream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    md.update(buffer, 0, read)
                    totalRead += read
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            return hex to totalRead
        }
    }
}
