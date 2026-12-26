package me.azraftaohid.miniclient.ui.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.TonalPillButton

/**
 * Stands in for a file that is not shown, and says why (`R-14`).
 *
 * @param isOpening whether the browser is about to open
 */
@Composable
internal fun OtherFileCard(
    name: String,
    file: OtherContent,
    isOpening: Boolean,
    onAcceptOffer: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState())) {
        ExpressiveCard(
            modifier = Modifier.fillMaxWidth().padding(16.dp).testTag("other_file_card"),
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
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (file.offer != null) {
                        PrimaryPillButton(
                            text = if (file.offer == PreviewOffer.PREVIEW_LARGE_PDF) "Preview anyway" else "Preview",
                            onClick = onAcceptOffer,
                            modifier = Modifier.testTag("preview_accept"),
                        )
                    }
                    TonalPillButton(
                        text = "Open in browser",
                        onClick = onOpenInBrowser,
                        enabled = !isOpening,
                        modifier = Modifier.testTag("open_in_browser"),
                    )
                    TonalPillButton(
                        text = "Download",
                        onClick = onDownload,
                        modifier = Modifier.testTag("other_file_download"),
                    )
                }
            }
        }
    }
}
