package me.azraftaohid.miniclient.protocol

import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import me.azraftaohid.miniclient.core.ServerAddress
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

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
