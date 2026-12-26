package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.FileTypes
import me.azraftaohid.miniclient.files.RemotePage
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.StatusPill
import me.azraftaohid.miniclient.ui.common.TonalPillButton
import me.azraftaohid.miniclient.ui.common.rememberBrowser
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

/** Explains why there is no list of files (`OD-14`). */
@Composable
internal fun WebsiteCard(website: RemotePage.Website, onDownload: () -> Unit) {
    val openInBrowser = rememberBrowser()
    val colors = MaterialTheme.colorScheme
    ModeCard("website_card") {
        StatusPill(
            text = "WEBSITE ENDPOINT",
            containerColor = colors.surfaceContainer,
            contentColor = colors.onSurfaceVariant,
            borderColor = colors.outline,
        )
        Text(
            "The server shows its own web page here instead of a list of files.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrimaryPillButton("Open in browser", onClick = { openInBrowser(website.url) })
            TonalPillButton("Download page", onClick = onDownload, modifier = Modifier.testTag("download_page"))
        }
    }
}

/** The server shares only this file, or its address leads to it (`PROT-04`). */
@Composable
internal fun SingleFileCard(file: RemotePage.SingleFile, onPreview: () -> Unit, onDownload: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    ModeCard("single_file_card") {
        StatusPill(
            text = "SINGLE FILE SERVER",
            containerColor = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
            borderColor = palette.primaryBorder,
        )
        Text(file.name, style = MaterialTheme.typography.titleLarge)
        Text(
            listOfNotNull(file.size?.let(FileTypes::formatBytes), FileTypes.mimeType(file.name, file.contentType))
                .joinToString(" • "),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        Text(
            "This address leads to one file and not to a folder.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrimaryPillButton("Preview", onClick = onPreview, modifier = Modifier.testTag("single_file_preview"))
            TonalPillButton("Download", onClick = onDownload, modifier = Modifier.testTag("single_file_download"))
        }
    }
}

@Composable
private fun ModeCard(tag: String, content: @Composable ColumnScope.() -> Unit) {
    ExpressiveCard(Modifier.fillMaxWidth().padding(16.dp).testTag(tag)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content()
        }
    }
}
