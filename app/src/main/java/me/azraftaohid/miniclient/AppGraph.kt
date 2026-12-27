package me.azraftaohid.miniclient

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.security.KeyChain
import androidx.core.content.ContextCompat
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.cert.X509Certificate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.editing.DocumentSaver
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.files.PreviewFolder
import me.azraftaohid.miniclient.files.RemoteFiles
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerSaver
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.TrustedCertificate
import me.azraftaohid.miniclient.servers.TrustedCertificateStore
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
    val trustedCertificates = TrustedCertificateStore(context.noBackupFilesDir)
    private val trustStoreRefreshes = MutableStateFlow(0L)
    val httpClients = HttpClients(initialAdditionalAuthorities = ::loadInitialAdditionalAuthorities)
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
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == KeyChain.ACTION_TRUST_STORE_CHANGED) {
                        trustStoreRefreshes.update { it + 1 }
                    }
                }
            },
            IntentFilter(KeyChain.ACTION_TRUST_STORE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        work.launch {
            combine(
                settings.settings.map { it.trustUserCertificates }.distinctUntilChanged(),
                trustedCertificates.certificates,
                trustStoreRefreshes,
            ) { trustUser, imported, _ -> trustUser to imported }
                .collect { (trustUser, imported) ->
                    val authorities = withContext(Dispatchers.IO) {
                        effectiveAdditionalAuthorities(trustUser, imported)
                    }
                    httpClients.updateAdditionalAuthorities(authorities)
                }
        }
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

    private fun loadInitialAdditionalAuthorities(): List<X509Certificate> = runBlocking(Dispatchers.IO) {
        effectiveAdditionalAuthorities(
            trustUserCertificates = settings.settings.first().trustUserCertificates,
            imported = trustedCertificates.certificates.first(),
        )
    }

    private fun effectiveAdditionalAuthorities(
        trustUserCertificates: Boolean,
        imported: List<TrustedCertificate>,
    ): List<X509Certificate> = buildList {
        imported.forEach { add(it.certificate.certificate) }
        if (trustUserCertificates) addAll(loadAndroidUserCertificates())
    }
}

/**
 * Reads CA certificates installed in Android's User CA store (`user:` aliases in `AndroidCAStore`).
 * Read-only; requires no permissions and no screen lock.
 */
internal fun loadAndroidUserCertificates(): List<X509Certificate> = try {
    val store = KeyStore.getInstance("AndroidCAStore")
    store.load(null, null)
    buildList {
        val aliases = store.aliases()
        while (aliases.hasMoreElements()) {
            val alias = aliases.nextElement()
            if (alias.startsWith("user:")) {
                (store.getCertificate(alias) as? X509Certificate)?.let(::add)
            }
        }
    }
} catch (_: GeneralSecurityException) {
    emptyList()
} catch (_: IOException) {
    emptyList()
}
