package me.azraftaohid.miniclient

import android.app.Application

/** Owns the [AppGraph], so that it lives as long as the process and not only as long as a screen (`VIEW-05`). */
class MiniClientApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        // Left over if the app was killed while it showed a preview (Blueprint section 3.4).
        cacheDir.resolve(PREVIEW_FOLDER).deleteRecursively()
        graph = AppGraph(this)
    }

    companion object {
        /** Below the app's `cacheDir`. Holds files that are only being viewed, in one folder per server ID. */
        const val PREVIEW_FOLDER = "preview"
    }
}
