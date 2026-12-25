package me.azraftaohid.miniclient.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** @param open opens a file in the assets */
internal class LicensesViewModel(open: (path: String) -> InputStream) : ViewModel() {
    /** Null until all files have been read. */
    val sections: StateFlow<List<LicenseSection>?> = flow { emit(readLicenses(open)) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
