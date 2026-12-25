package me.azraftaohid.miniclient

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.editing.DocumentSaver
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.DownloadsFolder
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.transfers.TransferEngine
import me.azraftaohid.miniclient.transfers.TransferQueue
import me.azraftaohid.miniclient.transfers.TransferRecoveryJob
import me.azraftaohid.miniclient.transfers.UploadSources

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
    val files = RemoteFiles(servers, passwords, httpClients)
    val players = MediaPlayers(context, files)

    /** Never cancelled, so that a save or transfer goes on when its screen is closed (`EDIT-08`). */
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val documentSaver = DocumentSaver(drafts, files, work)
    val uploadSources = UploadSources(context.contentResolver)
    val transfers = TransferEngine(
        TransferQueue(context.noBackupFilesDir), files, DownloadsFolder(context.contentResolver), uploadSources, work,
    )
    val serverRemover = ServerRemover(
        servers, passwords, settings, httpClients, drafts, transfers, previewRoot,
        damaged = context.noBackupFilesDir.resolve(JsonStore.DAMAGED_FOLDER),
    )
    val serverSaver = ServerSaver(servers, passwords, serverRemover::forgetClient)

    init {
        // Also called when a VPN connects, and once right away if the phone is online.
        val onNetwork = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                work.launch { transfers.networkAvailable() }
            }
        }
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(onNetwork)
        // From the first moment, because nobody can tell when Android will kill the app.
        work.launch { transfers.needsRecovery.collect { TransferRecoveryJob.setScheduled(context, it) } }
    }
}
