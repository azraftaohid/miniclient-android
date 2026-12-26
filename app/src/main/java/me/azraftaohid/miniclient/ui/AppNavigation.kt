package me.azraftaohid.miniclient.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import me.azraftaohid.miniclient.AppGraph
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.RemoteRef
import me.azraftaohid.miniclient.ui.browse.BrowseNavigation
import me.azraftaohid.miniclient.ui.browse.BrowseScreen
import me.azraftaohid.miniclient.ui.browse.BrowseViewModel
import me.azraftaohid.miniclient.ui.editor.EditorScreen
import me.azraftaohid.miniclient.ui.editor.EditorViewModel
import me.azraftaohid.miniclient.ui.editor.InterruptedSaveDialog
import me.azraftaohid.miniclient.ui.editor.RecoveryViewModel
import me.azraftaohid.miniclient.ui.servers.ServersScreen
import me.azraftaohid.miniclient.ui.servers.ServersViewModel
import me.azraftaohid.miniclient.ui.settings.LicensesScreen
import me.azraftaohid.miniclient.ui.settings.LicensesViewModel
import me.azraftaohid.miniclient.ui.settings.SettingsScreen
import me.azraftaohid.miniclient.ui.settings.SettingsViewModel
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.UiFontFamily
import me.azraftaohid.miniclient.ui.transfers.TransfersScreen
import me.azraftaohid.miniclient.ui.transfers.TransfersViewModel
import me.azraftaohid.miniclient.ui.viewer.ViewerNavigation
import me.azraftaohid.miniclient.ui.viewer.ViewerScreen
import me.azraftaohid.miniclient.ui.viewer.ViewerViewModel

/** A place in the app. It carries only server IDs, paths and draft IDs, because Android saves it to disk. */
sealed interface Route

@Serializable
data object ServersRoute : Route

/**
 * One folder of a server. Every folder that is opened gets its own entry in the history (`M-8`).
 *
 * @property serverId the open server, or null if there is none
 * @property folder the encoded path below the server's root, with a slash at the start. Null stands for the
 *   saved address, because its path below the root is not known before the server has answered.
 */
@Serializable
data class BrowseRoute(val serverId: String? = null, val folder: String? = null) : Route {
    constructor(serverId: String, path: RemotePath) : this(serverId, "/" + path.encode())

    val path: RemotePath? get() = folder?.let(RemotePath::decodeOrNull)
}

/**
 * One open file, in the history of the Browse tab.
 *
 * @property file the encoded path below the server's root, with a slash at the start. The root itself stands for the
 *   file of a server that shares nothing else.
 */
@Serializable
data class ViewerRoute(val serverId: String, val file: String) : Route {
    constructor(serverId: String, path: RemotePath) : this(serverId, "/" + path.encode())

    val path: RemotePath get() = requireNotNull(RemotePath.decodeOrNull(file)) { "Not a path" }
}

/** One open editor, in the history of the Browse tab. The draft knows its server and file. */
@Serializable
data class EditorRoute(val draftId: String) : Route

@Serializable
data object TransfersRoute : Route

@Serializable
data object SettingsRoute : Route

/** The open source licenses, in the history of the Settings tab. */
@Serializable
data object LicensesRoute : Route

private enum class Tab(val label: String, val icon: ImageVector, val route: Route, val tag: String) {
    SERVERS("Servers", Icons.Filled.CloudQueue, ServersRoute, "nav_servers"),
    BROWSE("Browse", Icons.Filled.FolderOpen, BrowseRoute(), "nav_browse"),
    TRANSFERS("Transfers", Icons.Filled.SwapVert, TransfersRoute, "nav_transfers"),
    SETTINGS("Settings", Icons.Filled.Settings, SettingsRoute, "nav_settings"),
}

/** The whole app. Everything below it gets what it needs from [graph] through this file. */
@Composable
fun MiniClientUi(graph: AppGraph) {
    val app = viewModel { AppViewModel(graph.settings, graph.servers) }
    val state by app.state.collectAsStateWithLifecycle()
    // Waiting for the settings avoids a flash in the wrong colors.
    state?.let { MiniClientTheme(it.theme) { AppNavigation(graph, it.startServerId) } }
}

