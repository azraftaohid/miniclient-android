package me.azraftaohid.miniclient.ui.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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

/**
 * Stands in for a file that is not shown, and says why (`R-14`).
 *
 * @param isOpening whether the browser is about to open
 * @param onDownload null until the app can download files (S-21)
 */
@Composable
internal fun OtherFileCard(
    name: String,
    file: OtherContent,
    isOpening: Boolean,
    onAcceptOffer: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onDownload: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        ElevatedCard(
            Modifier.fillMaxWidth().padding(16.dp).testTag("other_file_card"),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(
                    listOfNotNull(file.size?.let(FileTypes::formatBytes), file.mimeType).joinToString(" • "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("other_file_facts"),
                )
                Text(
                    file.reason ?: "MiniClient cannot show this type of file.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("other_file_reason"),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (file.offer != null) {
                        Button(onAcceptOffer, Modifier.testTag("preview_accept")) {
                            Text(if (file.offer == PreviewOffer.PREVIEW_LARGE_PDF) "Preview anyway" else "Preview")
                        }
                    }
                    OutlinedButton(onOpenInBrowser, Modifier.testTag("open_in_browser"), enabled = !isOpening) {
                        Text("Open in browser")
                    }
                    OutlinedButton(onClick = { onDownload?.invoke() }, enabled = onDownload != null) { Text("Download") }
                }
            }
        }
    }
}
