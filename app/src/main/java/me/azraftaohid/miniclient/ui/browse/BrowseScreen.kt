package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.servers.ConnectionResult
import me.azraftaohid.miniclient.servers.ServerContent
import me.azraftaohid.miniclient.servers.VerifiedServer
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.TabScreen

/** A placeholder until S-10. It only says which server is open, and what was found there. */
@Composable
fun BrowseScreen(viewModel: BrowseViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    TabScreen("Browse", modifier) { padding ->
        val current = state ?: return@TabScreen
        val server = current.server
        if (server == null) {
            EmptyState("No server open", "Choose one in the Servers tab.", Modifier.padding(padding))
        } else {
            EmptyState(server.name, current.result.describe(), Modifier.padding(padding))
        }
    }
}

private fun ConnectionResult?.describe(): String = when (this) {
    null -> "Connecting…"
    is VerifiedServer -> when (val content = content) {
        is ServerContent.Folder -> "Connected. Found a folder: ${content.title}"
        is ServerContent.SingleFile -> "Connected. Found a single file: ${content.name ?: "without a name"}"
        ServerContent.Website -> "Connected. Found a website."
    }
    is ConnectionResult.Failed -> error.message
    is ConnectionResult.ApproveCertificate, is ConnectionResult.ConfirmPublicHttp, is ConnectionResult.EnterPassword ->
        "The server has a question. Open it from the Servers tab."
}
