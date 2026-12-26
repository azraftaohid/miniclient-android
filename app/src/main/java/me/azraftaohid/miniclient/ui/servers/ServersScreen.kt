package me.azraftaohid.miniclient.ui.servers

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import me.azraftaohid.miniclient.core.Scheme
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.ui.common.CompactPillButton
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.StatusPill
import me.azraftaohid.miniclient.ui.common.TabScreen
import me.azraftaohid.miniclient.ui.common.TonalCircleIconButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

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
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                    PrimaryPillButton(
                        text = "Add server",
                        onClick = viewModel::addServer,
                        leadingIcon = Icons.Filled.Add,
                        modifier = Modifier.fillMaxWidth().testTag("add_server"),
                    )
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
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(
            painter = painterResource(R.drawable.img_endpoint_hero),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp)
                .clip(MaterialTheme.shapes.large)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large),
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
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    ExpressiveCard(
        onClick = { viewModel.openServer(server.id) },
        enabled = !isConnecting,
        borderColor = if (failure != null) palette.errorBorder else colors.outlineVariant,
        modifier = Modifier.fillMaxWidth().semantics { onClick(label = "Open", action = null) }.testTag("server_card"),
    ) {
        Column(Modifier.padding(start = 14.dp, top = 12.dp, end = 6.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ServerIcon(server)
                Column(
                    Modifier.weight(1f).padding(start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    OneLine(server.name, MaterialTheme.typography.titleMedium)
                    OneLine(
                        server.address.url,
                        MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                TonalCircleIconButton(
                    onClick = { viewModel.editServer(server.id) },
                    contentDescription = "Edit ${server.name}",
                    icon = Icons.Filled.Edit,
                )
                TonalCircleIconButton(
                    onClick = { viewModel.askToDelete(server.id) },
                    contentDescription = "Delete ${server.name}",
                    icon = Icons.Filled.Delete,
                )
            }
            ServerPills(server, Modifier.padding(start = 52.dp, top = 6.dp, end = 8.dp))
            if (isConnecting) {
                Row(
                    Modifier.padding(top = 8.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConnectingLabel(Modifier.weight(1f))
                    CompactPillButton(
                        text = "Stop",
                        onClick = viewModel::cancelConnection,
                        containerColor = colors.surfaceContainer,
                        contentColor = colors.onSurface,
                        borderColor = colors.outline,
                    )
                }
            }
            if (failure != null) {
                ServerErrorCard(
                    failure.error,
                    failure.address,
                    viewModel::updateToHttps,
                    Modifier.padding(top = 10.dp, end = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun ServerIcon(server: ServerProfile) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val (icon, tint) = when {
        server.address.scheme == Scheme.HTTPS && server.hasPinnedCertificate ->
            Icons.Filled.VerifiedUser to colors.tertiary
        server.address.scheme == Scheme.HTTPS ->
            Icons.Filled.Lock to colors.tertiary
        else ->
            Icons.Filled.CloudQueue to palette.fileIcon
    }
    Surface(
        modifier = Modifier.size(40.dp),
        shape = MaterialTheme.shapes.small,
        color = colors.surfaceContainer,
        contentColor = tint,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ServerPills(server: ServerProfile, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when {
            server.address.scheme == Scheme.HTTPS && server.hasPinnedCertificate -> StatusPill(
                text = "HTTPS · Pinned",
                containerColor = colors.tertiaryContainer,
                contentColor = colors.tertiary,
                borderColor = palette.verifiedBorder,
            )
            server.address.scheme == Scheme.HTTPS -> StatusPill(
                text = "HTTPS",
                containerColor = colors.tertiaryContainer,
                contentColor = colors.tertiary,
                borderColor = palette.verifiedBorder,
            )
            else -> StatusPill(
                text = "HTTP",
                containerColor = colors.surfaceContainer,
                contentColor = colors.onSurfaceVariant,
                borderColor = colors.outline,
            )
        }
        if (server.user.isNotEmpty()) {
            StatusPill(
                text = "@${server.user}",
                containerColor = colors.surfaceContainer,
                contentColor = colors.onSurface,
                borderColor = colors.outline,
                isMono = true,
                contentDescription = "User name ${server.user}",
            )
        }
    }
}

@Composable
private fun OneLine(text: String, style: TextStyle, color: Color = Color.Unspecified) {
    Text(text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun ConnectingLabel(modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(
            Modifier.size(20.dp),
            color = MaterialTheme.colorScheme.primary,
            strokeWidth = 2.dp,
        )
        Text("Connecting…", style = MaterialTheme.typography.bodyMedium)
    }
}
