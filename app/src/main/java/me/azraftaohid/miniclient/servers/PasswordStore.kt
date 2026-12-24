package me.azraftaohid.miniclient.servers

import java.io.File
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import me.azraftaohid.miniclient.protocol.ServerAccess
import me.azraftaohid.miniclient.storage.JsonStore
import me.azraftaohid.miniclient.storage.SecretBox

/** The encrypted passwords by server ID. They are never part of a backup (`INV-1`, `INV-9`). */
class PasswordStore(
    noBackupFiles: File,
    private val box: SecretBox = SecretBox.withKeystoreKey(KEY_ALIAS),
    scope: CoroutineScope = JsonStore.defaultScope(),
) {
    private val store = JsonStore(
        file = noBackupFiles.resolve(PATH),
        noBackupFiles = noBackupFiles,
        serializer = MapSerializer(String.serializer(), String.serializer()),
        default = emptyMap(),
        scope = scope,
    )

    /** Returns null if there is no password, or it cannot be decrypted. Then the user has to enter it again. */
    suspend fun find(serverId: String): String? = withContext(Dispatchers.IO) {
        val stored = store.data.first()[serverId] ?: return@withContext null
        val encrypted = try {
            Base64.getDecoder().decode(stored)
        } catch (_: IllegalArgumentException) {
            return@withContext null
        }
        // Bound to the ID, so that a changed file cannot send one server's password to another.
        box.decrypt(encrypted, purpose = serverId)
    }

    suspend fun save(serverId: String, password: String) {
        val encrypted = withContext(Dispatchers.IO) { box.encrypt(password, purpose = serverId) }
        store.update { it + (serverId to Base64.getEncoder().encodeToString(encrypted)) }
    }

    suspend fun delete(serverId: String) {
        store.update { it - serverId }
    }

    companion object {
        /** Below the app's `noBackupFilesDir`. */
        const val PATH = "passwords.json"

        const val KEY_ALIAS = "passwords"
    }
}

/** Everything needed to talk to [server], with its password. */
suspend fun PasswordStore.accessTo(server: ServerProfile): ServerAccess = ServerAccess(
    address = server.address,
    user = server.user,
    password = find(server.id).orEmpty(),
    approvedCertificate = server.approvedCertificate,
)
