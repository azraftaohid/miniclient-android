package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.math.abs
import me.azraftaohid.miniclient.core.ServerAddress
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Everything needed to talk to one server. Two equal values share a client.
 *
 * @property approvedCertificate accepted from this server's host in addition to those Android trusts
 */
data class ServerAccess(
    val address: ServerAddress,
    val user: String = "",
    val password: String = "",
    val approvedCertificate: ApprovedCertificate? = null,
) {
    val hasCredentials: Boolean get() = user.isNotEmpty() || password.isNotEmpty()

    /** Leaves out the user name and password (`INV-1`). */
    override fun toString(): String = "ServerAccess($address)"
}

/** Creates the OkHttp clients. They share connections and threads, but never a password or certificate rule. */
class HttpClients private constructor(private val base: OkHttpClient, private val systemTrust: X509TrustManager) {
    private class Entry(val client: OkHttpClient, val trust: ServerTrust)

    private val entries = mutableMapOf<ServerAccess, Entry>()

    /** @param systemTrust decides which certificates are trusted without the user's approval */
    constructor(systemTrust: X509TrustManager = platformTrustManager()) : this(createBase(), systemTrust)

    /** Has no password and belongs to no server. Only for images on other sites (`A-4`). */
    val external: OkHttpClient get() = base

    fun clientFor(access: ServerAccess): OkHttpClient = entryFor(access).client

    /**
     * Whether the server has presented any certificate to this client, trusted or not. If it has, it
     * speaks HTTPS (`A-3`). The type of an error does not tell, because Android throws the same one for
     * an untrusted certificate and for an answer in plain HTTP.
     */
    internal fun hasSeenCertificate(access: ServerAccess): Boolean = entryFor(access).trust.hasSeenCertificate

    /** Forgets the client and its password. Call this when a server is changed or removed (`INV-8`). */
    fun evict(access: ServerAccess) {
        synchronized(entries) { entries.remove(access) }
    }

    /**
     * Shares the connections and threads, but has clients of its own. Passwords that are only being tried
     * out are forgotten together with the result.
     */
    fun separate(): HttpClients = HttpClients(base, systemTrust)

    private fun entryFor(access: ServerAccess): Entry = synchronized(entries) {
        entries.getOrPut(access) { build(access) }
    }

    private fun build(access: ServerAccess): Entry {
        val host = access.address.url.toHttpUrl().host
        val trust = ServerTrust(host, access.approvedCertificate, systemTrust, base.hostnameVerifier)
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trust), null)
        val client = base.newBuilder()
            .addInterceptor(SameOriginInterceptor(access))
            .addNetworkInterceptor(NowOrNeverInterceptor)
            .sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier(trust)
            .build()
        return Entry(client, trust)
    }

    private companion object {
        fun createBase(): OkHttpClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            // SameOriginInterceptor follows the redirects that are allowed.
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}

/**
 * Marks a change that must reach the server now or never, because the app has decided on it by what the server held at
 * [lookedAt]. If it arrived much later, it could hit a file that somebody has stored since.
 *
 * @property lookedAt when the app asked the server, in milliseconds since 1970
 */
internal class NowOrNever(val lookedAt: Long)

private object NowOrNeverInterceptor : Interceptor {
    /** The answer can be a file of 1 MiB on a line that was slowed down to 32 kbit/s, which takes four minutes. */
    private const val LONGEST_DELAY = 10 * 60 * 1000L

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val mark = request.tag(NowOrNever::class.java) ?: return chain.proceed(request)
        // Android can freeze an app in the background at any moment, and for hours.
        val delay = abs(System.currentTimeMillis() - mark.lookedAt)
        if (delay > LONGEST_DELAY) throw IOException("The app has looked at the server $delay ms ago")

        // If the app gives up or is killed, this resets the connection. Otherwise the phone's system would go on
        // sending the request.
        val socket = checkNotNull(chain.connection()).socket()
        socket.setSoLinger(true, 0)
        // Other requests on this connection end in the usual way. For example, miniserve removes the temporary file of
        // a cancelled upload only then.
        return chain.proceed(request).also { socket.setSoLinger(false, 0) }
    }
}
