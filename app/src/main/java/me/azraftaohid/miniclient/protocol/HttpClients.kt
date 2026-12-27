package me.azraftaohid.miniclient.protocol

import java.io.IOException
import java.security.cert.X509Certificate
import java.util.Date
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
 * @property approvedCertificate accepted from this server's host in addition to trusted CAs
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

/**
 * Thread-safe holder for additional CA certificates (user-imported CAs and Android User CAs) shared between an
 * [HttpClients] instance and its [HttpClients.separate] views.
 */
private class AdditionalTrust(initialLoader: (() -> List<X509Certificate>)?) {
    private val lock = Any()
    private var loader: (() -> List<X509Certificate>)? = initialLoader
    private var loaded: Boolean = initialLoader == null
    private var fingerprints: Set<String> = emptySet()
    private var allAuthorities: List<X509Certificate> = emptyList()

    @Volatile
    private var nextTransitionMillis: Long = Long.MAX_VALUE

    @Volatile
    private var current: X509TrustManager? = null

    fun currentOrNull(): X509TrustManager? = current

    fun trustManager(): X509TrustManager? {
        val now = System.currentTimeMillis()
        if (!loaded || now >= nextTransitionMillis) {
            synchronized(lock) {
                if (!loaded) {
                    val certs = loader?.invoke().orEmpty()
                    loader = null
                    loaded = true
                    applyLocked(certs, now)
                } else if (now >= nextTransitionMillis) {
                    rebuildLocked(now)
                }
            }
        }
        return current
    }

    /** Replaces the additional CA set. Returns true if the effective set of certificates changed. */
    fun update(authorities: List<X509Certificate>): Boolean = synchronized(lock) {
        loader = null
        loaded = true
        applyLocked(authorities, System.currentTimeMillis())
    }

    private fun applyLocked(authorities: List<X509Certificate>, nowMillis: Long): Boolean {
        val byFingerprint = LinkedHashMap<String, X509Certificate>(authorities.size)
        for (cert in authorities) {
            byFingerprint.putIfAbsent(cert.encoded.sha256ColonHex(), cert)
        }
        if (byFingerprint.keys == fingerprints && nowMillis < nextTransitionMillis) return false
        fingerprints = byFingerprint.keys.toSet()
        allAuthorities = byFingerprint.values.toList()
        rebuildLocked(nowMillis)
        return true
    }

    private fun rebuildLocked(nowMillis: Long) {
        current = trustManagerFor(allAuthorities, Date(nowMillis))
        var next = Long.MAX_VALUE
        for (cert in allAuthorities) {
            val notBefore = cert.notBefore.time
            val notAfter = cert.notAfter.time
            if (notBefore > nowMillis && notBefore < next) next = notBefore
            if (notAfter >= nowMillis && notAfter < Long.MAX_VALUE && notAfter + 1 < next) next = notAfter + 1
        }
        nextTransitionMillis = next
    }
}

/** Creates the OkHttp clients. They share connections and threads, but never a password or certificate rule. */
class HttpClients private constructor(
    private val base: OkHttpClient,
    private val systemTrust: X509TrustManager,
    private val additionalTrust: AdditionalTrust,
) {
    private class Entry(val client: OkHttpClient, val trust: ServerTrust, val sslContext: SSLContext)

    private val entries = mutableMapOf<ServerAccess, Entry>()

    /**
     * @param systemTrust decides which certificates are trusted by the platform without user approval
     * @param initialAdditionalAuthorities optional lazy loader for additional CA certificates (imported CAs and
     *   Android User CAs), run before the first TLS verification if [updateAdditionalAuthorities] has not run yet
     */
    constructor(
        systemTrust: X509TrustManager = platformTrustManager(),
        initialAdditionalAuthorities: (() -> List<X509Certificate>)? = null,
    ) : this(createBase(), systemTrust, AdditionalTrust(initialAdditionalAuthorities))

    /**
     * Has no password and belongs to no server. Uses [platformTrustManager] only (never Android User CAs or
     * user-imported custom CAs). Only for images on other sites (`A-4`, `INV-4`).
     */
    val external: OkHttpClient get() = base

    fun clientFor(access: ServerAccess): OkHttpClient = entryFor(access).client

    /**
     * Whether the server has presented any certificate to this client, trusted or not. If it has, it
     * speaks HTTPS (`A-3`). The type of an error does not tell, because Android throws the same one for
     * an untrusted certificate and for an answer in plain HTTP.
     */
    internal fun hasSeenCertificate(access: ServerAccess): Boolean = entryFor(access).trust.hasSeenCertificate

    /** Whether the last TLS verification for [access] had to rely on [ServerAccess.approvedCertificate]. */
    internal fun usedApprovedCertificate(access: ServerAccess): Boolean = entryFor(access).trust.usedApprovedCertificate

    /**
     * Updates the additional CA certificates trusted for saved servers. If the effective set changed, evicts all
     * cached per-server clients and pooled connections so connections authenticated by a removed or disabled CA
     * cannot remain pooled.
     */
    fun updateAdditionalAuthorities(authorities: List<X509Certificate>) {
        if (additionalTrust.update(authorities)) {
            invalidateTrust()
        }
    }

    /**
     * Evicts all cached per-server clients, invalidates their TLS sessions, and clears all pooled connections.
     */
    fun invalidateTrust() {
        val evicted = synchronized(entries) {
            entries.values.toList().also { entries.clear() }
        }
        evicted.forEach { it.sslContext.invalidateSessions() }
        base.connectionPool.evictAll()
    }

    /** Forgets the client and its password. Call this when a server is changed or removed (`INV-8`). */
    fun evict(access: ServerAccess) {
        val removed = synchronized(entries) { entries.remove(access) }
        removed?.sslContext?.invalidateSessions()
    }

    /**
     * Shares the connections, threads, and additional CA trust state, but has clients of its own. Passwords that
     * are only being tried out are forgotten together with the result.
     */
    fun separate(): HttpClients = HttpClients(base, systemTrust, additionalTrust)

    private fun entryFor(access: ServerAccess): Entry = synchronized(entries) {
        entries.getOrPut(access) { build(access) }
    }

    private fun build(access: ServerAccess): Entry {
        val host = access.address.url.toHttpUrl().host
        val trust = ServerTrust(
            host = host,
            approved = access.approvedCertificate,
            system = systemTrust,
            additional = additionalTrust::trustManager,
            currentAdditional = additionalTrust::currentOrNull,
            systemVerifier = base.hostnameVerifier,
        )
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(trust), null)
        val client = base.newBuilder()
            .addInterceptor(SameOriginInterceptor(access))
            .addNetworkInterceptor(NowOrNeverInterceptor)
            .sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier(trust)
            .build()
        return Entry(client, trust, context)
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

        fun SSLContext.invalidateSessions() {
            val sessions = clientSessionContext ?: return
            val ids = sessions.ids
            while (ids.hasMoreElements()) {
                sessions.getSession(ids.nextElement())?.invalidate()
            }
        }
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