@Composable
private fun AppNavigation(graph: AppGraph, startServerId: String?) {
    val navController = rememberNavController()
    val entry by navController.currentBackStackEntryAsState()
    val selected = entry?.destination?.let { screen ->
        when {
            screen.hasRoute<ViewerRoute>() || screen.hasRoute<EditorRoute>() -> Tab.BROWSE
            screen.hasRoute<LicensesRoute>() -> Tab.SETTINGS
            else -> Tab.entries.find { screen.hasRoute(it.route::class) }
        }
    }
    val scrollToTop = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val select = { tab: Tab ->
        when {
            // Opening the tab would restore its history, and so this page again.
            tab == Tab.SETTINGS && entry?.destination?.hasRoute<LicensesRoute>() == true ->
                navController.popBackStack(SettingsRoute, inclusive = false)
            tab != Tab.BROWSE || selected != Tab.BROWSE -> navController.open(tab)
            // Closes the editor, which first asks about unsaved changes.
            entry?.destination?.hasRoute<EditorRoute>() == true -> back?.onBackPressed()
            else -> navController.returnToTop(scrollToTop)
        }
        Unit
    }

    val unfinished by remember(graph) { graph.transfers.items.map { all -> all.count { it.state.isUnfinished } } }
        .collectAsStateWithLifecycle(initialValue = 0)
    InterruptedSaves(graph, entry) { draftId ->
        if (selected != Tab.BROWSE) navController.open(Tab.BROWSE)
        navController.openEditor(draftId)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            // The keyboard only covers the content, not the bar.
            contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
            bottomBar = { if (!useRail) FloatingNavDock(selected, unfinished, select) },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (useRail) FloatingNavRail(selected, unfinished, select)
                Box(Modifier.weight(1f).fillMaxSize().imePadding()) {
                    Screens(navController, graph, startServerId, scrollToTop)
                }
            }
        }
    }
}

