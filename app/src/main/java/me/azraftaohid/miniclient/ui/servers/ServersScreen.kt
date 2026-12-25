package me.azraftaohid.miniclient.ui.servers

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.R
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.TabScreen
import me.azraftaohid.miniclient.ui.theme.JetBrainsMonoFontFamily

/** @param onOpen shows a server that has just been connected */
@Composable
fun ServersScreen(viewModel: ServersViewModel, onOpen: (serverId: String) -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    state.connectedId?.let { id ->
        LaunchedEffect(id) {
            viewModel.onServerOpened()
            onOpen(id)
        }
    }
    // Another tab must not be replaced by a connection that succeeds later.
    val activity = LocalActivity.current
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.cancelConnection() }
    }
    BackHandler(enabled = state.form != null) { viewModel.closeForm() }

    TabScreen("Servers", modifier) { padding ->
        state.servers?.let { ServerList(it, state, viewModel, Modifier.padding(padding)) }
    }
    state.question?.let {
        ConnectionQuestion(it, viewModel::accept, viewModel::enterPassword, viewModel::cancelConnection)
    }
    state.deleting?.let { (server, belongings) ->
        DeleteServerDialog(server, belongings, viewModel::deleteServer, viewModel::keepServer)
    }
}

@Composable
private fun ServerList(
    servers: List<ServerProfile>,
    state: ServersState,
    viewModel: ServersViewModel,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val form = state.form
    // Edit is next to a server that can be far down the list.
    if (form != null) LaunchedEffect(form.serverId) { listState.animateScrollToItem(0) }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("server_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (form != null) {
                item("form") {
                    ServerFormCard(
                        form,
                        isConnecting = state.connecting?.isForm == true,
                        failure = state.failure?.takeIf { it.source.isForm },
                        viewModel,
                    )
                }
            } else {
                if (servers.isEmpty()) item("welcome") { Welcome() }
                item("add") {
                    Button(viewModel::addServer, Modifier.fillMaxWidth().testTag("add_server")) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text("Add server", Modifier.padding(start = 8.dp))
                    }
                }
            }
            items(servers, key = { it.id }) { server ->
                ServerCard(
                    server,
                    isConnecting = state.connecting?.let { !it.isForm && it.serverId == server.id } == true,
                    failure = state.failure?.takeIf { !it.source.isForm && it.source.serverId == server.id },
                    viewModel,
                )
            }
        }
    }
}

@Composable
private fun Welcome() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Image(
            painter = painterResource(R.drawable.img_endpoint_hero),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().height(152.dp).clip(MaterialTheme.shapes.large),
        )
        Text("No servers yet", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Add the address of a miniserve server to browse its files.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ServerCard(
    server: ServerProfile,
    isConnecting: Boolean,
    failure: ConnectionFailure?,
    viewModel: ServersViewModel,
) {
    ElevatedCard(
        onClick = { viewModel.openServer(server.id) },
        enabled = !isConnecting,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().semantics { onClick(label = "Open", action = null) }.testTag("server_card"),
    ) {
        Column(Modifier.padding(start = 18.dp, top = 10.dp, end = 8.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    OneLine(server.name, MaterialTheme.typography.titleMedium)
                    OneLine(
                        server.address.url,
                        MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    )
                    if (server.user.isNotEmpty()) UserBadge(server.user)
                }
                IconButton(onClick = { viewModel.editServer(server.id) }) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit ${server.name}")
                }
                IconButton(onClick = { viewModel.askToDelete(server.id) }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete ${server.name}")
                }
            }
            if (isConnecting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ConnectingLabel(Modifier.weight(1f))
                    TextButton(viewModel::cancelConnection) { Text("Stop") }
                }
            }
            if (failure != null) {
                ServerErrorCard(
                    failure.error,
                    failure.address,
                    viewModel::updateToHttps,
                    Modifier.padding(top = 8.dp, end = 10.dp, bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun OneLine(text: String, style: TextStyle) {
    Text(text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun UserBadge(user: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Filled.Person,
            contentDescription = "User name",
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(16.dp),
        )
        OneLine(user, MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun ConnectingLabel(modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text("Connecting…", style = MaterialTheme.typography.bodyMedium)
    }
}
