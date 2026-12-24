package me.azraftaohid.miniclient.ui.transfers

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.TabScreen

/** A placeholder until S-25. */
@Composable
fun TransfersScreen(modifier: Modifier = Modifier) {
    TabScreen("Transfers", modifier) { padding ->
        EmptyState("No transfers", "Uploads and downloads are not possible in this version yet.", Modifier.padding(padding))
    }
}
