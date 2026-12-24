package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.TabScreen

/** A placeholder until S-10. */
@Composable
fun BrowseScreen(modifier: Modifier = Modifier) {
    TabScreen("Browse", modifier) { padding ->
        EmptyState("No server open", "Browsing folders is not possible in this version yet.", Modifier.padding(padding))
    }
}
