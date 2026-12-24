package me.azraftaohid.miniclient.ui.markdown

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.files.RemoteImage
import me.azraftaohid.miniclient.files.RemoteLink

/** The origin of the page. Names in `.invalid` never exist, so nothing can be sent there by accident. */
internal const val PAGE_ORIGIN = "https://miniclient.invalid"
internal const val PAGE_URL = "$PAGE_ORIGIN/index.html"
private const val IMAGE_PREFIX = "$PAGE_ORIGIN/img?u="
private const val LINK_PREFIX = "$PAGE_ORIGIN/link?u="

/** Even a style or image that a document manages to add can only come from the app itself (`INV-7`). */
private const val CONTENT_POLICY = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; " +
    "font-src 'self'; img-src 'self'"

private val assetName = Regex("""/((?:fonts/)?[A-Za-z0-9_-]+\.(html|js|css|woff2))""")
private val assetTypes = mapOf("html" to "text/html", "js" to "text/javascript", "css" to "text/css", "woff2" to "font/woff2")

/** What a document's links and relative addresses refer to. */
internal class MarkdownSource(private val files: RemoteFiles, private val serverId: String, private val file: RemotePath) {
    /** Two sources with the same key show the same document. */
    val key: String get() = "$serverId/${file.encode()}"

    suspend fun url(): String = files.documentUrl(serverId, file)

    suspend fun resolve(url: String): RemoteLink = files.resolveLink(serverId, url)

    /** @return null for an image on another site, unless [mayLoadExternal] */
    suspend fun image(url: String, mayLoadExternal: Boolean): RemoteImage? =
        files.readLinkedImage(serverId, url) ?: if (mayLoadExternal) files.readExternalImage(url) else null
}

/**
 * Answers every request of the page, on the web view's own threads (`INV-7`). It never returns null, because
 * the web view would then use the network itself.
 *
 * @param openAsset opens a file of the bundled page
 * @param onExternalImage called on a background thread when an image on another site was left out
 */
internal class PageRequests(
    private val source: MarkdownSource,
    private val openAsset: (String) -> InputStream,
    private val onExternalImage: () -> Unit,
) {
    @Volatile
    var mayLoadExternal = false

    private val job: CompletableJob = Job()

    /** Each image can take [me.azraftaohid.miniclient.core.Limits.LOAD_IMAGE] of memory. */
    private val slots = Semaphore(IMAGES_AT_ONCE)

    fun answer(request: WebResourceRequest): WebResourceResponse {
        val url = request.url.toString()
        val asset = assetName.matchEntire(url.removePrefix(PAGE_ORIGIN))
        return when {
            request.method != "GET" || !url.startsWith("$PAGE_ORIGIN/") -> blocked()
            asset != null -> try {
                response(assetTypes.getValue(asset.groupValues[2]), openAsset(asset.groupValues[1]))
            } catch (_: IOException) {
                blocked()
            }
            url.startsWith(IMAGE_PREFIX) -> decode(url, IMAGE_PREFIX)?.let(::image) ?: blocked()
            else -> blocked()
        }
    }

    private fun image(url: String): WebResourceResponse? {
        val image = try {
            runBlocking(job) { slots.withPermit { source.image(url, mayLoadExternal) } }
        } catch (_: ServerException) {
            // The page shows the image's description instead.
            return null
        } catch (_: CancellationException) {
            // The page is closed. No coroutine is waiting for this thread.
            return null
        }
        if (image == null) {
            if (isWebAddress(url)) onExternalImage()
            return null
        }
        return response(image.mimeType, image.bytes.inputStream())
    }

    /** Stops loading images. */
    fun close() = job.cancel()

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked", headers, "".byteInputStream())

    private fun response(type: String, data: InputStream) =
        WebResourceResponse(type, "utf-8".takeIf { type.startsWith("text/") }, 200, "OK", headers, data)

    private companion object {
        const val IMAGES_AT_ONCE = 3
        val headers = mapOf(
            "Content-Security-Policy" to CONTENT_POLICY,
            "Cache-Control" to "no-store",
            "X-Content-Type-Options" to "nosniff",
        )
    }
}

/** The address that a link in the document has, or null if [url] is not such a link. */
internal fun linkTargetOf(url: String): String? = if (url.startsWith(LINK_PREFIX)) decode(url, LINK_PREFIX) else null

internal fun isWebAddress(url: String) =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

private fun decode(url: String, prefix: String): String? = try {
    // The script escapes a plus sign, so none is left for this to turn into a space.
    URLDecoder.decode(url.removePrefix(prefix).substringBefore('&'), "UTF-8")
} catch (_: IllegalArgumentException) {
    null
}
