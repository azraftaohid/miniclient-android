package me.azraftaohid.miniclient.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.ui.common.CompactPillButton
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.markdown.MarkdownView
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

/** The card is cut off here. "Open README" shows the rest (`A-10`). */
private val maxContentHeight = 400.dp

/** More than fits into the card, so that the rest of a long text is not laid out. */
private const val MAX_PLAIN_LINES = 80
private const val MAX_PLAIN_CHARS = 8_000

/** The README under the list of files (`R-9`). */
@Composable
internal fun ReadmeCard(readme: Readme, onOpenFile: (RemotePath) -> Unit, onOpenFolder: (RemotePath) -> Unit) {
    // Keeps the page while it is scrolled off the screen, for example by the filter.
    val container = LocalPinnableContainer.current
    DisposableEffect(container) {
        val handle = container?.pin()
        onDispose { handle?.release() }
    }

    val colors = MaterialTheme.colorScheme
    val palette = MiniClientTheme.palette
    val isDark = colors.background.luminance() < 0.5f
    ExpressiveCard(
        modifier = Modifier.fillMaxWidth().testTag("readme_card"),
        shape = RoundedCornerShape(22.dp),
        borderColor = colors.outline,
    ) {
        Column {
            Row(
                Modifier.padding(start = 14.dp, top = 4.dp, end = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Description,
                    contentDescription = null,
                    tint = palette.fileIcon,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    readme.path.name.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                CompactPillButton(
                    text = "Open README",
                    onClick = { onOpenFile(readme.path) },
                    containerColor = colors.surfaceContainer,
                    contentColor = if (isDark) colors.onPrimaryContainer else colors.primary,
                    borderColor = colors.outline,
                    modifier = Modifier.testTag("readme_open"),
                )
            }
            HorizontalDivider(color = colors.outlineVariant)
            if (readme.text == null) {
                Text(
                    readme.error?.message.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp).testTag("readme_error"),
                )
                return@Column
            }

            val density = LocalDensity.current
            val maxHeight = with(density) { maxContentHeight.roundToPx() }
            // A web view starts out empty. Without its last height, the list would lose its position after a return.
            var height by rememberSaveable(readme.text, LocalWindowInfo.current.containerSize.width) { mutableIntStateOf(0) }
            Box(Modifier.heightIn(max = maxContentHeight).clipToBounds()) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = with(density) { height.toDp() })
                        .onSizeChanged { height = it.height },
                ) {
                    if (readme.markdown != null) {
                        MarkdownView(readme.text, readme.markdown, onOpenFile, onOpenFolder, isPreview = true)
                    } else {
                        PlainText(readme.text)
                    }
                }
                if (height >= maxHeight) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(48.dp)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, colors.surfaceContainerLow)))
                            .testTag("readme_fade"),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlainText(text: String) {
    val beginning = remember(text) {
        text.take(MAX_PLAIN_CHARS).lineSequence().take(MAX_PLAIN_LINES).joinToString("\n")
    }
    Text(
        beginning,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
        modifier = Modifier.padding(16.dp).testTag("readme_text"),
    )
}
