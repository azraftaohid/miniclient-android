package me.azraftaohid.miniclient.ui.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.PasswordStore
import me.azraftaohid.miniclient.servers.ServerConnector
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore

/**
 * A placeholder until S-10.
 *
 * @property server null if no server is open, or it was deleted
 * @property result what the server's address leads to, or null while it is being checked
 */
data class BrowseState(val server: ServerProfile?, val result: ConnectionResult?)

class BrowseViewModel(
    serverId: String?,
    servers: ServerStore,
    passwords: PasswordStore,
    connector: ServerConnector,
) : ViewModel() {
    // Asks again instead of taking over the first answer, so that it also works after Android restarts the app.
    private val result = flow {
        emit(null)
        val server = serverId?.let { servers.find(it) } ?: return@flow
        emit(connector.reconnect(server, passwords.find(server.id).orEmpty()))
    }

    /** Null until the servers have been read. */
    val state: StateFlow<BrowseState?> =
        combine(servers.servers, result) { all, result -> BrowseState(all.find { it.id == serverId }, result) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
