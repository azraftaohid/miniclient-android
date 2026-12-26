package me.azraftaohid.miniclient.ui.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ViewerKind
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.groupPositionOf
import me.azraftaohid.miniclient.ui.common.rememberCopier
import me.azraftaohid.miniclient.ui.common.rememberDownloadNotice
import me.azraftaohid.miniclient.ui.editor.EditorLaunchDialogs
import me.azraftaohid.miniclient.ui.servers.ConnectionQuestion
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

/**
 * What the folder screen can open.
 *
 * @property openFolder shows a folder below the current one
 * @property openFile shows a file in the viewer
 * @property openEditor shows the editor for a draft ID
 * @property openAncestor returns to a folder above. `startPath` is where the server's saved address is.
 */
class BrowseNavigation(
    val openFolder: (RemotePath) -> Unit,
    val openFile: (RemotePath) -> Unit,
    val openEditor: (String) -> Unit,
    val openAncestor: (path: RemotePath, startPath: RemotePath?) -> Unit,
)

/** @param scrollToTop emits when the user taps the Browse tab while this folder is open */
@Composable
fun BrowseScreen(
    viewModel: BrowseViewModel,
    navigation: BrowseNavigation,
    scrollToTop: Flow<Unit>,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val openAncestor = { path: RemotePath -> navigation.openAncestor(path, state.startPath) }

    LaunchedEffect(scrollToTop) { scrollToTop.collect { listState.animateScrollToItem(0) } }
    StartAtTopOfNewOrder(state, listState)
    BackHandler(enabled = state.filter != null) { viewModel.toggleFilter() }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { BrowseTopBar(state, viewModel, openAncestor) },
        floatingActionButton = {
            (state.page as? RemotePage.Folder)?.takeIf { it.hasActions }?.let { FolderActions(it, viewModel) }
        },
    ) { padding ->
        if (state.isClosed) {
            EmptyState("No server open", "Choose one in the Servers tab.", Modifier.padding(padding))
        } else {
            Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                    state.path?.let { Breadcrumbs(it, openAncestor) }
                    state.filter?.let {
                        FilterBar(it, viewModel::setFilter, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                    Content(state, viewModel, listState, navigation)
                }
            }
        }
    }
    state.question?.let {
        ConnectionQuestion(it, viewModel::accept, viewModel::enterPassword, viewModel::dismissQuestion)
    }
    EditorLaunchDialogs(viewModel.editor, navigation.openEditor)
    ExistingNameDialog(viewModel.uploads)
    when (val action = state.action) {
        null -> Unit
        is FolderAction.NewFolder -> NewFolderDialog(action, viewModel::createFolder, viewModel::dismissAction)
        is FolderAction.Delete -> DeleteEntryDialog(action, viewModel::confirmDelete, viewModel::dismissAction)
    }
}