/** Offers to finish interrupted saves on every screen, except in the editor of the same draft, which asks itself. */
@Composable
private fun InterruptedSaves(graph: AppGraph, entry: NavBackStackEntry?, onOpen: (draftId: String) -> Unit) {
    val viewModel = viewModel { RecoveryViewModel(graph.drafts, graph.documentSaver, graph.servers) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(entry?.id) { viewModel.check() }
    val openDraft = entry?.takeIf { it.destination.hasRoute<EditorRoute>() }?.toRoute<EditorRoute>()?.draftId
    state?.takeIf { entry != null && it.draftId != openDraft }?.let { InterruptedSaveDialog(it, viewModel, onOpen) }
}

@Composable
private fun Screens(
    navController: NavHostController,
    graph: AppGraph,
    startServerId: String?,
    scrollToTop: Flow<Unit>,
) {
    val openServer = { id: String ->
        graph.files.startConnection(id)
        navController.openServer(id)
    }
    NavHost(navController, startDestination = ServersRoute) {
        composable<ServersRoute> {
            val viewModel = viewModel {
                val remover = graph.serverRemover
                ServersViewModel(
                    graph.servers, graph.passwords, graph.connector, graph.serverSaver,
                    remover::belongingsOf, remover::remove,
                )
            }
            ServersScreen(viewModel, onOpen = openServer)
        }
        composable<BrowseRoute> { entry ->
            val route = entry.toRoute<BrowseRoute>()
            val viewModel = viewModel {
                BrowseViewModel(
                    route.serverId, route.path, graph.files, graph.servers, graph.passwords, graph.settings,
                    graph.connector, graph.serverSaver, graph.drafts, graph.transfers, graph.uploadSources,
                )
            }
            val navigation = remember(navController, entry) { navController.browseFrom(entry, route) }
            BrowseScreen(viewModel, navigation, scrollToTop)
        }
        composable<ViewerRoute> { entry ->
            val route = entry.toRoute<ViewerRoute>()
            val viewModel = viewModel {
                ViewerViewModel(
                    route.serverId, route.path, graph.files, graph.previews, graph.servers, graph.settings, graph.drafts,
                    graph.transfers, graph.players::open,
                )
            }
            val navigation = remember(navController, entry) {
                val open = { target: Route -> navController.ifCurrent(entry) { navController.navigate(target) } }
                ViewerNavigation(
                    openFile = { open(ViewerRoute(route.serverId, it)) },
                    openFolder = { open(BrowseRoute(route.serverId, it)) },
                    openEditor = { navController.ifCurrent(entry) { navController.openEditor(it) } },
                )
            }
            ViewerScreen(viewModel, onBack = { navController.ifCurrent(entry) { navController.popBackStack() } }, navigation)
        }
        composable<EditorRoute> { entry ->
            val route = entry.toRoute<EditorRoute>()
            val viewModel = viewModel {
                EditorViewModel(
                    route.draftId, graph.drafts, graph.files, graph.documentSaver, graph.servers, graph.settings,
                )
            }
            EditorScreen(
                viewModel,
                onClose = { navController.ifCurrent(entry) { navController.popBackStack() } },
                onView = { navController.ifCurrent(entry) { navController.replaceEditorByViewer(it) } },
                onViewAbove = { navController.ifCurrent(entry) { navController.navigate(ViewerRoute(it.serverId, it.path)) } },
                onOpenFolder = { navController.ifCurrent(entry) { navController.navigate(BrowseRoute(it.serverId, it.path)) } },
            )
        }
        composable<TransfersRoute> { TransfersScreen(viewModel { TransfersViewModel(graph.transfers, graph.servers) }) }
        composable<SettingsRoute> { entry ->
            SettingsScreen(
                viewModel { SettingsViewModel(graph.settings, graph.servers) },
                onOpenLicenses = { navController.ifCurrent(entry) { navController.navigate(LicensesRoute) } },
            )
        }
        composable<LicensesRoute> { entry ->
            // Not the activity's own, because the ViewModel lives longer.
            val assets = LocalContext.current.applicationContext.assets
            LicensesScreen(
                viewModel { LicensesViewModel(assets::open) },
                onBack = { navController.ifCurrent(entry) { navController.popBackStack() } },
            )
        }
    }

    // After a rotation or a restart by Android, the history already says what was open.
    var hasStarted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!hasStarted && startServerId != null) openServer(startServerId)
        hasStarted = true
    }
}

