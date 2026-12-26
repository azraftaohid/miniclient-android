package me.azraftaohid.miniclient.ui.viewer

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.Limits
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.SegmentedPillRow
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.rememberBrowser
import me.azraftaohid.miniclient.ui.common.rememberDownloadNotice
import me.azraftaohid.miniclient.ui.editor.EditorLaunchDialogs
import me.azraftaohid.miniclient.ui.markdown.MarkdownView

/** What the viewer, and links in a document, can open. The editor belongs to a draft ID. */
internal class ViewerNavigation(
    val openFile: (RemotePath) -> Unit,
    val openFolder: (RemotePath) -> Unit,
    val openEditor: (String) -> Unit,
)

/**
 * Shows one file.
 */
@Composable
internal fun ViewerScreen(
    viewModel: ViewerViewModel,
    onBack: () -> Unit,
    navigation: ViewerNavigation,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.find != null, onBack = viewModel::closeFind)
    UseLink(state.link, viewModel::finishLink)
    val sayDownloading = rememberDownloadNotice()
    val download = {
        viewModel.download()
        sayDownloading()
    }
    // Not while another screen covers this one, because a save can change the file more than once.
    LaunchedEffect(state.isOutdated) { if (state.isOutdated) viewModel.load() }
    EditorLaunchDialogs(viewModel.editor, navigation.openEditor)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { ViewerTopBar(state, viewModel, onBack, download) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            if (state.isClosed) {
                EmptyState("Server deleted", "This file was on a server that you have deleted.")
            } else {
                Content(state, viewModel, navigation, download)
            }
            state.failure?.let {
                // The folder screen can update the address and ask for a password.
                ServerErrorCard(
                    it.error, it.address, onUpdate = null,
                    Modifier.verticalScroll(rememberScrollState()).padding(16.dp), onRetry = viewModel::load,
                )
            }
            val progress = state.progress
            if (progress != null) {
                PreviewProgressView(progress, viewModel::cancelPreview)
            } else if (state.isLoading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("viewer_loading"))
            }
        }
    }
}

@Composable
private fun Content(
    state: ViewerState,
    viewModel: ViewerViewModel,
    navigation: ViewerNavigation,
    onDownload: () -> Unit,
) {
    when (val content = state.content) {
        null -> Unit
        is TextContent -> if (content.markdown == null) {
            Source(state, content, viewModel)
        } else {
            MarkdownTabs(state, content, content.markdown, viewModel, navigation)
        }
        is ImageContent ->
            ZoomableImage(remember(content) { content.image.asImageBitmap() }, state.name, background = Color.Black)
        is PdfContent -> PdfView(content.pages)
        is MediaContent -> key(content) { MediaView(content.player, state.name, content.mimeType) }
        is OtherContent -> OtherFileCard(
            state.name, content, isOpening = state.link != null, viewModel::acceptOffer,
            onOpenInBrowser = { viewModel.requestLink(LinkTarget.BROWSER) }, onDownload,
        )
    }
}

@Composable
private fun Source(state: ViewerState, content: TextContent, viewModel: ViewerViewModel) {
    state.wordWrap?.let { TextFileView(content, it, state.lineNumbers, state.find, viewModel) }
}

@Composable
private fun MarkdownTabs(
    state: ViewerState,
    content: TextContent,
    markdown: MarkdownContent,
    viewModel: ViewerViewModel,
    navigation: ViewerNavigation,
) {
    Column(Modifier.fillMaxSize()) {
        SegmentedPillRow(
            options = MarkdownTab.entries.map { tab ->
                tab.name.lowercase() to if (tab == MarkdownTab.RENDERED) "Rendered" else "Source"
            },
            selectedIndex = state.tab.ordinal,
            onSelect = { index -> viewModel.selectTab(MarkdownTab.entries[index]) },
            tagPrefix = "viewer_tab",
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
        )
        when {
            state.tab == MarkdownTab.SOURCE -> Source(state, content, viewModel)
            markdown.isTooLarge -> EmptyState(
                "Too large to render",
                "Documents of more than ${FileTypes.formatBytes(Limits.RENDER_MARKDOWN)} are shown only as source.",
                Modifier.testTag("markdown_too_large"),
            )
            else -> MarkdownView(
                content.rows.text, markdown.source, navigation.openFile, navigation.openFolder, Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ViewerTopBar(state: ViewerState, viewModel: ViewerViewModel, onBack: () -> Unit, onDownload: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    TopAppBar(
        windowInsets = WindowInsets(0, 0, 0, 0),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = colors.background,
            scrolledContainerColor = colors.background,
        ),
        title = {
            Text(
                state.name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            IconButton(onBack, Modifier.testTag("viewer_back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        },
        actions = {
            if (state.isTextShown) {
                IconButton(viewModel::openFind, Modifier.testTag("viewer_find")) {
                    if (state.find != null) {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = CircleShape,
                            color = colors.primaryContainer,
                            contentColor = colors.primary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Filled.Search,
                                    contentDescription = "Find in this file",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    } else {
                        Icon(Icons.Filled.Search, contentDescription = "Find in this file")
                    }
                }
                IconToggleButton(
                    checked = state.wordWrap == true,
                    onCheckedChange = { viewModel.toggleWordWrap() },
                    modifier = Modifier.testTag("viewer_wrap"),
                ) {
                    if (state.wordWrap == true) {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = CircleShape,
                            color = colors.primaryContainer,
                            contentColor = colors.primary,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.AutoMirrored.Filled.WrapText,
                                    contentDescription = "Wrap long lines",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    } else {
                        Icon(Icons.AutoMirrored.Filled.WrapText, contentDescription = "Wrap long lines")
                    }
                }
            }
            if (state.canEdit) {
                IconButton(viewModel::edit, Modifier.testTag("viewer_edit")) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit")
                }
            }
            if (!state.isClosed) {
                // Without a name, the app does not know yet what the address leads to.
                IconButton(onDownload, Modifier.testTag("viewer_download"), enabled = state.name.isNotEmpty()) {
                    Icon(Icons.Filled.Download, contentDescription = "Download")
                }
                IconButton(
                    onClick = { viewModel.requestLink(LinkTarget.SHARE) },
                    modifier = Modifier.testTag("viewer_share"),
                    enabled = state.link == null,
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share link")
                }
            }
        },
    )
}

/** Opens Android's share sheet or the browser as soon as the link is known. */
@Composable
private fun UseLink(request: LinkRequest?, onFinish: () -> Unit) {
    val context = LocalContext.current
    val openInBrowser = rememberBrowser()
    LaunchedEffect(request) {
        if (request == null || request.isRunning) return@LaunchedEffect
        request.error?.let { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
        request.link?.let { if (request.target == LinkTarget.SHARE) context.shareText(it) else openInBrowser(it) }
        onFinish()
    }
}

private fun Context.shareText(text: String) {
    val message = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(message, "Share link"))
}
