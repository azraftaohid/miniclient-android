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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.transfers.ExistingName
import me.azraftaohid.miniclient.transfers.TransferState
import me.azraftaohid.miniclient.ui.common.CompactPillButton
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.TonalCircleIconButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.UiFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransfersScreen(viewModel: TransfersViewModel, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    PassOn(viewModel)
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                // With a large font, the buttons need most of the bar.
                title = {
                    Text(
                        "Transfers",
                        style = MaterialTheme.typography.headlineMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    scrolledContainerColor = colors.background,
                ),
                windowInsets = WindowInsets(0, 0, 0, 0),
                actions = {
                    if (state.hasUnfinished) {
                        TextButton(
                            onClick = viewModel::cancelAll,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("transfers_cancel_all"),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
                        ) { Text("Cancel all") }
                    }
                    if (state.hasEnded) {
                        TextButton(
                            onClick = viewModel::clearFinished,
                            modifier = Modifier.heightIn(min = 48.dp).testTag("transfers_clear"),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface),
                        ) { Text("Clear finished") }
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
                "No transfers",
                "Uploads and downloads appear here. Downloads are saved to Downloads/MiniClient.",
                Modifier.padding(padding),
                icon = Icons.Filled.SwapVert,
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
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TransferFilter.entries.forEach { filter ->
            val isSelected = filter == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(filter) },
                label = { Text(filter.label) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = colors.primary,
                    selectedLabelColor = colors.onPrimary,
                    containerColor = colors.surfaceContainerLow,
                    labelColor = colors.onSurfaceVariant,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = colors.outline,
                    selectedBorderColor = colors.primary,
                    borderWidth = 1.dp,
                    selectedBorderWidth = 1.dp,
                ),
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
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val isDark = colors.background.luminance() < 0.5f
    val borderColor = when (item.state) {
        TransferState.FAILED -> palette.errorBorder
        TransferState.NEEDS_DECISION -> colors.outline
        else -> colors.outlineVariant
    }
    val statusColor = when (item.state) {
        TransferState.NEEDS_DECISION -> if (isDark) colors.onPrimaryContainer else colors.secondary
        TransferState.FAILED -> colors.error
        else -> colors.onSurfaceVariant
    }
    val isHighlightedStatus = item.state == TransferState.NEEDS_DECISION || item.state == TransferState.FAILED
    val hasTrailingIcons = row.canRetry || row.canCancel || row.canOpen
    val isDecision = item.state == TransferState.NEEDS_DECISION
    val contentEndPadding = if (hasTrailingIcons) 8.dp else 0.dp
    ExpressiveCard(
        modifier = Modifier.fillMaxWidth().testTag("transfer_${item.name}"),
        borderColor = borderColor,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(
                start = 14.dp,
                top = 12.dp,
                end = if (hasTrailingIcons) 6.dp else 14.dp,
                bottom = if (isDecision) 4.dp else 12.dp,
            ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DirectionIcon(row.isDownload, item.state)
                Column(
                    Modifier.weight(1f).padding(start = 12.dp, end = if (hasTrailingIcons) 6.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        item.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        row.status,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = if (isHighlightedStatus) FontWeight.Medium else FontWeight.Normal,
                        ),
                        color = statusColor,
                        modifier = Modifier.testTag("status_${item.name}"),
                    )
                    row.meta?.let { meta ->
                        Text(
                            meta,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = UiFontFamily,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp,
                            ),
                            color = colors.onSurfaceVariant.copy(alpha = 0.82f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("meta_${item.name}"),
                        )
                    }
                }
                if (row.canOpen) {
                    TonalCircleIconButton(
                        onClick = { viewModel.use(item, FileUse.OPEN) },
                        contentDescription = "Open ${item.name}",
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        modifier = Modifier.testTag("open_${item.name}"),
                        containerColor = colors.primaryContainer,
                        contentColor = colors.onPrimaryContainer,
                        borderColor = palette.primaryBorder,
                    )
                    TonalCircleIconButton(
                        onClick = { viewModel.use(item, FileUse.SHARE) },
                        contentDescription = "Share ${item.name}",
                        icon = Icons.Filled.Share,
                        modifier = Modifier.testTag("share_${item.name}"),
                    )
                }
                if (row.canRetry) {
                    val label = if (item.state.isUnfinished) "Continue ${item.name} now" else "Retry ${item.name}"
                    TonalCircleIconButton(
                        onClick = { viewModel.retry(item.id) },
                        contentDescription = label,
                        icon = Icons.Filled.Refresh,
                        modifier = Modifier.testTag("retry_${item.name}"),
                    )
                }
                if (row.canCancel) {
                    TonalCircleIconButton(
                        onClick = { viewModel.cancel(item.id) },
                        contentDescription = "Cancel ${item.name}",
                        icon = Icons.Filled.Close,
                        modifier = Modifier.testTag("cancel_${item.name}"),
                    )
                }
            }
            if (item.state.isActive) {
                Spacer(Modifier.height(8.dp))
                Progress(row.fraction, Modifier.padding(end = contentEndPadding))
            }
            row.message?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.state == TransferState.FAILED) colors.error else colors.onSurfaceVariant,
                    modifier = Modifier.padding(end = contentEndPadding).testTag("message_${item.name}"),
                )
            }
            if (isDecision) {
                Spacer(Modifier.height(2.dp))
                Decision(item.name, Modifier.padding(end = contentEndPadding)) { viewModel.decide(item.id, it) }
            }
        }
    }
}

