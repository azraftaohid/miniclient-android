package me.azraftaohid.miniclient

import android.content.Context
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.protocol.MiniserveApi
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo
import me.azraftaohid.miniclient.storage.SettingsStore

/** Creates the objects that outlive a screen, and passes them to constructors. [MiniClientApp] holds the only one. */
class AppGraph(context: Context) {
    val settings = SettingsStore(context.filesDir, context.noBackupFilesDir)
    val servers = ServerStore(context.filesDir, context.noBackupFilesDir)
    val passwords = PasswordStore(context.noBackupFilesDir)
    val httpClients = HttpClients()
    val connector = ServerConnector(httpClients)
    val serverRemover = ServerRemover(
        servers, passwords, settings, httpClients, context.cacheDir.resolve(MiniClientApp.PREVIEW_FOLDER),
    )

    /** Talks to a saved server, with its password and approved certificate. */
    suspend fun apiFor(server: ServerProfile): MiniserveApi = MiniserveApi(httpClients, passwords.accessTo(server))
}
