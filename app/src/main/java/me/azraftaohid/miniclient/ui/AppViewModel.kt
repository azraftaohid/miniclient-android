package me.azraftaohid.miniclient.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import me.azraftaohid.miniclient.storage.SettingsStore
import me.azraftaohid.miniclient.storage.ThemeMode

/** What the app needs around its screens. */
class AppViewModel(settings: SettingsStore) : ViewModel() {
    /** Null until the settings have been read. Keeping it here avoids an empty frame after a rotation. */
    val theme: StateFlow<ThemeMode?> =
        settings.settings.map { it.theme }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
