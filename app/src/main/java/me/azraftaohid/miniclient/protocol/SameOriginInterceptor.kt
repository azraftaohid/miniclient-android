package me.azraftaohid.miniclient.protocol

import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Sends the password only to the exact scheme, host and port of its server (`INV-2`), and follows
 * redirects only there. Every other redirect becomes a [ServerError] without another request.
 *
 * Only `GET` and `HEAD` are redirected. For anything else, the caller gets the redirect itself (`B-2`).
 */
internal class SameOriginInterceptor(private val access: ServerAccess) : Interceptor {
    private val server = access.address.url.toHttpUrl()

    // OkHttp uses ISO-8859-1 by default, but miniserve accepts only UTF-8 (B-20).
    private val authorization =
        if (access.hasCredentials) Credentials.basic(access.user, access.password, Charsets.UTF_8) else null

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        val mayRedirect = request.method == "GET" || request.method == "HEAD"
        repeat(MAX_REDIRECTS + 1) {
            val response = chain.proceed(authorize(request))
            val location = response.header("Location")
            if (!mayRedirect || response.code !in redirectCodes || location == null) return response
            response.close()
            request = request.newBuilder().url(resolveRedirect(request.url, location)).build()
        }
        throw ServerException(ServerError.TooManyRedirects)
    }

    private fun authorize(request: Request): Request =
        if (authorization != null && request.url.hasSameOriginAs(server)) {
            request.newBuilder().header("Authorization", authorization).build()
        } else {
            request
        }

    private fun resolveRedirect(from: HttpUrl, location: String): HttpUrl {
        val target = from.resolve(location)
            ?: throw ServerException(ServerError.RedirectsElsewhere(withoutUserInfo(location)))
        if (target.hasSameOriginAs(from)) return target
        throw ServerException(
            when {
                from.isHttps && !target.isHttps -> ServerError.RedirectsToHttp
                !from.isHttps && target.isHttps && target.host == from.host ->
                    ServerError.NowUsesHttps(access.address.copy(scheme = Scheme.HTTPS, port = target.port))
                else -> ServerError.RedirectsElsewhere(target.newBuilder().username("").password("").build().toString())
            },
        )
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        val redirectCodes = setOf(301, 302, 303, 307, 308)
    }
}

internal fun HttpUrl.hasSameOriginAs(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port
