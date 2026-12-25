package me.azraftaohid.miniclient.ui.viewer

import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException

/**
 * What a player is doing at one moment.
 *
 * @property isActive whether it plays, or will as soon as it has loaded enough
 * @property position in milliseconds
 * @property duration in milliseconds, or null if unknown
 * @property isVideo whether there is a picture to show
 * @property isPictureMissing whether this phone can play only the sound of a video
 * @property problem why it has stopped, or null
 */
internal data class Playback(
    val isActive: Boolean,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val position: Long,
    val duration: Long?,
    val canSeek: Boolean,
    val isVideo: Boolean,
    val isPictureMissing: Boolean,
    val metadata: MediaMetadata,
    val problem: String?,
) {
    companion object {
        /** @param mimeType decides whether it is a video until the player has found out */
        fun of(player: Player, mimeType: String): Playback {
            val tracks = player.currentTracks
            val hasPicture = tracks.containsType(C.TRACK_TYPE_VIDEO)
            val canShowPicture = tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)
            val state = player.playbackState
            return Playback(
                isActive = player.playWhenReady && (state == Player.STATE_BUFFERING || state == Player.STATE_READY),
                isPlaying = player.isPlaying,
                isBuffering = state == Player.STATE_BUFFERING,
                position = player.currentPosition,
                duration = player.duration.takeIf { it != C.TIME_UNSET },
                canSeek = player.isCurrentMediaItemSeekable,
                isVideo = if (tracks.isEmpty) mimeType.startsWith("video/") else canShowPicture,
                isPictureMissing = hasPicture && !canShowPicture,
                metadata = player.mediaMetadata,
                problem = player.playerError?.explain(),
            )
        }
    }
}

private fun PlaybackException.explain(): String {
    val error = generateSequence<Throwable>(this) { it.cause }.take(10)
        .firstNotNullOfOrNull { it as? ServerException }?.error
    return when {
        error != null -> error.message
        errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
            ServerError.ConnectionLost.message
        else -> "This phone has stopped the playback."
    }
}

/** Trying again would not help after these. */
private val damagedOrUnsupported = setOf(
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
)

private val Player.isUnplayable: Boolean
    get() = playerError?.let { it.errorCode in damagedOrUnsupported }
        // Without a track that this phone supports, the player would run silently to the end.
        ?: (!currentTracks.isEmpty && currentTracks.groups.none { it.isSupported })

/** Emits once this phone turns out to be unable to play the file. Collect it on the player's thread. */
internal fun Player.unplayable(): Flow<Unit> = callbackFlow {
    val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player.isUnplayable) trySend(Unit)
        }
    }
    addListener(listener)
    if (isUnplayable) trySend(Unit)
    awaitClose { removeListener(listener) }
}

/** A time such as `4:05` or `1:02:03`. */
internal fun formatTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1000
    val rest = (seconds % 60).toString().padStart(2, '0')
    val minutes = seconds / 60 % 60
    val hours = seconds / 3600
    return if (hours == 0L) "$minutes:$rest" else "$hours:${minutes.toString().padStart(2, '0')}:$rest"
}
