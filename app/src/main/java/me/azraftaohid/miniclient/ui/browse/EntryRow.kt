package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.ViewerKind
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.ui.common.GroupPosition
import me.azraftaohid.miniclient.ui.common.GroupedSheetItem
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

private data class RowMetrics(
    val cornerRadius: Dp,
    val dividerIndentStart: Dp,
    val minHeight: Dp,
    val startPadding: Dp,
    val verticalPadding: Dp,
    val endPadding: Dp,
    val spacing: Dp,
    val menuIconSize: Dp,
)

private fun BrowseDensity.metrics(): RowMetrics = when (this) {
    BrowseDensity.COMPACT -> RowMetrics(
        cornerRadius = 18.dp,
        dividerIndentStart = 44.dp,
        minHeight = 52.dp,
        startPadding = 12.dp,
        verticalPadding = 2.dp,
        endPadding = 2.dp,
        spacing = 12.dp,
        menuIconSize = 20.dp,
    )
    BrowseDensity.DEFAULT -> RowMetrics(
        cornerRadius = 24.dp,
        dividerIndentStart = 56.dp,
        minHeight = 54.dp,
        startPadding = 16.dp,
        verticalPadding = 8.dp,
        endPadding = 4.dp,
        spacing = 16.dp,
        menuIconSize = 24.dp,
    )
    BrowseDensity.COMFORTABLE -> RowMetrics(
        cornerRadius = 24.dp,
        dividerIndentStart = 72.dp,
        minHeight = 76.dp,
        startPadding = 16.dp,
        verticalPadding = 12.dp,
        endPadding = 4.dp,
        spacing = 16.dp,
        menuIconSize = 24.dp,
    )
}

/**
 * @param size null if it is not known
 * @param onEdit null if this is not a text file, or the server does not accept uploads here
 * @param onDownload null for folders. An open folder can be downloaded as an archive.
 * @param onDelete null if the server does not allow it
 */
@Composable
internal fun EntryRow(
    entry: RemoteEntry,
    position: GroupPosition,
    density: BrowseDensity,
    size: String?,
    onClick: () -> Unit,
    onCopyLink: () -> Unit,
    onEdit: (() -> Unit)?,
    onDownload: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val metrics = density.metrics()
    EntryRowLayout(
        entry = entry,
        position = position,
        density = density,
        metrics = metrics,
        size = size,
        onClick = onClick,
        isDecorative = false,
        modifier = modifier.testTag("entry_${entry.name}"),
        trailing = { EntryMenu(entry.name, metrics.menuIconSize, onCopyLink, onEdit, onDownload, onDelete) },
    )
}

/** Non-interactive preview of [EntryRow] rendered at real scale for the Settings density picker. */
@Composable
internal fun EntryRowPreview(
    entry: RemoteEntry,
    position: GroupPosition,
    density: BrowseDensity,
    size: String?,
    modifier: Modifier = Modifier,
) {
    val metrics = density.metrics()
    EntryRowLayout(
        entry = entry,
        position = position,
        density = density,
        metrics = metrics,
        size = size,
        onClick = null,
        isDecorative = true,
        modifier = modifier,
        trailing = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.MoreVert,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(metrics.menuIconSize),
                )
            }
        },
    )
}

