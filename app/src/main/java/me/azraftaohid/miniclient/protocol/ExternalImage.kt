package me.azraftaohid.miniclient.protocol

import java.io.IOException
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response

private const val MAX_REDIRECTS = 5
private val redirectCodes = setOf(301, 302, 303, 307, 308)

/**
 * Reads an image from another site with the client that has no password (`A-4`). Fails with
 * [ServerError.TooLarge] as soon as it exceeds [limitBytes], and with [ServerError.NotAnImage] for anything else.
 *
 * Redirects are followed here, because OkHttp's own are off. They never lead from HTTPS to HTTP (`INV-3`).
 */
suspend fun HttpClients.readExternalImage(url: String, limitBytes: Long): FileContent {
    var target = url.toHttpUrlOrNull()?.withoutCredentials() ?: throw ServerException(ServerError.NotAnImage)
    repeat(MAX_REDIRECTS + 1) {
        val current = target
        val content = try {
            external.newCall(Request.Builder().url(current).build()).await { response ->
                val location = response.header("Location")
                if (response.code in redirectCodes && location != null) {
                    target = current.follow(location)
                    null
                } else {
                    response.readImage(limitBytes)
                }
            }
        } catch (e: ServerException) {
            throw e
        } catch (e: IOException) {
            throw ServerException(ServerError.ConnectionLost, e)
        }
        if (content != null) return content
    }
    throw ServerException(ServerError.TooManyRedirects)
}

internal fun HttpUrl.follow(location: String): HttpUrl {
    val next = resolve(location)?.withoutCredentials() ?: throw ServerException(ServerError.NotAnImage)
    if (isHttps && !next.isHttps) throw ServerException(ServerError.RedirectsToHttp)
    return next
}

private fun HttpUrl.withoutCredentials(): HttpUrl = newBuilder().username("").password("").build()

private fun Response.readImage(limitBytes: Long): FileContent {
    if (!isSuccessful) throw ServerException(ServerError.Http(code, detail = null))
    throwIfNotImage()
    val type = header("Content-Type")
    return FileContent(FileInfo(name = null, type, size = null, etag = null), body.readAtMost(limitBytes))
}

/** Looks only at the headers, so nothing else is downloaded. */
internal fun Response.throwIfNotImage() {
    if (header("Content-Type")?.trim()?.startsWith("image/", ignoreCase = true) != true) {
        throw ServerException(ServerError.NotAnImage)
    }
}
