package me.azraftaohid.miniclient.ui.transfers

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.ui.common.EmptyState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransfersScreen(viewModel: TransfersViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PassOn(viewModel)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                // With a large font, the buttons need most of the bar.
                title = { Text("Transfers", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = WindowInsets(0, 0, 0, 0),
                actions = {
                    if (state.hasUnfinished) {
                        TextButton(viewModel::cancelAll, Modifier.testTag("transfers_cancel_all")) { Text("Cancel all") }
                    }
                    if (state.hasEnded) {
                        TextButton(viewModel::clearFinished, Modifier.testTag("transfers_clear")) { Text("Clear finished") }
                    }
                },
            )
        },
    ) { padding ->
        val rows = state.rows
        when {
            // They are read in a moment.
            rows == null -> Unit
            rows.isEmpty() -> EmptyState(
                "No transfers", "Uploads and downloads appear here. Downloads are saved to Downloads/MiniClient.",
                Modifier.padding(padding),
            )
            else -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                    Filters(state.filter, viewModel::show)
                    TransferList(state.visible, viewModel)
                }
            }
        }
    }
}

@Composable
private fun Filters(selected: TransferFilter, onSelect: (TransferFilter) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TransferFilter.entries.forEach { filter ->
            FilterChip(
                selected = filter == selected,
                onClick = { onSelect(filter) },
                label = { Text(filter.label) },
                modifier = Modifier.testTag("transfer_filter_${filter.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun TransferList(rows: List<TransferRow>, viewModel: TransfersViewModel) {
    if (rows.isEmpty()) {
        Text(
            "No transfers of this kind.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(20.dp),
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag("transfers_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(rows, key = { it.item.id }) { TransferCard(it, viewModel) }
    }
}

@Composable
private fun TransferCard(row: TransferRow, viewModel: TransfersViewModel) {
    val item = row.item
    ElevatedCard(Modifier.fillMaxWidth().testTag("transfer_${item.name}"), shape = MaterialTheme.shapes.medium) {
        Column(
            Modifier.fillMaxWidth().padding(start = 14.dp, top = 11.dp, end = 6.dp, bottom = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                DirectionIcon(row.isDownload)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(row.status, row.server).joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("status_${item.name}"),
                    )
                }
                if (row.canRetry) {
                    IconButton({ viewModel.retry(item.id) }, Modifier.testTag("retry_${item.name}")) {
                        val label = if (item.state.isUnfinished) "Continue ${item.name} now" else "Retry ${item.name}"
                        Icon(Icons.Filled.Refresh, contentDescription = label)
                    }
                }
                if (row.canCancel) {
                    IconButton({ viewModel.cancel(item.id) }, Modifier.testTag("cancel_${item.name}")) {
                        Icon(Icons.Filled.Cancel, contentDescription = "Cancel ${item.name}")
                    }
                }
            }
            if (item.state.isActive) Progress(row.fraction)
            row.message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.run {
                        if (item.state == TransferState.FAILED) error else onSurfaceVariant
                    },
                    modifier = Modifier.padding(end = 8.dp).testTag("message_${item.name}"),
                )
            }
            if (item.state == TransferState.NEEDS_DECISION) Decision { viewModel.decide(item.id, it) }
            if (row.canOpen) {
                Buttons {
                    OutlinedButton({ viewModel.use(item, FileUse.OPEN) }, Modifier.testTag("open_${item.name}")) {
                        Text("Open")
                    }
                    OutlinedButton({ viewModel.use(item, FileUse.SHARE) }, Modifier.testTag("share_${item.name}")) {
                        Text("Share")
                    }
                }
            }
        }
    }
}

@Composable
private fun Progress(fraction: Float?) {
    val modifier = Modifier.fillMaxWidth().padding(end = 8.dp).testTag("transfer_progress")
    if (fraction == null) LinearProgressIndicator(modifier) else LinearProgressIndicator({ fraction }, modifier)
}

@Composable
private fun Decision(onDecide: (ExistingName) -> Unit) = Buttons {
    OutlinedButton({ onDecide(ExistingName.KEEP_BOTH) }) { Text("Keep both") }
    OutlinedButton({ onDecide(ExistingName.REPLACE) }) { Text("Replace") }
    OutlinedButton({ onDecide(ExistingName.SKIP) }) { Text("Skip") }
}

@Composable
private fun Buttons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) { content() }
}

@Composable
private fun DirectionIcon(isDownload: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isDownload) colors.primaryContainer else colors.secondaryContainer,
        contentColor = if (isDownload) colors.onPrimaryContainer else colors.onSecondaryContainer,
    ) {
        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
            Icon(
                if (isDownload) Icons.Filled.Download else Icons.Filled.Upload,
                contentDescription = if (isDownload) "Download" else "Upload",
                Modifier.size(22.dp),
            )
        }
    }
}

/** Gives a downloaded file to another app as soon as the user has asked for that. */
@Composable
private fun PassOn(viewModel: TransfersViewModel) {
    val request by viewModel.request.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(request) {
        request?.let {
            context.passOn(it)
            viewModel.finishRequest()
        }
    }
}

private fun Context.passOn(request: FileRequest) {
    fun say(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    val uri = request.uri?.toUri() ?: return say("This file is not in your Downloads any more.")
    val intent = when (request.use) {
        FileUse.OPEN -> Intent(Intent.ACTION_VIEW).setDataAndType(uri, request.mimeType)
        FileUse.SHARE -> Intent(Intent.ACTION_SEND).setType(request.mimeType).putExtra(Intent.EXTRA_STREAM, uri)
    }
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The permission covers the clip data, and not the extra.
    if (request.use == FileUse.SHARE) intent.clipData = ClipData.newRawUri(null, uri)
    try {
        startActivity(if (request.use == FileUse.SHARE) Intent.createChooser(intent, "Share file") else intent)
    } catch (_: ActivityNotFoundException) {
        say("This phone has no app for this type of file.")
    }
}
