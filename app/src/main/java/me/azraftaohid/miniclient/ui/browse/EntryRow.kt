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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.core.ViewerKind
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.ui.common.GroupPosition
import me.azraftaohid.miniclient.ui.common.GroupedSheetItem
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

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
    size: String?,
    onClick: () -> Unit,
    onCopyLink: () -> Unit,
    onEdit: (() -> Unit)?,
    onDownload: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    GroupedSheetItem(
        position = position,
        dividerIndentStart = 62.dp,
        dividerIndentEnd = 14.dp,
        modifier = modifier.fillMaxWidth().testTag("entry_${entry.name}"),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Open", onClick = onClick)
                .heightIn(min = 56.dp)
                .padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val kind = remember(entry) { if (entry.isFolder) null else FileTypes.viewerKind(entry.name) }
            KindIcon(kind)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Name(entry)
                val facts = listOfNotNull(size, entry.modified, entry.symlinkTarget?.let { "-> $it" })
                if (facts.isNotEmpty()) {
                    Text(
                        facts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            EntryMenu(entry.name, onCopyLink, onEdit, onDownload, onDelete)
        }
    }
}

@Composable
private fun EntryMenu(
    name: String,
    onCopyLink: () -> Unit,
    onEdit: (() -> Unit)?,
    onDownload: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    var isOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        IconButton({ isOpen = true }, Modifier.testTag("menu_$name")) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Actions for $name")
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
private fun Name(entry: RemoteEntry) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            entry.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (entry.isFolder) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (entry.isSymlink) {
            Icon(
                Icons.Filled.Link,
                contentDescription = "Symlink",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

/** @param kind null for folders */
@Composable
private fun KindIcon(kind: ViewerKind?) {
    val palette = MiniClientTheme.palette
    val container = if (kind == null) palette.folderContainer else palette.fileContainer
    val content = if (kind == null) palette.folderIcon else palette.fileIcon
    Surface(shape = MaterialTheme.shapes.small, color = container, contentColor = content) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
            Icon(kind.icon, contentDescription = if (kind == null) "Folder" else "File", Modifier.size(19.dp))
        }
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
