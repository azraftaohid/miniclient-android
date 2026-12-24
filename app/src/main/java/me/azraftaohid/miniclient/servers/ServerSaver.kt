package me.azraftaohid.miniclient.servers

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.core.ServerAddress

/**
 * Saves servers that passed every check of [ServerConnector].
 *
 * @param forgetClient called before the address, password or certificate of a server changes
 */
class ServerSaver(
    private val servers: ServerStore,
    private val passwords: PasswordStore,
    private val forgetClient: suspend (ServerProfile) -> Unit,
) {
    /**
     * Always finishes, because a half-saved server could send its password to the wrong address.
     *
     * @param serverId the server to update, or null to add a new one
     * @param newName null keeps the name. A server without a name is called by its address.
     * @return the server's ID, or null if it was deleted in the meantime
     */
    suspend fun save(serverId: String?, verified: VerifiedServer, newName: String? = null): String? =
        withContext(NonCancellable) {
            val now = System.currentTimeMillis()
            val old = serverId?.let { servers.find(it) ?: return@withContext null }
            val server = ServerProfile(
                id = old?.id ?: ServerProfile.newId(),
                name = (newName ?: old?.name).orEmpty().ifEmpty { verified.address.displayName },
                address = verified.address,
                user = verified.user,
                approvedCertificate = verified.approvedCertificate,
                createdAt = old?.createdAt ?: now,
                lastConnectedAt = now,
            )
            val hasNewPassword = verified.password != old?.let { passwords.find(it.id) }.orEmpty()
            if (old != null) {
                forgetClient(old)
                // First, so that no address is ever saved together with the password of another one.
                if (hasNewPassword) passwords.delete(old.id)
            }
            servers.save(server)
            if (hasNewPassword && verified.password.isNotEmpty()) passwords.save(server.id, verified.password)
            server.id
        }
}

/** What a server without a name is called. */
val ServerAddress.displayName: String get() = url.substringAfter("://").removeSuffix("/")
