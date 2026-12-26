package me.azraftaohid.miniclient.ui.browse

import android.content.ActivityNotFoundException
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.rememberDownloadNotice
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

internal val RemotePage.Folder.hasActions: Boolean
    get() = canUpload || canCreateFolder || archiveFormats.isNotEmpty()

private class ActionTile(
    val label: String,
    val subtitle: String,
    val icon: ImageVector,
    val tag: String,
    val isAccent: Boolean,
    val onClick: () -> Unit,
)

/** The button that opens the list of everything the server allows in this folder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderActions(folder: RemotePage.Folder, viewModel: BrowseViewModel) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val pickers = rememberPickers(folder.acceptedUploads, viewModel::upload)
    val sayDownloading = rememberDownloadNotice()
    val colors = MaterialTheme.colorScheme
    FloatingActionButton(
        onClick = { isOpen = true },
        shape = MaterialTheme.shapes.medium,
        containerColor = colors.primary,
        contentColor = colors.onPrimary,
        modifier = Modifier.testTag("folder_actions"),
    ) {
        Icon(Icons.Filled.Add, contentDescription = "Folder actions")
    }
    if (!isOpen) return

    /** Closes the list first. */
    fun choose(action: () -> Unit): () -> Unit = {
        isOpen = false
        action()
    }
    val tiles = buildList {
        if (folder.canUpload) {
            add(
                ActionTile(
                    label = "Upload files",
                    subtitle = "Documents & archives",
                    icon = Icons.Filled.UploadFile,
                    tag = "upload_files",
                    isAccent = true,
                    onClick = choose(pickers.pickFiles),
                ),
            )
            pickers.pickMedia?.let { pickMedia ->
                add(
                    ActionTile(
                        label = pickers.mediaLabel,
                        subtitle = "Photos & media",
                        icon = Icons.Filled.AddPhotoAlternate,
                        tag = "upload_media",
                        isAccent = false,
                        onClick = choose(pickMedia),
                    ),
                )
            }
            add(
                ActionTile(
                    label = "New text file",
                    subtitle = "Text or Markdown",
                    icon = Icons.AutoMirrored.Filled.NoteAdd,
                    tag = "new_file",
                    isAccent = false,
                    onClick = choose(viewModel::createFile),
                ),
            )
        }
        if (folder.canCreateFolder) {
            add(
                ActionTile(
                    label = "New folder",
                    subtitle = "Create directory",
                    icon = Icons.Filled.CreateNewFolder,
                    tag = "new_folder",
                    isAccent = true,
                    onClick = choose(viewModel::askForNewFolder),
                ),
            )
        }
    }
    val archives = ArchiveFormat.entries.filter { it in folder.archiveFormats }

    ModalBottomSheet(
        onDismissRequest = { isOpen = false },
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = colors.surfaceContainer,
        modifier = Modifier.testTag("folder_actions_sheet"),
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Folder actions", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text(
                    "/${folder.path.encode()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (tiles.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    tiles.chunked(2).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            row.forEach { tile ->
                                ActionTileCard(tile, Modifier.weight(1f).fillMaxHeight())
                            }
                        }
                    }
                }
            }
            if (archives.isNotEmpty()) {
                ArchiveSection(archives) { format ->
                    choose {
                        viewModel.downloadArchive(format)
                        sayDownloading()
                    }()
                }
            }
        }
    }
}

@Composable
private fun ActionTileCard(tile: ActionTile, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val iconContainer = if (tile.isAccent) colors.primaryContainer else colors.surfaceContainer
    val iconTint = if (tile.isAccent) colors.primary else palette.fileIcon
    ExpressiveCard(
        onClick = tile.onClick,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.heightIn(min = 68.dp).testTag(tile.tag),
    ) {
        Column(
            Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(34.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = iconContainer,
                    contentColor = iconTint,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(tile.icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
                Text(
                    tile.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                tile.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ArchiveSection(archives: List<ArchiveFormat>, onDownload: (ArchiveFormat) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val isDark = colors.background.luminance() < 0.5f
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "DOWNLOAD FOLDER ARCHIVE",
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        ExpressiveCard(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
            Column {
                archives.forEachIndexed { index, format ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                    val tag = "archive_${format.queryValue}"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clickable(role = Role.Button, onClick = { onDownload(format) })
                            .testTag(tag)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            modifier = Modifier.size(32.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = colors.surfaceContainer,
                            contentColor = palette.fileIcon,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Download folder as .${format.extension}",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            // The other two show whether they are complete (B-11).
                            if (format == ArchiveFormat.TAR) {
                                Text(
                                    "Errors on the server go unnoticed, because a .tar archive cannot be checked.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isDark) colors.onPrimaryContainer else colors.secondary,
                                    modifier = Modifier.testTag("${tag}_note"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** @property pickMedia null if the server accepts neither images nor videos */
private class Pickers(val pickFiles: () -> Unit, val pickMedia: (() -> Unit)?, val mediaLabel: String)

/** @param accepted see [RemotePage.Folder.acceptedUploads] */
@Composable
private fun rememberPickers(accepted: List<String>, onChosen: (List<String>) -> Unit): Pickers {
    val context = LocalContext.current
    val types = remember(accepted) {
        UploadTypes.of(accepted, MimeTypeMap.getSingleton()::getMimeTypeFromExtension)
    }
    val use = { files: List<Uri> -> onChosen(files.map(Uri::toString)) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), use)
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), use)

    fun open(launch: () -> Unit): () -> Unit = {
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "This phone has no app for choosing files.", Toast.LENGTH_LONG).show()
        }
    }
    val (mediaType, mediaLabel) = when (types.media) {
        MediaChoice.IMAGES -> ActivityResultContracts.PickVisualMedia.ImageOnly to "Upload photos"
        MediaChoice.VIDEOS -> ActivityResultContracts.PickVisualMedia.VideoOnly to "Upload videos"
        MediaChoice.BOTH, null ->
            ActivityResultContracts.PickVisualMedia.ImageAndVideo to "Upload photos and videos"
    }
    return Pickers(
        pickFiles = open { files.launch(types.documents.toTypedArray()) },
        pickMedia = types.media?.let { open { media.launch(PickVisualMediaRequest(mediaType)) } },
        mediaLabel,
    )
}