/** Every tab keeps its own history. */
private fun NavHostController.open(tab: Tab) {
    navigate(tab.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Shows a server in the Browse tab, in place of the one that was open there. */
private fun NavHostController.openServer(id: String) {
    // Otherwise the tab would return to the server that was open before.
    clearBackStack<BrowseRoute>()
    navigate(BrowseRoute(id)) {
        // Without saveState, the server would become part of the first tab's history.
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
    }
}

/** A second tap during the animation would otherwise open or close two screens. */
private fun NavHostController.ifCurrent(entry: NavBackStackEntry, action: () -> Unit) {
    if (currentBackStackEntry?.id == entry.id) action()
}

/** The draft's editor can be open already, below a viewer that shows what the server has. */
private fun NavHostController.openEditor(draftId: String) {
    if (!popBackStack(EditorRoute(draftId), inclusive = false)) navigate(EditorRoute(draftId))
}

/** The editor may have been opened from the same viewer. */
private fun NavHostController.replaceEditorByViewer(file: RemoteRef) {
    val viewer = ViewerRoute(file.serverId, file.path)
    popBackStack()
    val below = currentBackStackEntry?.takeIf { it.destination.hasRoute<ViewerRoute>() }?.toRoute<ViewerRoute>()
    if (below != viewer) navigate(viewer)
}

private fun NavHostController.browseFrom(entry: NavBackStackEntry, route: BrowseRoute): BrowseNavigation {
    val serverId = route.serverId.orEmpty()
    return BrowseNavigation(
        openFolder = { path -> ifCurrent(entry) { navigate(BrowseRoute(serverId, path)) } },
        openFile = { path -> ifCurrent(entry) { navigate(ViewerRoute(serverId, path)) } },
        openEditor = { draftId -> ifCurrent(entry) { openEditor(draftId) } },
        openAncestor = { path, startPath ->
            ifCurrent(entry) {
                // Its entry still has the scroll position (`N-3`). There is none if the saved address is further down.
                val isBack = popBackStack(BrowseRoute(serverId, path), inclusive = false) ||
                    path == startPath && popBackStack(BrowseRoute(serverId), inclusive = false)
                if (!isBack) navigate(BrowseRoute(serverId, path))
            }
        },
    )
}

/** Tapping the Browse tab again goes to where the server opened. Already there, it only scrolls (`VIEW-06`). */
private fun NavHostController.returnToTop(scrollToTop: MutableSharedFlow<Unit>) {
    val entry = currentBackStackEntry ?: return
    if (entry.destination.hasRoute<ViewerRoute>()) {
        popBackStack(BrowseRoute(entry.toRoute<ViewerRoute>().serverId), inclusive = false)
        return
    }
    val route = entry.toRoute<BrowseRoute>()
    val isAtTop = route.folder == null || route.path?.isRoot == true
    if (isAtTop) scrollToTop.tryEmit(Unit) else popBackStack(BrowseRoute(route.serverId), inclusive = false)
}

/** @param unfinished how many transfers are running or waiting */
@Composable
private fun TabIcon(tab: Tab, selected: Boolean, unfinished: Int) {
    val colors = MaterialTheme.colorScheme
    BadgedBox(
        badge = {
            if (tab == Tab.TRANSFERS && unfinished > 0) {
                Badge(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                    modifier = Modifier.testTag("transfers_badge").semantics {
                        contentDescription = "$unfinished unfinished"
                    },
                ) {
                    Text("$unfinished")
                }
            }
        },
    ) {
        // The label below says the same.
        Icon(
            tab.icon,
            contentDescription = null,
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** With a large font, a label can be wider than its tab. It would then break inside the word. */
@Composable
private fun TabLabel(tab: Tab, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = tab.label,
        fontFamily = UiFontFamily,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        color = if (selected) colors.onSurface else colors.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun FloatingNavDock(selected: Tab?, unfinished: Int, onSelect: (Tab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val isDark = colors.background.luminance() < 0.5f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .testTag("nav_bar"),
            shape = CircleShape,
            color = colors.surfaceContainer,
            border = BorderStroke(1.dp, colors.outline),
            shadowElevation = if (isDark) 6.dp else 4.dp,
            tonalElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tab.entries.forEach { tab ->
                    val isSelected = tab == selected
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .sizeIn(minWidth = 48.dp, minHeight = 52.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) palette.navActiveContainer else Color.Transparent)
                            .selectable(
                                selected = isSelected,
                                role = Role.Tab,
                                onClick = { onSelect(tab) },
                            )
                            .testTag(tab.tag)
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            TabIcon(tab, isSelected, unfinished)
                            TabLabel(tab, isSelected)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingNavRail(selected: Tab?, unfinished: Int, onSelect: (Tab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val railItemShape = RoundedCornerShape(20.dp)
    Surface(
        modifier = Modifier
            .padding(10.dp)
            .width(76.dp)
            .fillMaxHeight()
            .testTag("nav_rail"),
        shape = RoundedCornerShape(26.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 12.dp)
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Tab.entries.forEach { tab ->
                val isSelected = tab == selected
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 56.dp, minHeight = 56.dp)
                        .fillMaxWidth()
                        .clip(railItemShape)
                        .background(if (isSelected) palette.navActiveContainer else Color.Transparent)
                        .selectable(
                            selected = isSelected,
                            role = Role.Tab,
                            onClick = { onSelect(tab) },
                        )
                        .testTag(tab.tag)
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        TabIcon(tab, isSelected, unfinished)
                        TabLabel(tab, isSelected)
                    }
                }
            }
        }
    }
}
