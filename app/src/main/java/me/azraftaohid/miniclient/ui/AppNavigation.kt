package me.azraftaohid.miniclient.ui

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
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import me.azraftaohid.miniclient.AppGraph
import me.azraftaohid.miniclient.ui.browse.BrowseScreen
import me.azraftaohid.miniclient.ui.browse.BrowseViewModel
import me.azraftaohid.miniclient.ui.servers.ServersScreen
import me.azraftaohid.miniclient.ui.servers.ServersViewModel
import me.azraftaohid.miniclient.ui.settings.SettingsScreen
import me.azraftaohid.miniclient.ui.settings.SettingsViewModel
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.transfers.TransfersScreen

/** A place in the app. It carries only server IDs, paths and draft IDs, because Android saves it to disk. */
sealed interface Route

@Serializable
data object ServersRoute : Route

/** @property serverId the open server, or null if there is none */
@Serializable
data class BrowseRoute(val serverId: String? = null) : Route

@Serializable
data object TransfersRoute : Route

@Serializable
data object SettingsRoute : Route

private enum class Tab(val label: String, val icon: ImageVector, val route: Route, val tag: String) {
    SERVERS("Servers", Icons.Filled.CloudQueue, ServersRoute, "nav_servers"),
    BROWSE("Browse", Icons.Filled.FolderOpen, BrowseRoute(), "nav_browse"),
    TRANSFERS("Transfers", Icons.Filled.SwapVert, TransfersRoute, "nav_transfers"),
    SETTINGS("Settings", Icons.Filled.Settings, SettingsRoute, "nav_settings"),
}

/** The whole app. Everything below it gets what it needs from [graph] through this file. */
@Composable
fun MiniClientUi(graph: AppGraph) {
    val app = viewModel { AppViewModel(graph.settings) }
    val theme by app.theme.collectAsStateWithLifecycle()
    // Waiting for the setting avoids a flash in the wrong colors.
    theme?.let { MiniClientTheme(it) { AppNavigation(graph) } }
}

@Composable
private fun AppNavigation(graph: AppGraph) {
    val navController = rememberNavController()
    val entry by navController.currentBackStackEntryAsState()
    val selected = Tab.entries.find { entry?.destination?.hasRoute(it.route::class) == true }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        Scaffold(
            // The keyboard only covers the content, not the bar.
            contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime),
            bottomBar = { if (!useRail) TabBar(selected, navController::open) },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (useRail) TabRail(selected, navController::open)
                Box(Modifier.weight(1f).fillMaxSize().imePadding()) { Screens(navController, graph) }
            }
        }
    }
}

@Composable
private fun Screens(navController: NavHostController, graph: AppGraph) {
    NavHost(navController, startDestination = ServersRoute) {
        composable<ServersRoute> {
            val viewModel = viewModel {
                val remover = graph.serverRemover
                ServersViewModel(
                    graph.servers, graph.passwords, graph.connector,
                    remover::forgetClient, remover::belongingsOf, remover::remove,
                )
            }
            ServersScreen(viewModel, onOpen = navController::openServer)
        }
        composable<BrowseRoute> { entry ->
            val serverId = entry.toRoute<BrowseRoute>().serverId
            BrowseScreen(viewModel { BrowseViewModel(serverId, graph.servers, graph.passwords, graph.connector) })
        }
        composable<TransfersRoute> { TransfersScreen() }
        composable<SettingsRoute> { SettingsScreen(viewModel { SettingsViewModel(graph.settings, graph.servers) }) }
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

@Composable
private fun TabBar(selected: Tab?, onSelect: (Tab) -> Unit) {
    NavigationBar(Modifier.testTag("nav_bar")) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                // The label below says the same.
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.label) },
                modifier = Modifier.testTag(tab.tag),
            )
        }
    }
}

@Composable
private fun TabRail(selected: Tab?, onSelect: (Tab) -> Unit) {
    NavigationRail(Modifier.testTag("nav_rail"), windowInsets = WindowInsets(0, 0, 0, 0)) {
        Tab.entries.forEach { tab ->
            NavigationRailItem(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                icon = { Icon(tab.icon, contentDescription = null) },
                label = { Text(tab.label) },
                modifier = Modifier.testTag(tab.tag),
            )
        }
    }
}
