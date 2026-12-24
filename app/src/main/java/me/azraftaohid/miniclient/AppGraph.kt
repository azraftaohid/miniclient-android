package me.azraftaohid.miniclient

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import me.azraftaohid.miniclient.editing.DocumentSaver
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.SettingsStore

/** Creates the objects that outlive a screen, and passes them to constructors. [MiniClientApp] holds the only one. */
class AppGraph(context: Context) {
    val settings = SettingsStore(context.filesDir, context.noBackupFilesDir)
    val servers = ServerStore(context.filesDir, context.noBackupFilesDir)
    val passwords = PasswordStore(context.noBackupFilesDir)
    val httpClients = HttpClients()
    val connector = ServerConnector(httpClients)
    private val previewRoot = context.cacheDir.resolve(MiniClientApp.PREVIEW_FOLDER)
    val previews = PreviewFolder(previewRoot)
    val drafts = DraftStore(context.noBackupFilesDir)
    val serverRemover = ServerRemover(servers, passwords, settings, httpClients, drafts, previewRoot)
    val serverSaver = ServerSaver(servers, passwords, serverRemover::forgetClient)
    val files = RemoteFiles(servers, passwords, httpClients)

    /** Never cancelled, so that a save goes on when its screen is closed (`EDIT-08`). */
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val documentSaver = DocumentSaver(drafts, files, work)
}
