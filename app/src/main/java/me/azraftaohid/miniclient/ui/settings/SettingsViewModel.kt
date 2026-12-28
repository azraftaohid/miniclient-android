package me.azraftaohid.miniclient.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.servers.ServerStore
import me.azraftaohid.miniclient.servers.TrustedCertificateStore
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.Settings
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.ThemeMode

data class SettingsState(
    val settings: Settings,
    val servers: List<ServerProfile>,
    val trustedCertificateCount: Int = 0,
)

class SettingsViewModel(
    private val store: SettingsStore,
    private val servers: ServerStore,
    private val certificates: TrustedCertificateStore,
) : ViewModel() {
    /** Null until all files have been read. */
    val state: StateFlow<SettingsState?> = combine(
        store.settings,
        servers.servers,
        certificates.certificates,
    ) { settings, savedServers, trusted ->
        SettingsState(settings, savedServers, trusted.size)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val currentProblem = MutableStateFlow<ServerError?>(null)

    /** Why the last choice was not saved, until the screen has said so. */
    val problem: StateFlow<ServerError?> = currentProblem.asStateFlow()

    fun onProblemShown() = currentProblem.update { null }

    fun setTheme(theme: ThemeMode) = update { it.copy(theme = theme) }

    /** Opening a specific server starts with the first one, so that the choice has an effect right away. */
    fun setStartup(startup: StartupBehavior) = save {
        val saved = servers.servers.first()
        store.update { old ->
            val needsServer = startup == StartupBehavior.SPECIFIC_SERVER && saved.none { it.id == old.startupServerId }
            old.copy(startup = startup, startupServerId = if (needsServer) saved.firstOrNull()?.id else old.startupServerId)
        }
    }

    fun setStartupServer(id: String) = update { it.copy(startupServerId = id) }

    fun setSorting(change: (Sorting) -> Sorting) = update { it.copy(sorting = change(it.sorting)) }

    fun setHideDotfiles(isOn: Boolean) = update { it.copy(hideDotfiles = isOn) }

    fun setBrowseDensity(density: BrowseDensity) = update { it.copy(browseDensity = density) }

    fun setWordWrap(isOn: Boolean) = update { it.copy(wordWrap = isOn) }

    fun setLineNumbers(isOn: Boolean) = update { it.copy(lineNumbers = isOn) }

    fun setTrustUserCertificates(isOn: Boolean) = update { it.copy(trustUserCertificates = isOn) }

    private fun update(change: (Settings) -> Settings) = save { store.update(change) }

    private fun save(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: ServerException) {
                currentProblem.value = e.error
            }
        }
    }
}
