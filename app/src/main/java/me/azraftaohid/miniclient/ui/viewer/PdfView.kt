package me.azraftaohid.miniclient.ui.viewer

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.FileTypes

private sealed interface PageState {
    data object Loading : PageState
    class Ready(val image: Bitmap) : PageState
    data object Failed : PageState
}

/** Shows one page at a time. A page that fails does not keep the others from being shown. */
@Composable
internal fun PdfView(pages: PdfPages, modifier: Modifier = Modifier) {
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    // After a restart by Android, the file can have fewer pages than before.
    val index = chosen.coerceAtMost(pages.count - 1)
    Column(modifier.fillMaxSize()) {
        PageBar(index, pages.count, onOpen = { chosen = it })
        // A new page must not show the old one's state, not even for a moment.
        key(pages, index) {
            val page by produceState<PageState>(PageState.Loading) {
                value = pages.render(index)?.let(PageState::Ready) ?: PageState.Failed
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (val state = page) {
                    PageState.Loading -> CircularProgressIndicator()
                    PageState.Failed -> Text(
                        "This page cannot be shown. It may be damaged.",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(24.dp).testTag("pdf_page_error"),
                    )
                    is PageState.Ready -> ZoomableImage(
                        remember(state) { state.image.asImageBitmap() },
                        description = "Page ${index + 1}",
                        background = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PageBar(index: Int, count: Int, onOpen: (Int) -> Unit) {
    Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton({ onOpen(index - 1) }, Modifier.testTag("pdf_previous"), enabled = index > 0) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
            }
            Text(
                "Page ${index + 1} of $count",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.testTag("pdf_position"),
            )
            IconButton({ onOpen(index + 1) }, Modifier.testTag("pdf_next"), enabled = index < count - 1) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
            }
        }
    }
}

/** Shown while a PDF is loading. */
@Composable
internal fun PreviewProgressView(progress: PreviewProgress, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val total = progress.total
        val received = FileTypes.formatBytes(progress.received)
        if (total != null && total > 0) {
            LinearProgressIndicator(
                progress = { (progress.received.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().testTag("preview_progress"),
            )
            Text("$received of ${FileTypes.formatBytes(total)}", style = MaterialTheme.typography.labelMedium)
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth().testTag("preview_progress"))
            Text(received, style = MaterialTheme.typography.labelMedium)
        }
        OutlinedButton(onCancel, Modifier.testTag("preview_cancel")) { Text("Cancel") }
    }
}
