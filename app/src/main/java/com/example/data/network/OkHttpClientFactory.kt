package com.example.data.network

import android.annotation.SuppressLint
import android.content.Context
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import com.example.data.model.EndpointConnection
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object OkHttpClientFactory {

    private data class ClientCacheKey(
        val scheme: String,
        val host: String,
        val port: Int,
        val username: String,
        val password: String,
        val allowInsecureTls: Boolean
    )

    private val sharedBaseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 16
                }
            )
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val clientCache = ConcurrentHashMap<ClientCacheKey, OkHttpClient>()

    fun create(endpoint: EndpointConnection): OkHttpClient {
        val parsed = MiniserveClient.normalizeEndpointUrl(endpoint.baseUrl).toHttpUrlOrNull()
        val key = ClientCacheKey(
            scheme = parsed?.scheme ?: "http",
            host = parsed?.host?.lowercase() ?: "",
            port = parsed?.port ?: -1,
            username = endpoint.username,
            password = endpoint.password,
            allowInsecureTls = endpoint.allowInsecureTls
        )

        return clientCache.getOrPut(key) {
            buildClientForKey(key)
        }
    }

    fun createForStreaming(endpoint: EndpointConnection): OkHttpClient {
        return create(endpoint).newBuilder()
            .readTimeout(5, TimeUnit.MINUTES)
            .writeTimeout(5, TimeUnit.MINUTES)
            .build()
    }

    fun createNoRedirect(endpoint: EndpointConnection): OkHttpClient {
        return create(endpoint).newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun evictAll() {
        clientCache.clear()
    }

    fun createSharedImageLoader(
        context: Context,
        activeEndpointProvider: () -> EndpointConnection?
    ): ImageLoader {
        val delegatingCallFactory = Call.Factory { request ->
            val active = activeEndpointProvider()
            val client = if (active != null) create(active) else sharedBaseClient
            client.newCall(request)
        }
        return ImageLoader.Builder(context.applicationContext)
            .callFactory(delegatingCallFactory)
            .crossfade(true)
            .build()
    }

    fun createImageLoader(context: Context, okHttpClient: OkHttpClient): ImageLoader {
        val callFactory = Call.Factory { request -> okHttpClient.newCall(request) }
        return ImageLoader.Builder(context.applicationContext)
            .callFactory(callFactory)
            .crossfade(true)
            .build()
    }

    @OptIn(ExperimentalCoilApi::class)
    fun clearImageCaches(imageLoader: ImageLoader) {
        runCatching { imageLoader.memoryCache?.clear() }
    }

    private fun buildClientForKey(key: ClientCacheKey): OkHttpClient {
        val builder = sharedBaseClient.newBuilder()

        if (key.username.isNotBlank() || key.password.isNotBlank()) {
            val credential = Credentials.basic(key.username, key.password)
            builder.addInterceptor { chain ->
                val req = chain.request()
                val reqUrl = req.url
                val sameHost = key.host.isEmpty() || reqUrl.host.equals(key.host, ignoreCase = true)
                val samePortOrHttpsUpgrade = key.port == -1 ||
                    reqUrl.port == key.port ||
                    (key.scheme == "http" && reqUrl.scheme == "https" && (reqUrl.port == 443 || key.port == 80))

                val nextReq = if (sameHost && samePortOrHttpsUpgrade && req.header("Authorization") == null) {
                    req.newBuilder().header("Authorization", credential).build()
                } else {
                    req
                }
                chain.proceed(nextReq)
            }
        }

        if (key.allowInsecureTls) {
            configureTrustAll(builder)
        }

        return builder.build()
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun configureTrustAll(builder: OkHttpClient.Builder) {
        val trustAllCerts = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        )
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustAllCerts, SecureRandom())
        val trustManager = trustAllCerts[0] as X509TrustManager
        builder.sslSocketFactory(sslContext.socketFactory, trustManager)
        builder.hostnameVerifier { _, _ -> true }
    }
}
