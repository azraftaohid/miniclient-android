package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.ui.common.rememberBrowser

/**
 * Explains why there is no list of files (`OD-14`).
 *
 * @param onDownload null until the app can download files (S-21)
 */
@Composable
internal fun WebsiteCard(website: RemotePage.Website, onDownload: (() -> Unit)?) {
    val openInBrowser = rememberBrowser()
    ModeCard("Website", "website_card") {
        Text(
            "The server shows its own web page here instead of a list of files.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { openInBrowser(website.url) }) { Text("Open in browser") }
            OutlinedButton(onClick = { onDownload?.invoke() }, enabled = onDownload != null) { Text("Download page") }
        }
    }
}

/**
 * The server shares only this file, or its address leads to it (`PROT-04`).
 *
 * @param onDownload null until the app can download files (S-21)
 */
@Composable
internal fun SingleFileCard(file: RemotePage.SingleFile, onPreview: () -> Unit, onDownload: (() -> Unit)?) {
    ModeCard("Single file", "single_file_card") {
        Text(file.name, style = MaterialTheme.typography.titleSmall)
        Text(
            listOfNotNull(file.size?.let(FileTypes::formatBytes), FileTypes.mimeType(file.name, file.contentType))
                .joinToString(" • "),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "This address leads to one file and not to a folder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onPreview, Modifier.testTag("single_file_preview")) { Text("Preview") }
            OutlinedButton(onClick = { onDownload?.invoke() }, enabled = onDownload != null) { Text("Download") }
        }
    }
}

@Composable
private fun ModeCard(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth().padding(16.dp).testTag(tag), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