@Composable
private fun EntryRowLayout(
    entry: RemoteEntry,
    position: GroupPosition,
    density: BrowseDensity,
    metrics: RowMetrics,
    size: String?,
    onClick: (() -> Unit)?,
    isDecorative: Boolean,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    GroupedSheetItem(
        position = position,
        cornerRadius = metrics.cornerRadius,
        dividerIndentStart = metrics.dividerIndentStart,
        dividerIndentEnd = 14.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        val clickModifier = if (onClick != null) Modifier.clickable(onClickLabel = "Open", onClick = onClick) else Modifier
        Row(
            Modifier
                .fillMaxWidth()
                .then(clickModifier)
                .heightIn(min = metrics.minHeight)
                .padding(
                    start = metrics.startPadding,
                    top = metrics.verticalPadding,
                    end = metrics.endPadding,
                    bottom = metrics.verticalPadding,
                ),
            horizontalArrangement = Arrangement.spacedBy(metrics.spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val kind = remember(entry) { if (entry.isFolder) null else FileTypes.viewerKind(entry.name) }
            KindIcon(kind, density, isDecorative)
            if (density == BrowseDensity.COMPACT) {
                Name(entry, density, isDecorative, Modifier.weight(1f))
                val inlineMeta = size ?: entry.modified
                if (inlineMeta != null) {
                    Text(
                        inlineMeta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 112.dp),
                    )
                }
            } else {
                val textSpacing = if (density == BrowseDensity.COMFORTABLE) 4.dp else 2.dp
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(textSpacing)) {
                    Name(entry, density, isDecorative)
                    val facts = listOfNotNull(size, entry.modified, entry.symlinkTarget?.let { "-> $it" })
                    if (facts.isNotEmpty()) {
                        val subtitleStyle = if (density == BrowseDensity.COMFORTABLE) {
                            MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.sp)
                        } else {
                            MaterialTheme.typography.bodySmall
                        }
                        Text(
                            facts.joinToString(" · "),
                            style = subtitleStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            trailing()
        }
    }
}

@Composable
private fun EntryMenu(
    name: String,
    iconSize: Dp,
    onCopyLink: () -> Unit,
    onEdit: (() -> Unit)?,
    onDownload: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    var isOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        IconButton({ isOpen = true }, Modifier.testTag("menu_$name")) {
            Icon(
                Icons.Filled.MoreVert,
                contentDescription = "Actions for $name",
                modifier = Modifier.size(iconSize),
            )
        }
        DropdownMenu(
            expanded = isOpen,
            onDismissRequest = { isOpen = false },
            shape = MaterialTheme.shapes.medium,
            containerColor = colors.surfaceContainer,
        ) {
            if (onEdit != null) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    onClick = {
                        isOpen = false
                        onEdit()
                    },
                    modifier = Modifier.testTag("edit_$name"),
                )
            }
            if (onDownload != null) {
                DropdownMenuItem(
                    text = { Text("Download") },
                    leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                    onClick = {
                        isOpen = false
                        onDownload()
                    },
                    modifier = Modifier.testTag("download_$name"),
                )
            }
            DropdownMenuItem(
                text = { Text("Copy link") },
                leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                onClick = {
                    isOpen = false
                    onCopyLink()
                },
            )
            if (onDelete != null) {
                DropdownMenuItem(
                    text = { Text("Delete", color = colors.error) },
                    leadingIcon = {
                        Icon(Icons.Filled.Delete, contentDescription = null, tint = colors.error)
                    },
                    onClick = {
                        isOpen = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun Name(
    entry: RemoteEntry,
    density: BrowseDensity,
    isDecorative: Boolean,
    modifier: Modifier = Modifier,
) {
    val style = when (density) {
        BrowseDensity.COMPACT -> MaterialTheme.typography.titleSmall.copy(fontSize = 13.5.sp, lineHeight = 18.sp)
        BrowseDensity.DEFAULT -> MaterialTheme.typography.titleSmall
        BrowseDensity.COMFORTABLE -> MaterialTheme.typography.titleMedium
    }
    val maxLines = if (density == BrowseDensity.COMFORTABLE) 2 else 1
    val symlinkSize = if (density == BrowseDensity.COMPACT) 13.dp else 14.dp
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            entry.name,
            style = style,
            fontWeight = if (entry.isFolder) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (entry.isSymlink) {
            Icon(
                Icons.Filled.Link,
                contentDescription = if (isDecorative) null else "Symlink",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(symlinkSize),
            )
        }
    }
}

/** @param kind null for folders */
@Composable
private fun KindIcon(kind: ViewerKind?, density: BrowseDensity, isDecorative: Boolean) {
    val palette = MiniClientTheme.palette
    val tint = if (kind == null) palette.folderIcon else palette.fileIcon
    val description = if (isDecorative) null else if (kind == null) "Folder" else "File"
    if (density == BrowseDensity.COMFORTABLE) {
        val colors = MaterialTheme.colorScheme
        val isDark = colors.background.luminance() < 0.5f
        val containerColor = when {
            kind != null -> colors.surfaceContainer
            isDark -> colors.primaryContainer
            else -> colors.secondaryContainer
        }
        Surface(
            modifier = Modifier.size(40.dp),
            shape = RoundedCornerShape(12.dp),
            color = containerColor,
            contentColor = tint,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = kind.icon,
                    contentDescription = description,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    } else {
        val iconSize = if (density == BrowseDensity.COMPACT) 20.dp else 24.dp
        Icon(
            imageVector = kind.icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

private val ViewerKind?.icon: ImageVector
    get() = when (this) {
        null -> Icons.Filled.Folder
        ViewerKind.MARKDOWN -> Icons.Filled.Description
        ViewerKind.TEXT -> Icons.Filled.Code
        ViewerKind.IMAGE -> Icons.Filled.Image
        ViewerKind.PDF -> Icons.Filled.PictureAsPdf
        ViewerKind.MEDIA -> Icons.Filled.AudioFile
        ViewerKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
