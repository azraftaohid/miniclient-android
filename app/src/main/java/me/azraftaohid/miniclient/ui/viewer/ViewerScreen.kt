package me.azraftaohid.miniclient.ui.viewer

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.ServerErrorCard

/** Shows one file. */
@Composable
fun ViewerScreen(viewModel: ViewerViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.find != null, onBack = viewModel::closeFind)
    ShareLink(state.sharing, viewModel::finishSharing)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { ViewerTopBar(state, viewModel, onBack) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val content = state.content
            val wordWrap = state.wordWrap
            if (state.isClosed) {
                EmptyState("Server deleted", "This file was on a server that you have deleted.")
            } else if (content != null && wordWrap != null) {
                TextFileView(content, wordWrap, state.lineNumbers, state.find, viewModel)
            }
            state.failure?.let {
                // The folder screen can update the address and ask for a password.
                ServerErrorCard(
                    it.error, it.address, onUpdate = null, Modifier.padding(16.dp),
                    onRetry = viewModel::load.takeUnless { _ -> it.error.isAboutContent },
                )
            }
            if (state.isLoading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("viewer_loading"))
        }
    }
}

/** Reading the same file again would not help. */
private val ServerError.isAboutContent: Boolean
    get() = this is ServerError.TooLarge || this == ServerError.NotText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerTopBar(state: ViewerState, viewModel: ViewerViewModel, onBack: () -> Unit) {
    TopAppBar(
        windowInsets = WindowInsets(0, 0, 0, 0),
        title = { Text(state.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onBack, Modifier.testTag("viewer_back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        },
        actions = {
            if (state.content != null) {
                IconButton(viewModel::openFind, Modifier.testTag("viewer_find")) {
                    Icon(Icons.Filled.Search, contentDescription = "Find in this file")
                }
                IconToggleButton(
                    checked = state.wordWrap == true,
                    onCheckedChange = { viewModel.toggleWordWrap() },
                    modifier = Modifier.testTag("viewer_wrap"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.WrapText, contentDescription = "Wrap long lines")
                }
            }
            if (!state.isClosed) {
                IconButton(viewModel::share, Modifier.testTag("viewer_share"), enabled = state.sharing == null) {
                    Icon(Icons.Filled.Share, contentDescription = "Share link")
                }
            }
        },
    )
}

/** Opens Android's share sheet as soon as the link is known. */
@Composable
private fun ShareLink(sharing: Sharing?, onFinish: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(sharing) {
        when (sharing) {
            null, Sharing.Searching -> return@LaunchedEffect
            is Sharing.Ready -> context.shareText(sharing.link)
            is Sharing.Failed -> Toast.makeText(context, sharing.error.message, Toast.LENGTH_LONG).show()
        }
        onFinish()
    }
}

private fun Context.shareText(text: String) {
    val message = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(message, "Share link"))
}
