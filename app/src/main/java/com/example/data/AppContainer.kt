package com.example.data

import android.content.Context
import coil.ImageLoader
import com.example.data.local.AppDatabase
import com.example.data.local.ServerRepository
import com.example.data.local.SettingsRepository
import com.example.data.model.EndpointConnection
import com.example.data.network.MiniserveClient
import com.example.data.network.OkHttpClientFactory

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    private val database: AppDatabase = AppDatabase.getInstance(appContext)
    val serverRepository: ServerRepository = ServerRepository(database.serverProfileDao())
    val settingsRepository: SettingsRepository = SettingsRepository(appContext)
    val miniserveClient: MiniserveClient = MiniserveClient()

    @Volatile
    var activeEndpointForImages: EndpointConnection? = null

    val imageLoader: ImageLoader = OkHttpClientFactory.createSharedImageLoader(appContext) {
        activeEndpointForImages
    }

    fun updateActiveEndpoint(endpoint: EndpointConnection?) {
        val previous = activeEndpointForImages
        activeEndpointForImages = endpoint
        if (previous?.baseUrl != endpoint?.baseUrl ||
            previous?.username != endpoint?.username ||
            previous?.password != endpoint?.password
        ) {
            OkHttpClientFactory.clearImageCaches(imageLoader)
        }
    }

    fun onProfilesMutated() {
        OkHttpClientFactory.evictAll()
        OkHttpClientFactory.clearImageCaches(imageLoader)
    }
}
