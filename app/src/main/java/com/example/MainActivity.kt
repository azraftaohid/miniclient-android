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
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.AppContainer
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

    private val appContainer: AppContainer by lazy { AppContainer(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: MainViewModel = viewModel(factory = MainViewModel.Factory(appContainer))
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
    val tag: String,
    val isSelected: (NavDestination?) -> Boolean
)

@Composable
private fun TabBadgeIcon(
    tab: TopTab,
    activeTransferCount: Int
) {
    if (tab.route == TransfersRoute && activeTransferCount > 0) {
        BadgedBox(badge = { Badge { Text("$activeTransferCount") } }) {
            Icon(tab.icon, contentDescription = tab.label)
        }
    } else {
        Icon(tab.icon, contentDescription = tab.label)
    }
}

@Composable
private fun MiniClientApp(viewModel: MainViewModel) {
    val startupReady by viewModel.startupReady.collectAsStateWithLifecycle()
    val initialStartRoute by viewModel.initialStartRoute.collectAsStateWithLifecycle()

    if (!startupReady) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {}
        return
    }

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

    val topTabs = remember {
        listOf(
            TopTab(
                label = "Connect",
                icon = Icons.Filled.CloudQueue,
                route = ConnectRoute,
                tag = "nav_connect",
                isSelected = { it?.hasRoute<ConnectRoute>() == true }
            ),
            TopTab(
                label = "Browse",
                icon = Icons.Filled.FolderOpen,
                route = BrowserRoute,
                tag = "nav_browse",
                isSelected = { it?.hasRoute<BrowserRoute>() == true }
            ),
            TopTab(
                label = "Transfers",
                icon = Icons.Filled.SwapVert,
                route = TransfersRoute,
                tag = "nav_transfers",
                isSelected = { it?.hasRoute<TransfersRoute>() == true }
            ),
            TopTab(
                label = "Settings",
                icon = Icons.Filled.Settings,
                route = SettingsRoute,
                tag = "nav_settings",
                isSelected = { it?.hasRoute<SettingsRoute>() == true }
            )
        )
    }

    fun navigateTopTab(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun onTopTabClick(tab: TopTab) {
        if (tab.route == BrowserRoute && currentDest?.hasRoute<BrowserRoute>() == true) {
            viewModel.navigateToRootDirectory()
        } else {
            navigateTopTab(tab.route)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (isTopLevel && !useNavRail) {
                    NavigationBar {
                        topTabs.forEach { tab ->
                            NavigationBarItem(
                                selected = tab.isSelected(currentDest),
                                onClick = { onTopTabClick(tab) },
                                icon = { TabBadgeIcon(tab, activeTransferCount) },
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
                            NavigationRailItem(
                                selected = tab.isSelected(currentDest),
                                onClick = { onTopTabClick(tab) },
                                icon = { TabBadgeIcon(tab, activeTransferCount) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .imePadding()
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = initialStartRoute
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
                                    viewModel.connectFromForm {
                                        navigateTopTab(BrowserRoute)
                                    }
                                },
                                onClearForm = { viewModel.clearConnectForm() },
                                onSelectSavedServer = { profile ->
                                    viewModel.connectSavedProfile(profile) {
                                        navigateTopTab(BrowserRoute)
                                    }
                                },
                                onEditSavedServer = { profile -> viewModel.editSavedProfile(profile) },
                                onDeleteSavedServer = { id -> viewModel.deleteSavedProfile(id) }
                            )
                        }

                        composable<BrowserRoute> {
                            LaunchedEffect(Unit) {
                                viewModel.ensureBrowserRestored()
                            }
                            val currentUploadAction = browserState.listing?.capabilities?.uploadAction
                            val currentEndpointId = activeEndpoint?.id ?: 0L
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
                                onOpenEntryViewer = { item ->
                                    viewModel.openViewer(
                                        fileUrl = item.href,
                                        fileName = item.displayName,
                                        relativePath = item.relativePath,
                                        sizeDisplay = item.sizeDisplay,
                                        modifiedDate = item.modifiedDate,
                                        rmAction = item.rmAction,
                                        uploadAction = currentUploadAction
                                    )
                                    navController.navigate(
                                        ViewerRoute(
                                            endpointId = currentEndpointId,
                                            fileUrl = item.href,
                                            fileName = item.displayName,
                                            relativePath = item.relativePath,
                                            sizeDisplay = item.sizeDisplay,
                                            modifiedDate = item.modifiedDate,
                                            rmAction = item.rmAction,
                                            uploadAction = currentUploadAction
                                        )
                                    )
                                },
                                onOpenEntryEditor = { item ->
                                    val uploadAction = currentUploadAction ?: return@BrowserScreen
                                    viewModel.openEditor(
                                        fileUrl = item.href,
                                        fileName = item.displayName,
                                        uploadAction = uploadAction,
                                        rmAction = item.rmAction,
                                        isNewFile = false
                                    )
                                    navController.navigate(
                                        EditorRoute(
                                            endpointId = currentEndpointId,
                                            fileUrl = item.href,
                                            fileName = item.displayName,
                                            uploadAction = uploadAction,
                                            rmAction = item.rmAction,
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
                                            endpointId = currentEndpointId,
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
                                onGoToConnect = { navigateTopTab(ConnectRoute) },
                                onSaveScrollPosition = { url, idx, off ->
                                    viewModel.saveBrowserScrollPosition(url, idx, off)
                                }
                            )
                        }

                        composable<ViewerRoute> { entry ->
                            val route = entry.toRoute<ViewerRoute>()
                            LaunchedEffect(route, editorState.editVersion) {
                                viewModel.ensureViewerLoaded(route)
                            }
                            val endpointCachePrefix = remember(activeEndpoint) {
                                activeEndpoint?.let { "${it.id}:${it.baseUrl}" } ?: "default"
                            }
                            ViewerScreen(
                                state = viewerState,
                                settings = userSettings,
                                imageLoader = imageLoader,
                                endpointCachePrefix = endpointCachePrefix,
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
                                            endpointId = activeEndpoint?.id ?: route.endpointId,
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

                        composable<EditorRoute> { entry ->
                            val route = entry.toRoute<EditorRoute>()
                            LaunchedEffect(route) {
                                viewModel.ensureEditorLoaded(route)
                            }
                            EditorScreen(
                                state = editorState,
                                settings = userSettings,
                                onBackConfirmed = { navController.popBackStack() },
                                onFileNameChange = { viewModel.updateEditorFileName(it) },
                                onInsertSymbol = { viewModel.insertSymbolInEditor(it) },
                                onReplaceNext = { find, rep -> viewModel.replaceNextInEditor(find, rep) },
                                onReplaceAll = { find, rep -> viewModel.replaceAllInEditor(find, rep) },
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
                                onCancelAllTransfers = { viewModel.cancelAllTransfers() },
                                onRetryTransfer = { viewModel.retryTransfer(it) },
                                onClearFinished = { viewModel.clearFinishedTransfers() }
                            )
                        }

                        composable<SettingsRoute> {
                            SettingsScreen(
                                settings = userSettings,
                                savedServers = savedServers,
                                onThemeModeChange = { viewModel.setThemeMode(it) },
                                onStartupBehaviorChange = { viewModel.setStartupBehavior(it) },
                                onStartupEndpointChange = { viewModel.setStartupEndpointId(it) },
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