@Composable
private fun Progress(fraction: Float?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val barModifier = modifier.fillMaxWidth().height(8.dp).clip(CircleShape).testTag("transfer_progress")
    if (fraction == null) {
        LinearProgressIndicator(
            modifier = barModifier,
            color = colors.primary,
            trackColor = colors.surfaceContainerHigh,
        )
    } else {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = barModifier,
            color = colors.primary,
            trackColor = colors.surfaceContainerHigh,
        )
    }
}

@Composable
private fun Decision(itemName: String, modifier: Modifier = Modifier, onDecide: (ExistingName) -> Unit) =
    Buttons(modifier) {
        val colors = MaterialTheme.colorScheme
        val palette = MiniClientTheme.palette
        val pillTextStyle = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp)
        val pillPadding = PaddingValues(horizontal = 14.dp, vertical = 5.dp)
        CompactPillButton(
            text = "Keep both",
            onClick = { onDecide(ExistingName.KEEP_BOTH) },
            modifier = Modifier.testTag("decide_keep_both_$itemName"),
            containerColor = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            borderColor = palette.primaryBorder,
            minVisualHeight = 32.dp,
            textStyle = pillTextStyle,
            contentPadding = pillPadding,
        )
        CompactPillButton(
            text = "Replace",
            onClick = { onDecide(ExistingName.REPLACE) },
            modifier = Modifier.testTag("decide_replace_$itemName"),
            containerColor = colors.surfaceContainer,
            contentColor = colors.onSurface,
            borderColor = colors.outline,
            minVisualHeight = 32.dp,
            textStyle = pillTextStyle,
            contentPadding = pillPadding,
        )
        CompactPillButton(
            text = "Skip",
            onClick = { onDecide(ExistingName.SKIP) },
            modifier = Modifier.testTag("decide_skip_$itemName"),
            containerColor = colors.surfaceContainer,
            contentColor = colors.onSurface,
            borderColor = colors.outline,
            minVisualHeight = 32.dp,
            textStyle = pillTextStyle,
            contentPadding = pillPadding,
        )
    }

@Composable
private fun Buttons(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) { content() }
}

@Composable
private fun DirectionIcon(isDownload: Boolean, state: TransferState) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val description = when (state) {
        TransferState.COMPLETED -> if (isDownload) "Completed download" else "Completed upload"
        TransferState.FAILED -> if (isDownload) "Failed download" else "Failed upload"
        else -> if (isDownload) "Download" else "Upload"
    }
    Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
        when (state) {
            TransferState.COMPLETED -> Icon(
                Icons.Filled.CheckCircle,
                contentDescription = description,
                tint = colors.tertiary,
                modifier = Modifier.size(28.dp),
            )
            TransferState.FAILED -> Icon(
                Icons.Filled.Warning,
                contentDescription = description,
                tint = colors.error,
                modifier = Modifier.size(26.dp),
            )
            else -> Surface(
                modifier = Modifier.size(38.dp),
                shape = CircleShape,
                color = if (state.isActive) colors.primaryContainer else colors.surfaceContainer,
                contentColor = if (state.isActive) colors.primary else palette.fileIcon,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (isDownload) Icons.Filled.Download else Icons.Filled.Upload,
                        contentDescription = description,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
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
