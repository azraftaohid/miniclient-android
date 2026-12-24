package me.azraftaohid.miniclient.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.ThemeMode

/** @property startServerId the server to open when the app starts, or null to show the server list (`R-3`) */
data class AppState(val theme: ThemeMode, val startServerId: String?)

/** What the app needs around its screens. */
class AppViewModel(settings: SettingsStore, servers: ServerStore) : ViewModel() {
    /** Null until the files have been read. Keeping it here avoids an empty frame after a rotation. */
    val state: StateFlow<AppState?> = flow {
        // Decided only once. Later changes count for the next start.
        val startServerId = startServerId(settings.settings.first(), servers.servers.first())
        emitAll(settings.settings.map { AppState(it.theme, startServerId) })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun startServerId(settings: Settings, servers: List<ServerProfile>): String? = when (settings.startup) {
        StartupBehavior.LAST_OPENED -> servers.filter { it.lastConnectedAt != null }.maxByOrNull { it.lastConnectedAt ?: 0 }
        StartupBehavior.SPECIFIC_SERVER -> servers.find { it.id == settings.startupServerId }
        StartupBehavior.SERVERS_TAB -> null
    }?.id
}
