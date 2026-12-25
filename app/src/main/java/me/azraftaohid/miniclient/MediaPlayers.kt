package me.azraftaohid.miniclient

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerError
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteFiles

/**
 * Creates players that read a file through its server's own HTTP client, so that its password, approved certificate and
 * redirect rules apply (`R-25`, `INV-2` to `INV-4`). Nothing is stored on the phone.
 */
class MediaPlayers(private val context: Context, private val files: RemoteFiles) {
    /**
     * Returns a player that is loading [file] but not playing. The caller has to release it. Call this on the main
     * thread, which the player then belongs to. Fails with a [ServerException] if the server cannot be asked.
     *
     * @param file as in [RemoteFiles.fileInfo]
     */
    @OptIn(UnstableApi::class)
    suspend fun open(serverId: String, file: RemotePath): Player {
        val stream = files.transferApi(serverId, file, isFolder = false).streamFile(file)
        // Nothing may suspend from here on. A cancelled caller would never get the player, and could not release it.
        val source = ProgressiveMediaSource.Factory(
            OkHttpDataSource.Factory(stream.calls),
            // Many MP3 files have no table of positions.
            DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true),
        ).setLoadErrorHandlingPolicy(RetryLostConnections)
        return ExoPlayer.Builder(context, source)
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            // Pauses when headphones are unplugged.
            .setHandleAudioBecomingNoisy(true)
            // Android does not need to know what is played.
            .setUsePlatformDiagnostics(false)
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(stream.url))
                prepare()
            }
    }
}

/** Asking again does not help if the server has refused, for example because the password is wrong. */
@OptIn(UnstableApi::class)
private object RetryLostConnections : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }.take(10)
            .firstNotNullOfOrNull { it as? ServerException }?.error
        return when (error) {
            null, ServerError.ConnectionLost, is ServerError.Unreachable, is ServerError.UnknownHost ->
                super.getRetryDelayMsFor(loadErrorInfo)
            else -> C.TIME_UNSET
        }
    }
}
