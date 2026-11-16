package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.data.model.ArchiveType
import com.example.data.model.DirectoryListing
import com.example.data.model.EndpointConnection
import com.example.data.model.MiniserveEntry
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import com.example.data.model.ViewerKind
import com.example.data.network.OkHttpClientFactory
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalIsDarkTheme
import com.example.ui.viewmodel.BrowserUiState
import com.example.util.FileTypeUtils
import kotlinx.coroutines.flow.distinctUntilChanged
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.ByteArrayInputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    state: BrowserUiState,
    endpoint: EndpointConnection?,
    onNavigateToUrl: (String) -> Unit,
    onNavigateUp: () -> Boolean,
    onRefresh: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onClearSearch: () -> Unit,
    onSortChange: (SortMethod, SortOrder) -> Unit,
    onToggleDirsFirst: () -> Unit,
    onOpenEntryViewer: (MiniserveEntry) -> Unit,
    onOpenEntryEditor: (MiniserveEntry) -> Unit,
    onCreateNewTextFile: (uploadAction: String) -> Unit,
    onDownloadEntry: (MiniserveEntry) -> Unit,
    onDownloadArchive: (ArchiveType) -> Unit,
    onUploadUris: (List<Uri>) -> Unit,
    onCreateDirectory: (String) -> Unit,
    onDeleteEntry: (MiniserveEntry) -> Unit,
    onSubmitAuth: (username: String, password: String) -> Unit,
    onDismissAuth: () -> Unit,
    onGoToConnect: () -> Unit,
    onSaveScrollPosition: (url: String?, index: Int, offset: Int) -> Unit = { _, _, _ -> },
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val listing = state.listing
    val listState = rememberLazyListState()
    var lastHandledScrollId by rememberSaveable { mutableLongStateOf(0L) }

    LaunchedEffect(state.scrollCommand?.id, listing?.currentUrl) {
        val cmd = state.scrollCommand
        if (cmd != null &&
            cmd.id != lastHandledScrollId &&
            listing != null &&
            listing.currentUrl.trimEnd('/') == cmd.targetUrl.trimEnd('/')
        ) {
            listState.scrollToItem(cmd.index, cmd.offset)
            lastHandledScrollId = cmd.id
        }
    }

    LaunchedEffect(listing?.currentUrl, lastHandledScrollId, state.scrollCommand?.id, state.isLoading) {
        val currentUrl = listing?.currentUrl ?: return@LaunchedEffect
        val cmdId = state.scrollCommand?.id ?: 0L
        if (!state.isLoading && (cmdId == 0L || lastHandledScrollId == cmdId)) {
            snapshotFlow {
                listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
            }
                .distinctUntilChanged()
                .collect { (idx, off) ->
                    onSaveScrollPosition(currentUrl, idx, off)
                }
        }
    }

    val navigateWithSavedScroll: (String) -> Unit = { targetUrl ->
        onSaveScrollPosition(
            listing?.currentUrl,
            listState.firstVisibleItemIndex,
            listState.firstVisibleItemScrollOffset
        )
        onNavigateToUrl(targetUrl)
    }

    val navigateUpWithSavedScroll: () -> Boolean = {
        onSaveScrollPosition(
            listing?.currentUrl,
            listState.firstVisibleItemIndex,
            listState.firstVisibleItemScrollOffset
        )
        onNavigateUp()
    }

    var showSearchBar by rememberSaveable { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showActionsSheet by remember { mutableStateOf(false) }
    var showMkdirDialog by remember { mutableStateOf(false) }
    var mkdirInput by remember { mutableStateOf("") }
    var pendingDeleteEntry by remember { mutableStateOf<MiniserveEntry?>(null) }

    val multipleDocsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onUploadUris(uris)
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) onUploadUris(uris)
    }

    if (listing != null && !listing.isRoot) {
        BackHandler {
            navigateUpWithSavedScroll()
        }
    }

    if (endpoint == null && listing == null) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .padding(24.dp)
                    .widthIn(max = 420.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(56.dp)
                )
                Text(
                    text = "No Active Server",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "Connect to a miniserve endpoint from the Connect tab to browse directories, view files, upload, and edit.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = onGoToConnect,
                    modifier = Modifier.testTag("empty_browser_connect_button")
                ) {
                    Text("Choose Endpoint")
                }
            }
        }
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = endpoint?.name ?: listing?.pageTitle ?: "miniserve",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = listing?.relativePath ?: "/",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    if (listing != null && !listing.isRoot) {
                        IconButton(
                            onClick = { navigateUpWithSavedScroll() },
                            modifier = Modifier.testTag("browser_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Up one directory"
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSearchBar = !showSearchBar },
                        modifier = Modifier.testTag("browser_search_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = "Search directory"
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { showSortMenu = true },
                            modifier = Modifier.testTag("browser_sort_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Sort,
                                contentDescription = "Sort options"
                            )
                        }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            SortMethod.entries.forEach { method ->
                                val selected = state.sortMethod == method
                                DropdownMenuItem(
                                    text = {
                                        val suffix = if (selected) " (${state.sortOrder.label})" else ""
                                        Text("${method.label}$suffix")
                                    },
                                    onClick = {
                                        showSortMenu = false
                                        val nextOrder = if (selected) {
                                            if (state.sortOrder == SortOrder.ASC) SortOrder.DESC else SortOrder.ASC
                                        } else {
                                            SortOrder.ASC
                                        }
                                        onSortChange(method, nextOrder)
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(if (state.dirsFirst) "✓ Folders First" else "Folders First")
                                },
                                onClick = {
                                    showSortMenu = false
                                    onToggleDirsFirst()
                                }
                            )
                        }
                    }
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("browser_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh directory"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if (listing != null && (listing.capabilities.uploadEnabled || listing.capabilities.mkdirEnabled || listing.capabilities.hasAnyArchive)) {
                FloatingActionButton(
                    onClick = { showActionsSheet = true },
                    modifier = Modifier.testTag("browser_actions_fab")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "Folder actions"
                    )
                }
            }
        }
    ) { innerPadding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 840.dp)
                ) {
                    if (state.isLoading && !state.isRefreshing) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    AnimatedVisibility(visible = showSearchBar || state.searchQuery.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = state.searchQuery,
                                onValueChange = onSearchQueryChange,
                                placeholder = { Text("Filter or search files in this folder…") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                                trailingIcon = {
                                    if (state.searchQuery.isNotBlank()) {
                                        IconButton(onClick = onClearSearch) {
                                            Icon(
                                                imageVector = Icons.Filled.Close,
                                                contentDescription = "Clear search"
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("browser_search_input")
                            )
                            Button(
                                onClick = onSubmitSearch,
                                modifier = Modifier.testTag("browser_search_submit")
                            ) {
                                Text("Go")
                            }
                        }
                    }

                    if (listing != null) {
                        BreadcrumbBar(
                            listing = listing,
                            onCrumbClick = { href -> navigateWithSavedScroll(href) }
                        )

                        CapabilityRow(listing = listing)
                    }

                    if (!state.errorMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = state.errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = onRefresh) {
                                    Text("Retry")
                                }
                            }
                        }
                    }

                    if (listing != null && listing.singleFileDetected) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        ) {
                            SingleFileModeCard(
                                listing = listing,
                                onOpenViewer = {
                                    onOpenEntryViewer(
                                        MiniserveEntry(
                                            name = listing.pageTitle,
                                            isDirectory = false,
                                            href = listing.currentUrl,
                                            relativePath = listing.relativePath
                                        )
                                    )
                                },
                                onDownload = {
                                    onDownloadEntry(
                                        MiniserveEntry(
                                            name = listing.pageTitle,
                                            isDirectory = false,
                                            href = listing.currentUrl,
                                            relativePath = listing.relativePath
                                        )
                                    )
                                }
                            )
                        }
                    } else if (listing != null) {
                        val displayedEntries = remember(listing.entries, state.dirsFirst, state.searchQuery, state.serverSearchActive) {
                            val filtered = if (state.searchQuery.isNotBlank() && !state.serverSearchActive) {
                                val q = state.searchQuery.trim()
                                listing.entries.filter {
                                    it.displayName.contains(q, ignoreCase = true)
                                }
                            } else {
                                listing.entries
                            }
                            if (state.dirsFirst) {
                                filtered.sortedBy { if (it.isDirectory) 0 else 1 }
                            } else {
                                filtered
                            }
                        }

                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (displayedEntries.isEmpty() && !state.isLoading) {
                                item {
                                    Card(
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = if (state.searchQuery.isNotBlank()) {
                                                "No entries matched \"${state.searchQuery}\"."
                                            } else {
                                                "This directory is empty."
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(20.dp)
                                        )
                                    }
                                }
                            } else {
                                items(displayedEntries, key = { it.href }) { entry ->
                                    val resolvedDirSize = if (entry.isDirectory) {
                                        state.dirSizes[entry.href] ?: entry.sizeDisplay
                                    } else {
                                        entry.sizeDisplay
                                    }
                                    DirectoryEntryCard(
                                        entry = entry,
                                        sizeText = resolvedDirSize,
                                        uploadEnabled = listing.capabilities.uploadEnabled,
                                        onClick = {
                                            if (entry.isDirectory) {
                                                navigateWithSavedScroll(entry.href)
                                            } else {
                                                onOpenEntryViewer(entry)
                                            }
                                        },
                                        onView = { onOpenEntryViewer(entry) },
                                        onEdit = { onOpenEntryEditor(entry) },
                                        onDownload = { onDownloadEntry(entry) },
                                        onCopyUrl = { clipboard.setText(AnnotatedString(entry.href)) },
                                        onDelete = { pendingDeleteEntry = entry }
                                    )
                                }
                            }

                            if (!listing.readmeHtml.isNullOrBlank()) {
                                item {
                                    ReadmePreviewCard(
                                        filename = listing.readmeFilename ?: "README",
                                        htmlContent = listing.readmeHtml,
                                        baseUrl = listing.currentUrl,
                                        endpoint = endpoint,
                                        onNavigateToUrl = navigateWithSavedScroll
                                    )
                                }
                            }
                            item { Spacer(modifier = Modifier.height(72.dp)) }
                        }
                    } else if (state.isLoading) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                        )
                    }
                }
            }
        }
    }

    if (showActionsSheet && listing != null) {
        ModalBottomSheet(onDismissRequest = { showActionsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    text = "Directory Actions",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )

                if (listing.capabilities.uploadEnabled) {
                    ListItem(
                        headlineContent = { Text("Upload Files") },
                        supportingContent = {
                            Text(listing.capabilities.uploadAcceptMime ?: "Pick documents or any file")
                        },
                        leadingContent = {
                            Icon(Icons.Filled.UploadFile, contentDescription = null)
                        },
                        modifier = Modifier
                            .clickable {
                                showActionsSheet = false
                                multipleDocsLauncher.launch(arrayOf("*/*"))
                            }
                            .testTag("action_upload_files")
                    )
                    ListItem(
                        headlineContent = { Text("Upload Photos & Videos") },
                        supportingContent = { Text("Zero-permission Android Photo Picker") },
                        leadingContent = {
                            Icon(Icons.Filled.PhotoLibrary, contentDescription = null)
                        },
                        modifier = Modifier
                            .clickable {
                                showActionsSheet = false
                                mediaPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            }
                            .testTag("action_upload_media")
                    )
                    listing.capabilities.uploadAction?.let { uploadAction ->
                        ListItem(
                            headlineContent = { Text("New Text / Markdown File") },
                            supportingContent = { Text("Create and upload directly via built-in editor") },
                            leadingContent = {
                                Icon(Icons.Filled.NoteAdd, contentDescription = null)
                            },
                            modifier = Modifier
                                .clickable {
                                    showActionsSheet = false
                                    onCreateNewTextFile(uploadAction)
                                }
                                .testTag("action_new_text_file")
                        )
                    }
                }

                if (listing.capabilities.mkdirEnabled) {
                    ListItem(
                        headlineContent = { Text("New Folder") },
                        supportingContent = { Text("Create subdirectory on server") },
                        leadingContent = {
                            Icon(Icons.Filled.CreateNewFolder, contentDescription = null)
                        },
                        modifier = Modifier
                            .clickable {
                                showActionsSheet = false
                                mkdirInput = ""
                                showMkdirDialog = true
                            }
                            .testTag("action_new_folder")
                    )
                }

                if (listing.capabilities.hasAnyArchive) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    if (listing.capabilities.zipEnabled) {
                        ListItem(
                            headlineContent = { Text("Download Folder as .zip") },
                            leadingContent = { Icon(Icons.Filled.FolderZip, contentDescription = null) },
                            modifier = Modifier
                                .clickable {
                                    showActionsSheet = false
                                    onDownloadArchive(ArchiveType.ZIP)
                                }
                                .testTag("action_download_zip")
                        )
                    }
                    if (listing.capabilities.tarGzEnabled) {
                        ListItem(
                            headlineContent = { Text("Download Folder as .tar.gz") },
                            leadingContent = { Icon(Icons.Filled.Archive, contentDescription = null) },
                            modifier = Modifier
                                .clickable {
                                    showActionsSheet = false
                                    onDownloadArchive(ArchiveType.TAR_GZ)
                                }
                                .testTag("action_download_targz")
                        )
                    }
                    if (listing.capabilities.tarEnabled) {
                        ListItem(
                            headlineContent = { Text("Download Folder as .tar") },
                            leadingContent = { Icon(Icons.Filled.Archive, contentDescription = null) },
                            modifier = Modifier
                                .clickable {
                                    showActionsSheet = false
                                    onDownloadArchive(ArchiveType.TAR)
                                }
                                .testTag("action_download_tar")
                        )
                    }
                }
            }
        }
    }

    if (showMkdirDialog) {
        AlertDialog(
            onDismissRequest = { showMkdirDialog = false },
            title = { Text("Create Folder") },
            text = {
                OutlinedTextField(
                    value = mkdirInput,
                    onValueChange = { mkdirInput = it },
                    label = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mkdir_name_input")
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showMkdirDialog = false
                        onCreateDirectory(mkdirInput)
                    },
                    enabled = mkdirInput.isNotBlank(),
                    modifier = Modifier.testTag("mkdir_confirm_button")
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showMkdirDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    pendingDeleteEntry?.let { entryToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteEntry = null },
            title = { Text("Delete ${if (entryToDelete.isDirectory) "Folder" else "File"}?") },
            text = {
                Text("This will permanently remove \"${entryToDelete.displayName}\" from the miniserve host.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteEntry = null
                        onDeleteEntry(entryToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("delete_confirm_button")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteEntry = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (state.authRequired) {
        var authUser by remember(endpoint?.username) { mutableStateOf(endpoint?.username.orEmpty()) }
        var authPass by remember(endpoint?.password) { mutableStateOf(endpoint?.password.orEmpty()) }
        AlertDialog(
            onDismissRequest = onDismissAuth,
            title = { Text("Authentication Required") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "The miniserve endpoint returned 401 Unauthorized. Enter credentials to continue.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = authUser,
                        onValueChange = { authUser = it },
                        label = { Text("Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = authPass,
                        onValueChange = { authPass = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onSubmitAuth(authUser, authPass) }) {
                    Text("Unlock")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissAuth) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun BreadcrumbBar(
    listing: DirectoryListing,
    onCrumbClick: (String) -> Unit
) {
    val scroll = rememberScrollState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        listing.breadcrumbs.forEachIndexed { idx, crumb ->
            val isClickable = crumb.href != null
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (isClickable) {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                },
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .then(
                        if (crumb.href != null) {
                            Modifier.clickable { onCrumbClick(crumb.href) }
                        } else {
                            Modifier
                        }
                    )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (idx == 0) {
                        Icon(
                            imageVector = Icons.Filled.Home,
                            contentDescription = "Root",
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    Text(
                        text = crumb.name,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isClickable) FontWeight.Medium else FontWeight.Bold
                    )
                }
            }
            if (idx < listing.breadcrumbs.lastIndex) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun CapabilityRow(listing: DirectoryListing) {
    val caps = listing.capabilities
    val badges = buildList {
        if (caps.uploadEnabled) add("Upload")
        if (caps.mkdirEnabled) add("Mkdir")
        if (caps.rmEnabled) add("Delete")
        if (caps.hasAnyArchive) add("Archives")
        if (!caps.dirSizeApiRoute.isNullOrBlank()) add("DirSize")
        if (caps.pastebinEnabled) add("Pastebin")
    }
    if (badges.isEmpty()) return

    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(badges) { badge ->
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun DirectoryEntryCard(
    entry: MiniserveEntry,
    sizeText: String?,
    uploadEnabled: Boolean,
    onClick: () -> Unit,
    onView: () -> Unit,
    onEdit: () -> Unit,
    onDownload: () -> Unit,
    onCopyUrl: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val kind = remember(entry.name, entry.isDirectory) {
        if (entry.isDirectory) null else FileTypeUtils.classifyFile(entry.displayName)
    }
    val editable = !entry.isDirectory && uploadEnabled && FileTypeUtils.isEditableText(entry.displayName)

    ElevatedCard(
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("entry_row_${entry.displayName}")
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = iconContainerColor(entry.isDirectory, kind),
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = entryIcon(entry.isDirectory, kind),
                        contentDescription = if (entry.isDirectory) "Folder" else "File",
                        tint = iconTintColor(entry.isDirectory, kind),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = entry.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (entry.isDirectory) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (entry.isSymlink) {
                        Icon(
                            imageVector = Icons.Filled.Link,
                            contentDescription = "Symlink",
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                val metaParts = buildList {
                    if (!sizeText.isNullOrBlank()) add(sizeText)
                    if (!entry.modifiedRelative.isNullOrBlank()) {
                        add(entry.modifiedRelative)
                    } else if (!entry.modifiedDate.isNullOrBlank()) {
                        add(entry.modifiedDate)
                    }
                    if (entry.isSymlink && !entry.symlinkTarget.isNullOrBlank()) {
                        add("→ ${entry.symlinkTarget}")
                    }
                }
                if (metaParts.isNotEmpty()) {
                    Text(
                        text = metaParts.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.testTag("entry_menu_${entry.displayName}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "Actions for ${entry.displayName}"
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    if (!entry.isDirectory) {
                        DropdownMenuItem(
                            text = { Text("Open in Viewer") },
                            leadingIcon = { Icon(Icons.Filled.Visibility, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onView()
                            }
                        )
                        if (editable) {
                            DropdownMenuItem(
                                text = { Text("Edit Text") },
                                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                onClick = {
                                    menuExpanded = false
                                    onEdit()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Download") },
                            leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onDownload()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Copy URL") },
                        leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onCopyUrl()
                        }
                    )
                    if (entry.canDelete) {
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.DeleteOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleFileModeCard(
    listing: DirectoryListing,
    onOpenViewer: () -> Unit,
    onDownload: () -> Unit
) {
    ElevatedCard(
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Single-File Endpoint",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "This miniserve instance is serving \"${listing.pageTitle}\" directly.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onOpenViewer) {
                    Icon(Icons.Filled.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Preview File")
                }
                OutlinedButton(onClick = onDownload) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download")
                }
            }
        }
    }
}

@Composable
private fun ReadmePreviewCard(
    filename: String,
    htmlContent: String,
    baseUrl: String,
    endpoint: EndpointConnection?,
    onNavigateToUrl: (String) -> Unit
) {
    val isDark = LocalIsDarkTheme.current
    val textColorHex = if (isDark) "#E6E1CF" else "#1B2028"
    val linkColorHex = if (isDark) "#39BAE6" else "#0077B6"

    ElevatedCard(
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = filename,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = false
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val reqUrl = request?.url?.toString() ?: return null
                                val active = endpoint ?: return null
                                val baseHttp = baseUrl.toHttpUrlOrNull() ?: return null
                                val reqHttp = reqUrl.toHttpUrlOrNull() ?: return null
                                if (!baseHttp.host.equals(reqHttp.host, ignoreCase = true) ||
                                    baseHttp.port != reqHttp.port
                                ) {
                                    return null
                                }
                                return runCatching {
                                    val client = OkHttpClientFactory.create(active)
                                    val okReq = Request.Builder().url(reqHttp).get().build()
                                    val resp = client.newCall(okReq).execute()
                                    if (!resp.isSuccessful) {
                                        resp.close()
                                        return@runCatching null
                                    }
                                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                                    val contentTypeHeader = resp.header("Content-Type") ?: "application/octet-stream"
                                    val mime = contentTypeHeader.substringBefore(';').trim()
                                    val charset = contentTypeHeader.substringAfter("charset=", "utf-8").trim()
                                    WebResourceResponse(mime, charset, ByteArrayInputStream(bytes))
                                }.getOrNull()
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val targetUri = request?.url ?: return false
                                val targetStr = targetUri.toString()
                                val baseHttp = baseUrl.toHttpUrlOrNull()
                                val targetHttp = targetStr.toHttpUrlOrNull()
                                if (baseHttp != null && targetHttp != null &&
                                    baseHttp.host.equals(targetHttp.host, ignoreCase = true) &&
                                    baseHttp.port == targetHttp.port
                                ) {
                                    onNavigateToUrl(targetStr)
                                } else {
                                    runCatching {
                                        view?.context?.startActivity(
                                            Intent(Intent.ACTION_VIEW, targetUri).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                        )
                                    }
                                }
                                return true
                            }
                        }
                    }
                },
                update = { webView ->
                    val styled = """
                        <html><head><style>
                        body { font-family: sans-serif; color: $textColorHex; margin: 0; padding: 0; font-size: 14px; line-height: 1.5; }
                        a { color: $linkColorHex; }
                        img { max-width: 100%; height: auto; border-radius: 6px; }
                        pre, code { font-family: monospace; background: rgba(128,128,128,0.16); padding: 2px 4px; border-radius: 4px; }
                        pre { padding: 10px; overflow-x: auto; }
                        table { border-collapse: collapse; width: 100%; }
                        th, td { border: 1px solid rgba(128,128,128,0.35); padding: 6px; }
                        </style></head><body>$htmlContent</body></html>
                    """.trimIndent()
                    webView.loadDataWithBaseURL(baseUrl, styled, "text/html", "utf-8", null)
                },
                onRelease = { webView ->
                    webView.stopLoading()
                    webView.destroy()
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun entryIcon(isDirectory: Boolean, kind: ViewerKind?): ImageVector {
    if (isDirectory) return Icons.Filled.Folder
    return when (kind) {
        ViewerKind.MARKDOWN -> Icons.Filled.Description
        ViewerKind.CODE -> Icons.Filled.Code
        ViewerKind.IMAGE -> Icons.Filled.Image
        ViewerKind.PDF -> Icons.Filled.PictureAsPdf
        ViewerKind.MEDIA -> Icons.Filled.AudioFile
        ViewerKind.BINARY, null -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
}

@Composable
private fun iconContainerColor(isDirectory: Boolean, kind: ViewerKind?): Color {
    if (isDirectory) return MaterialTheme.colorScheme.primaryContainer
    return when (kind) {
        ViewerKind.MARKDOWN, ViewerKind.CODE -> MaterialTheme.colorScheme.secondaryContainer
        ViewerKind.IMAGE, ViewerKind.MEDIA -> MaterialTheme.colorScheme.tertiaryContainer
        ViewerKind.PDF -> MaterialTheme.colorScheme.errorContainer
        ViewerKind.BINARY, null -> MaterialTheme.colorScheme.surfaceVariant
    }
}

@Composable
private fun iconTintColor(isDirectory: Boolean, kind: ViewerKind?): Color {
    if (isDirectory) return MaterialTheme.colorScheme.onPrimaryContainer
    return when (kind) {
        ViewerKind.MARKDOWN, ViewerKind.CODE -> MaterialTheme.colorScheme.onSecondaryContainer
        ViewerKind.IMAGE, ViewerKind.MEDIA -> MaterialTheme.colorScheme.onTertiaryContainer
        ViewerKind.PDF -> MaterialTheme.colorScheme.onErrorContainer
        ViewerKind.BINARY, null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}
