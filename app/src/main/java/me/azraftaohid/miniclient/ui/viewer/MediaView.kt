package me.azraftaohid.miniclient.ui.viewer

import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.ui.compose.ContentFrame
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.TonalCircleIconButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

/**
 * Plays audio or video, and starts by itself the first time (`R-25`). It pauses as soon as it is no longer on the
 * screen, but not for a rotation. The ViewModel owns the [player] and releases it.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun MediaView(player: Player, name: String, mimeType: String, modifier: Modifier = Modifier) {
    var playback by remember { mutableStateOf(Playback.of(player, mimeType)) }
    val refresh = { playback = Playback.of(player, mimeType) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = refresh()
        }
        player.addListener(listener)
        refresh()
        onDispose { player.removeListener(listener) }
    }
    // The player reports neither its progress, nor that it corrects its position a little after a pause.
    LaunchedEffect(playback.isPlaying) {
        do {
            delay(200.milliseconds)
            refresh()
        } while (playback.isPlaying)
    }

    // Saved, so that nothing starts to play when Android restores the app.
    var hasStarted by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current
    LifecycleStartEffect(player) {
        if (!hasStarted) player.play()
        hasStarted = true
        onStopOrDispose { if (activity?.isChangingConfigurations != true) player.pause() }
    }

    Column(modifier.fillMaxSize().testTag("viewer_media")) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (playback.isVideo) {
                val awake = if (playback.isActive) Modifier.keepScreenOn() else Modifier
                Box(awake.fillMaxSize().background(Color.Black).testTag("media_video"), Alignment.Center) {
                    ContentFrame(player)
                }
            } else {
                Sound(playback, name)
            }
            val problem = playback.problem
            if (problem != null) {
                Problem(problem, onRetry = { Util.handlePlayButtonAction(player) })
            } else if (playback.isBuffering) {
                CircularProgressIndicator(
                    Modifier.testTag("media_buffering").semantics { contentDescription = "Loading" },
                )
            }
        }
        Controls(
            playback,
            // Also starts again from the beginning after the end.
            onPlayPause = { if (playback.isActive) player.pause() else Util.handlePlayButtonAction(player) },
            onSeek = {
                player.seekTo(it)
                refresh()
            },
        )
    }
}

/** What there is to see of a file without a picture. */
@Composable
private fun Sound(playback: Playback, name: String) {
    val metadata = playback.metadata
    val colors = MaterialTheme.colorScheme
    val artwork by produceState<ImageBitmap?>(null, metadata.artworkData) {
        value = metadata.artworkData?.let { bytes ->
            withContext(Dispatchers.Default) { decodeImageOrNull(bytes)?.asImageBitmap() }
        }
    }
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        ExpressiveCard(
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().testTag("media_audio"),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val cover = Modifier.weight(1f, fill = false).sizeIn(maxWidth = 280.dp, maxHeight = 280.dp)
                val image = artwork
                if (image != null) {
                    Image(
                        image,
                        contentDescription = "Cover",
                        cover.clip(MaterialTheme.shapes.extraLarge).testTag("media_artwork"),
                    )
                } else {
                    Surface(
                        cover,
                        shape = MaterialTheme.shapes.extraLarge,
                        color = colors.surfaceContainer,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                    ) {
                        Icon(
                            Icons.Filled.MusicNote,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.padding(36.dp).size(88.dp),
                        )
                    }
                }
                Text(
                    metadata.title?.toString() ?: name,
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                metadata.artist?.let {
                    Text(
                        it.toString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (playback.isPictureMissing) {
                    Text(
                        "This phone cannot show the picture of this video.",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun Problem(message: String, onRetry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("media_problem"),
        shape = RoundedCornerShape(16.dp),
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        border = BorderStroke(1.dp, MiniClientTheme.palette.errorBorder),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            PrimaryPillButton(
                text = "Try again",
                onClick = onRetry,
                containerColor = colors.error,
                contentColor = colors.onError,
                modifier = Modifier.testTag("media_retry"),
            )
        }
    }
}

/** One row, so that a video has enough space on a phone that is held sideways. */
@Composable
private fun Controls(playback: Playback, onPlayPause: () -> Unit, onSeek: (Long) -> Unit) {
    // Where the user is dragging the slider to. The player goes there only at the end.
    var target by remember { mutableStateOf<Float?>(null) }
    val colors = MaterialTheme.colorScheme
    val duration = playback.duration
    val position = target?.toLong() ?: playback.position
    val slider = remember(duration) { SliderState(trackRange = 0f..(duration ?: 0).coerceAtLeast(1).toFloat()) }
    slider.value = position.toFloat()
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TonalCircleIconButton(
                onClick = onPlayPause,
                contentDescription = if (playback.isActive) "Pause" else "Play",
                icon = if (playback.isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
                modifier = Modifier.testTag("media_play"),
            )
            Text(
                formatTime(position),
                Modifier.testTag("media_position"),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                color = colors.onSurface,
            )
            Slider(
                state = slider,
                onValueChange = { target = it },
                colors = SliderDefaults.colors(
                    thumbColor = colors.primary,
                    activeTrackColor = colors.primary,
                    inactiveTrackColor = colors.surfaceContainerHigh,
                ),
                modifier = Modifier.weight(1f).testTag("media_slider").semantics {
                    contentDescription = "Position"
                    stateDescription = formatTime(position)
                },
                enabled = playback.canSeek && duration != null,
                onValueChangeFinished = {
                    target?.let { onSeek(it.toLong()) }
                    target = null
                },
            )
            Text(
                duration?.let(::formatTime) ?: "--:--",
                Modifier.testTag("media_duration"),
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                color = colors.onSurfaceVariant,
            )
        }
    }
}