/** The list would otherwise stay at the same item, wherever that is after sorting or filtering. */
@Composable
private fun StartAtTopOfNewOrder(state: BrowseState, listState: LazyListState) {
    if (state.page == null) return
    val order = "${state.pageSorting?.field} ${state.pageSorting?.direction} ${state.sorting?.foldersFirst} " +
        state.filter.orEmpty().trim()
    // Saved, so that returning to the folder does not count as a new order.
    var lastOrder by rememberSaveable { mutableStateOf(order) }
    LaunchedEffect(order) {
        if (order != lastOrder) listState.requestScrollToItem(0)
        lastOrder = order
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Content(
    state: BrowseState,
    viewModel: BrowseViewModel,
    listState: LazyListState,
    navigation: BrowseNavigation,
) {
    val sayDownloading = rememberDownloadNotice()
    val downloadPage = {
        viewModel.downloadPage()
        sayDownloading()
    }
    PullToRefreshBox(state.isRefreshing, viewModel::refresh, Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            state.failure?.let {
                ServerErrorCard(
                    it.error, it.address, viewModel::updateToHttps,
                    // With a large font, the card can be higher than the screen.
                    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                    onRetry = viewModel::refresh,
                )
            }
            when (val page = state.page) {
                // The list is left out until there is something to show, because an empty one forgets its position.
                null -> Scrollable {}
                is RemotePage.Folder -> FolderList(
                    state, page, listState, navigation, viewModel::edit,
                    onDownload = {
                        viewModel.download(it)
                        sayDownloading()
                    },
                    viewModel::askToDelete,
                )
                is RemotePage.SingleFile -> Scrollable {
                    // The root stands for the saved address, if that leads to a file.
                    val open = { navigation.openFile(state.path ?: RemotePath.ROOT) }
                    SingleFileCard(page, onPreview = open, onDownload = downloadPage)
                }
                is RemotePage.Website -> Scrollable { WebsiteCard(page, onDownload = downloadPage) }
            }
        }
        if (state.isLoading && !state.isRefreshing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().testTag("browse_loading"),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
    }
}

/** Pulling to refresh works only on something that scrolls. */
@Composable
private fun Scrollable(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { content() }
}

@Composable
private fun FolderList(
    state: BrowseState,
    folder: RemotePage.Folder,
    listState: LazyListState,
    navigation: BrowseNavigation,
    onEdit: (RemoteEntry) -> Unit,
    onDownload: (RemoteEntry) -> Unit,
    onDelete: (RemoteEntry) -> Unit,
) {
    val copy = rememberCopier()
    val entries = remember(folder, state.filter, state.sorting) { state.visibleEntries() }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("browse_list"),
        contentPadding = PaddingValues(
            start = 16.dp, top = 8.dp, end = 16.dp,
            // Leaves room for the button, so that it does not hide the last item's menu.
            bottom = if (folder.hasActions) 88.dp else 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        val permissions = folder.permissions()
        if (permissions.isNotEmpty()) {
            item(contentType = "permissions") {
                Permissions(permissions, Modifier.padding(bottom = 12.dp))
            }
        }
        itemsIndexed(entries, key = { _, entry -> entry.name }, contentType = { _, _ -> "entry" }) { index, entry ->
            val path = folder.path.child(entry.name)
            EntryRow(
                entry = entry,
                position = groupPositionOf(index, entries.size),
                size = if (entry.isFolder) state.folderSizes[entry.name] else entry.size,
                onClick = { if (entry.isFolder) navigation.openFolder(path) else navigation.openFile(path) },
                onCopyLink = { copy("Link", entry.link) },
                onEdit = { onEdit(entry) }.takeIf { folder.canUpload && !entry.isFolder && isText(entry.name) },
                onDownload = { onDownload(entry) }.takeIf { !entry.isFolder },
                onDelete = { onDelete(entry) }.takeIf { entry.canDelete },
            )
        }
        if (entries.isEmpty()) {
            item(contentType = "empty") {
                Text(
                    if (folder.entries.isEmpty()) "This folder is empty." else "Nothing here matches \"${state.filter}\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp).testTag("browse_empty"),
                )
            }
        }
        state.readme?.let { readme ->
            // The key keeps the page while the filter changes the items above it (`VIEW-02`). No name has a slash.
            item(key = "readme:/${readme.path.encode()}", contentType = "readme") {
                Box(Modifier.padding(top = 12.dp)) {
                    ReadmeCard(readme, navigation.openFile, navigation.openFolder)
                }
            }
        }
    }
}

private fun isText(name: String) = FileTypes.viewerKind(name) in setOf(ViewerKind.TEXT, ViewerKind.MARKDOWN)

private data class FolderPermission(val label: String, val icon: ImageVector)

/** What the server allows in this folder. */
private fun RemotePage.Folder.permissions(): List<FolderPermission> = listOfNotNull(
    FolderPermission("Upload", Icons.Filled.UploadFile).takeIf { canUpload },
    FolderPermission("New folder", Icons.Filled.CreateNewFolder).takeIf { canCreateFolder },
    FolderPermission("Delete", Icons.Filled.DeleteOutline).takeIf { canDelete },
    FolderPermission("Archives", Icons.Filled.FolderZip).takeIf { archiveFormats.isNotEmpty() },
)

@Composable
private fun Permissions(permissions: List<FolderPermission>, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        permissions.forEach { permission ->
            Surface(
                shape = CircleShape,
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outline),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        permission.icon,
                        contentDescription = null,
                        tint = palette.fileIcon,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        permission.label,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface,
                    )
                }
            }
        }
    }
}
