package me.azraftaohid.miniclient

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.editing.DraftStore
import me.azraftaohid.miniclient.protocol.HttpClients
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerBelongings
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.accessTo
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.transfers.TransferEngine

/**
 * Deletes everything that is stored for a server (`INV-8`). Files that were downloaded completely stay on the phone.
 *
 * @param previews the folder for previews. Those of a server are in a subfolder with its ID.
 * @param damaged the folder for copies of files that could not be read. They can hold something of any server.
 */
class ServerRemover(
    private val servers: ServerStore,
    private val passwords: PasswordStore,
    private val settings: SettingsStore,
    private val clients: HttpClients,
    private val drafts: DraftStore,
    private val transfers: TransferEngine,
    private val previews: File,
    private val damaged: File,
) {
    /** The unfinished work that [remove] would delete in addition to the server itself. */
    suspend fun belongingsOf(serverId: String): ServerBelongings = ServerBelongings(
        drafts = drafts.listFor(serverId).count { it.hasWork },
        transfers = transfers.countUnfinished(serverId),
    )

    /** Forgets the client of a server, with its password and approved certificate. Call this before changing them. */
    suspend fun forgetClient(server: ServerProfile) = clients.evict(passwords.accessTo(server))

    /** Finishes even if the caller is cancelled. */
    suspend fun remove(serverId: String) = withContext(NonCancellable) {
        val server = servers.find(serverId) ?: return@withContext
        val access = passwords.accessTo(server)
        // A save that is still running cannot bring its draft back.
        drafts.deleteForServer(serverId)
        transfers.deleteForServer(serverId)
        withContext(Dispatchers.IO) { previews.resolve(serverId).deleteRecursively() }
        settings.update { if (it.startupServerId == serverId) it.copy(startupServerId = null) else it }
        passwords.delete(serverId)
        // Nobody can tell which servers they are about, so all of them go.
        withContext(Dispatchers.IO) { damaged.deleteRecursively() }
        // After everything on the disk, so that the user can delete the server again if the app is killed before this.
        servers.delete(serverId)
        // Last, because until now a running save could have created the client again. The transfers have ended.
        clients.evict(access)
    }
}
