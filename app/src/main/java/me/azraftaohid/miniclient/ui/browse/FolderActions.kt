package me.azraftaohid.miniclient.ui.browse

import android.content.ActivityNotFoundException
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.ArchiveFormat
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.ui.common.rememberDownloadNotice

internal val RemotePage.Folder.hasActions: Boolean
    get() = canUpload || canCreateFolder || archiveFormats.isNotEmpty()

/** The button that opens the list of everything the server allows in this folder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FolderActions(folder: RemotePage.Folder, viewModel: BrowseViewModel) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    val pickers = rememberPickers(folder.acceptedUploads, viewModel::upload)
    val sayDownloading = rememberDownloadNotice()
    FloatingActionButton({ isOpen = true }, Modifier.testTag("folder_actions")) {
        Icon(Icons.Filled.Add, contentDescription = "Folder actions")
    }
    if (!isOpen) return

    /** Closes the list first. */
    fun choose(action: () -> Unit): () -> Unit = {
        isOpen = false
        action()
    }
    ModalBottomSheet(onDismissRequest = { isOpen = false }, Modifier.testTag("folder_actions_sheet")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            if (folder.canUpload) {
                Action("Upload files", Icons.Filled.UploadFile, "upload_files", choose(pickers.pickFiles))
                pickers.pickMedia?.let {
                    Action(pickers.mediaLabel, Icons.Filled.AddPhotoAlternate, "upload_media", choose(it))
                }
                Action(
                    "New text or Markdown file", Icons.AutoMirrored.Filled.NoteAdd, "new_file",
                    choose(viewModel::createFile),
                )
            }
            if (folder.canCreateFolder) {
                Action("New folder", Icons.Filled.CreateNewFolder, "new_folder", choose(viewModel::askForNewFolder))
            }
            for (format in ArchiveFormat.entries.filter { it in folder.archiveFormats }) {
                Action(
                    "Download folder as .${format.extension}", Icons.Filled.FolderZip, "archive_${format.queryValue}",
                    choose {
                        viewModel.downloadArchive(format)
                        sayDownloading()
                    },
                    // The other two show whether they are complete (B-11).
                    note = "Errors on the server go unnoticed, because a .tar archive cannot be checked."
                        .takeIf { format == ArchiveFormat.TAR },
                )
            }
        }
    }
}

@Composable
private fun Action(label: String, icon: ImageVector, tag: String, onClick: () -> Unit, note: String? = null) {
    ListItem(
        supportingContent = note?.let { { Text(it, Modifier.testTag("${tag}_note")) } },
        leadingContent = { Icon(icon, contentDescription = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).testTag(tag),
    ) { Text(label) }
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
