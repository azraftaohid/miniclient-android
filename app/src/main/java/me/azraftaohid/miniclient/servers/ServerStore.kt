package me.azraftaohid.miniclient.servers

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.builtins.ListSerializer
import me.azraftaohid.miniclient.storage.JsonStore

/** The saved servers, in the order in which they were added. They are part of backups (`INV-9`). */
class ServerStore(files: File, noBackupFiles: File, scope: CoroutineScope = JsonStore.defaultScope()) {
    private val store = JsonStore(
        file = files.resolve(PATH),
        noBackupFiles = noBackupFiles,
        serializer = ListSerializer(ServerProfile.serializer()),
        default = emptyList(),
        scope = scope,
    )

    val servers: Flow<List<ServerProfile>> = store.data

    suspend fun find(id: String): ServerProfile? = servers.first().find { it.id == id }

    /** Adds the server, or replaces the one with the same ID. The address plays no role (`VIEW-10`). */
    suspend fun save(server: ServerProfile) {
        store.update { servers ->
            if (servers.any { it.id == server.id }) {
                servers.map { if (it.id == server.id) server else it }
            } else {
                servers + server
            }
        }
    }

    /** Does nothing if the server was deleted in the meantime. */
    suspend fun markConnected(id: String, time: Long = System.currentTimeMillis()) {
        try {
            store.update { servers -> servers.map { if (it.id == id) it.copy(lastConnectedAt = time) else it } }
        } catch (_: IOException) {
            // For example, the phone is full. Then only another server opens at the next start.
        }
    }

    suspend fun delete(id: String) {
        store.update { servers -> servers.filter { it.id != id } }
    }

    companion object {
        /** Below the app's `filesDir`. The backup rules name it. */
        const val PATH = "datastore/servers.json"
    }
}
