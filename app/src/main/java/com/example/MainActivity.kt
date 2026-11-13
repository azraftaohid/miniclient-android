package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.model.TransferStatus
import com.example.ui.navigation.BrowserRoute
import com.example.ui.navigation.ConnectRoute
import com.example.ui.navigation.EditorRoute
import com.example.ui.navigation.SettingsRoute
import com.example.ui.navigation.TransfersRoute
import com.example.ui.navigation.ViewerRoute
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.ConnectScreen
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TransfersScreen
import com.example.ui.screens.ViewerScreen
import com.example.ui.theme.MiniClientTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.util.FileTypeUtils

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: MainViewModel = viewModel()
            val settings by viewModel.userSettings.collectAsStateWithLifecycle()

            MiniClientTheme(themeMode = settings.themeMode) {
                MiniClientApp(viewModel = viewModel)
            }
        }
    }
}

private data class TopTab(
    val label: String,
    val icon: ImageVector,
    val route: Any,
    val tag: String
)

@Composable
private fun MiniClientApp(viewModel: MainViewModel) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val savedServers by viewModel.savedServers.collectAsStateWithLifecycle()
    val userSettings by viewModel.userSettings.collectAsStateWithLifecycle()
    val activeEndpoint by viewModel.activeEndpoint.collectAsStateWithLifecycle()
    val imageLoader by viewModel.imageLoader.collectAsStateWithLifecycle()
    val connectState by viewModel.connectState.collectAsStateWithLifecycle()
    val browserState by viewModel.browserState.collectAsStateWithLifecycle()
    val viewerState by viewModel.viewerState.collectAsStateWithLifecycle()
    val editorState by viewModel.editorState.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.collectAsStateWithLifecycle()

    val activeTransferCount = remember(transfers) {
        transfers.count { it.status == TransferStatus.ACTIVE || it.status == TransferStatus.QUEUED }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDest = backStackEntry?.destination
    val isTopLevel = currentDest == null ||
        currentDest.hasRoute<ConnectRoute>() ||
        currentDest.hasRoute<BrowserRoute>() ||
        currentDest.hasRoute<TransfersRoute>() ||
        currentDest.hasRoute<SettingsRoute>()

    val topTabs = listOf(
        TopTab("Connect", Icons.Filled.CloudQueue, ConnectRoute, "nav_connect"),
        TopTab("Browse", Icons.Filled.FolderOpen, BrowserRoute, "nav_browse"),
        TopTab("Transfers", Icons.Filled.SwapVert, TransfersRoute, "nav_transfers"),
        TopTab("Settings", Icons.Filled.Settings, SettingsRoute, "nav_settings")
    )

    fun navigateTopTab(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (isTopLevel && !useNavRail) {
                    NavigationBar {
                        topTabs.forEach { tab ->
                            val selected = when (tab.route) {
                                ConnectRoute -> currentDest?.hasRoute<ConnectRoute>() == true
                                BrowserRoute -> currentDest?.hasRoute<BrowserRoute>() == true
                                TransfersRoute -> currentDest?.hasRoute<TransfersRoute>() == true
                                SettingsRoute -> currentDest?.hasRoute<SettingsRoute>() == true
                                else -> false
                            }
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopTab(tab.route) },
                                icon = {
                                    if (tab.route == TransfersRoute && activeTransferCount > 0) {
                                        BadgedBox(badge = { Badge { Text("$activeTransferCount") } }) {
                                            Icon(tab.icon, contentDescription = tab.label)
                                        }
                                    } else {
                                        Icon(tab.icon, contentDescription = tab.label)
                                    }
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                if (isTopLevel && useNavRail) {
                    NavigationRail(windowInsets = WindowInsets(0, 0, 0, 0)) {
                        topTabs.forEach { tab ->
                            val selected = when (tab.route) {
                                ConnectRoute -> currentDest?.hasRoute<ConnectRoute>() == true
                                BrowserRoute -> currentDest?.hasRoute<BrowserRoute>() == true
                                TransfersRoute -> currentDest?.hasRoute<TransfersRoute>() == true
                                SettingsRoute -> currentDest?.hasRoute<SettingsRoute>() == true
                                else -> false
                            }
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopTab(tab.route) },
                                icon = {
                                    if (tab.route == TransfersRoute && activeTransferCount > 0) {
                                        BadgedBox(badge = { Badge { Text("$activeTransferCount") } }) {
                                            Icon(tab.icon, contentDescription = tab.label)
                                        }
                                    } else {
                                        Icon(tab.icon, contentDescription = tab.label)
                                    }
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = ConnectRoute
                    ) {
                        composable<ConnectRoute> {
                            ConnectScreen(
                                state = connectState,
                                savedServers = savedServers,
                                activeServerUrl = activeEndpoint?.baseUrl,
                                onUrlChange = { viewModel.updateConnectForm(url = it) },
                                onLabelChange = { viewModel.updateConnectForm(label = it) },
                                onUsernameChange = { viewModel.updateConnectForm(username = it) },
                                onPasswordChange = { viewModel.updateConnectForm(password = it) },
                                onAllowInsecureTlsChange = { viewModel.updateConnectForm(allowInsecureTls = it) },
                                onConnectClick = {
                                    viewModel.connectFromForm { navigateTopTab(BrowserRoute) }
                                },
                                onClearForm = { viewModel.clearConnectForm() },
                                onSelectSavedServer = { profile ->
                                    viewModel.connectSavedProfile(profile) { navigateTopTab(BrowserRoute) }
                                },
                                onEditSavedServer = { profile -> viewModel.editSavedProfile(profile) },
                                onDeleteSavedServer = { id -> viewModel.deleteSavedProfile(id) }
                            )
                        }

                        composable<BrowserRoute> {
                            val currentUploadAction = browserState.listing?.capabilities?.uploadAction
                            BrowserScreen(
                                state = browserState,
                                endpoint = activeEndpoint,
                                onNavigateToUrl = { viewModel.navigateToDirectory(it) },
                                onNavigateUp = { viewModel.navigateUpDirectory() },
                                onRefresh = { viewModel.refreshCurrentDirectory() },
                                onSearchQueryChange = { viewModel.updateSearchQuery(it) },
                                onSubmitSearch = { viewModel.submitSearch() },
                                onClearSearch = { viewModel.clearSearch() },
                                onSortChange = { method, order -> viewModel.setSort(method, order) },
                                onToggleDirsFirst = { viewModel.toggleDirsFirst() },
                                onOpenEntryViewer = { entry ->
                                    viewModel.openViewer(
                                        fileUrl = entry.href,
                                        fileName = entry.displayName,
                                        relativePath = entry.relativePath,
                                        sizeDisplay = entry.sizeDisplay,
                                        modifiedDate = entry.modifiedDate,
                                        rmAction = entry.rmAction,
                                        uploadAction = currentUploadAction
                                    )
                                    navController.navigate(
                                        ViewerRoute(
                                            fileUrl = entry.href,
                                            fileName = entry.displayName,
                                            relativePath = entry.relativePath,
                                            sizeDisplay = entry.sizeDisplay,
                                            modifiedDate = entry.modifiedDate,
                                            rmAction = entry.rmAction,
                                            uploadAction = currentUploadAction
                                        )
                                    )
                                },
                                onOpenEntryEditor = { entry ->
                                    val uploadAction = currentUploadAction ?: return@BrowserScreen
                                    viewModel.openEditor(
                                        fileUrl = entry.href,
                                        fileName = entry.displayName,
                                        uploadAction = uploadAction,
                                        rmAction = entry.rmAction,
                                        isNewFile = false
                                    )
                                    navController.navigate(
                                        EditorRoute(
                                            fileUrl = entry.href,
                                            fileName = entry.displayName,
                                            uploadAction = uploadAction,
                                            rmAction = entry.rmAction,
                                            isNewFile = false
                                        )
                                    )
                                },
                                onCreateNewTextFile = { uploadAction ->
                                    viewModel.openEditor(
                                        fileUrl = "",
                                        fileName = "notes.md",
                                        uploadAction = uploadAction,
                                        rmAction = null,
                                        isNewFile = true
                                    )
                                    navController.navigate(
                                        EditorRoute(
                                            fileUrl = "",
                                            fileName = "notes.md",
                                            uploadAction = uploadAction,
                                            rmAction = null,
                                            isNewFile = true
                                        )
                                    )
                                },
                                onDownloadEntry = { viewModel.enqueueFileDownload(it) },
                                onDownloadArchive = { viewModel.enqueueArchiveDownload(it) },
                                onUploadUris = { viewModel.enqueueUploads(it) },
                                onCreateDirectory = { viewModel.createDirectory(it) },
                                onDeleteEntry = { viewModel.deleteEntry(it) },
                                onSubmitAuth = { user, pass -> viewModel.submitBasicAuthRetry(user, pass) },
                                onDismissAuth = { viewModel.dismissAuthPrompt() },
                                onGoToConnect = { navigateTopTab(ConnectRoute) }
                            )
                        }

                        composable<ViewerRoute> { entry ->
                            val route = entry.toRoute<ViewerRoute>()
                            ViewerScreen(
                                state = viewerState,
                                settings = userSettings,
                                imageLoader = imageLoader,
                                onBack = { navController.popBackStack() },
                                onEditClick = {
                                    val uploadAction = route.uploadAction ?: return@ViewerScreen
                                    viewModel.openEditor(
                                        fileUrl = route.fileUrl,
                                        fileName = route.fileName,
                                        uploadAction = uploadAction,
                                        rmAction = route.rmAction,
                                        isNewFile = false
                                    )
                                    navController.navigate(
                                        EditorRoute(
                                            fileUrl = route.fileUrl,
                                            fileName = route.fileName,
                                            uploadAction = uploadAction,
                                            rmAction = route.rmAction,
                                            isNewFile = false
                                        )
                                    )
                                },
                                onDownloadClick = {
                                    viewModel.enqueueRawDownload(
                                        fileUrl = route.fileUrl,
                                        fileName = route.fileName,
                                        mimeType = FileTypeUtils.guessMimeType(route.fileName)
                                    )
                                }
                            )
                        }

                        composable<EditorRoute> {
                            EditorScreen(
                                state = editorState,
                                settings = userSettings,
                                onBackConfirmed = { navController.popBackStack() },
                                onFileNameChange = { viewModel.updateEditorFileName(it) },
                                onContentChange = { viewModel.updateEditorContent(it) },
                                onUndo = { viewModel.undoEditor() },
                                onRedo = { viewModel.redoEditor() },
                                onSaveClick = { viewModel.saveEditor() },
                                onResolveConflictOverwrite = { viewModel.saveEditor(replaceExistingViaDelete = true) },
                                onResolveConflictSaveAs = { newName -> viewModel.saveEditor(overrideFileName = newName) },
                                onDismissConflict = { viewModel.dismissEditorConflict() }
                            )
                        }

                        composable<TransfersRoute> {
                            TransfersScreen(
                                transfers = transfers,
                                onCancelTransfer = { viewModel.cancelTransfer(it) },
                                onRetryTransfer = { viewModel.retryTransfer(it) },
                                onClearFinished = { viewModel.clearFinishedTransfers() }
                            )
                        }

                        composable<SettingsRoute> {
                            SettingsScreen(
                                settings = userSettings,
                                onThemeModeChange = { viewModel.setThemeMode(it) },
                                onDefaultSortChange = { method, order -> viewModel.setDefaultSort(method, order) },
                                onDirsFirstChange = { viewModel.setDirsFirst(it) },
                                onWordWrapChange = { viewModel.setWordWrap(it) },
                                onLineNumbersChange = { viewModel.setLineNumbers(it) }
                            )
                        }
                    }
                }
            }
        }
    }
}
