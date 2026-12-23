package me.azraftaohid.miniclient.protocol

import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import me.azraftaohid.miniclient.core.ServerAddress
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/** Everything needed to talk to one server. Two equal values share a client. */
data class ServerAccess(
    val address: ServerAddress,
    val user: String = "",
    val password: String = "",
    val certificateRule: CertificateRule? = null,
) {
    val hasCredentials: Boolean get() = user.isNotEmpty() || password.isNotEmpty()

    /** Leaves out the user name and password (`INV-1`). */
    override fun toString(): String = "ServerAccess($address)"
}

/** Replaces the system's certificate and host name checks for one server. S-6 builds it from the approved certificate. */
class CertificateRule(val trustManager: X509TrustManager, val hostnameVerifier: HostnameVerifier)

/** Creates the OkHttp clients. They share connections and threads, but never a password or certificate rule. */
class HttpClients {
    private val base = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 16 })
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        // SameOriginInterceptor follows the redirects that are allowed.
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val clients = mutableMapOf<ServerAccess, OkHttpClient>()

    /** Has no password and belongs to no server. Only for images on other sites (`A-4`). */
    val external: OkHttpClient get() = base

    fun clientFor(access: ServerAccess): OkHttpClient = synchronized(clients) {
        clients.getOrPut(access) { build(access) }
    }

    /** Forgets the client and its password. Call this when a server is changed or removed (`INV-8`). */
    fun evict(access: ServerAccess) {
        synchronized(clients) { clients.remove(access) }
    }

    private fun build(access: ServerAccess): OkHttpClient {
        val builder = base.newBuilder().addInterceptor(SameOriginInterceptor(access))
        access.certificateRule?.let { rule ->
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(rule.trustManager), null)
            builder.sslSocketFactory(context.socketFactory, rule.trustManager)
            builder.hostnameVerifier(rule.hostnameVerifier)
        }
        return builder.build()
    }
}
