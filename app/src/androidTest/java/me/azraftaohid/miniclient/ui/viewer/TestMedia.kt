package me.azraftaohid.miniclient.ui.viewer

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Media files made on the phone, so that the repository needs none. */
internal object TestMedia {
    private const val RATE = 44_100
    private const val FRAMES_PER_SECOND = 10

    private class Sample(val bytes: ByteArray, val info: MediaCodec.BufferInfo)

    private class Track(val format: MediaFormat, val samples: List<Sample>)

    /** A tone as uncompressed audio. */
    fun wav(seconds: Int, rate: Int = 8_000): ByteArray {
        val size = seconds * rate * 2
        val buffer = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
        buffer.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        buffer.put("data".toByteArray()).putInt(size)
        repeat(seconds * rate) { buffer.putShort(tone(it, rate)) }
        return buffer.array()
    }

    /** A red picture with a lot of noise, which makes the file large, and a tone. Has a key frame every second. */
    fun mp4(seconds: Int, folder: File): ByteArray {
        val file = File.createTempFile("test", ".mp4", folder)
        try {
            val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val tracks = listOf(video(seconds), audio(seconds)).map { muxer.addTrack(it.format) to it.samples }
            muxer.start()
            tracks.flatMap { (track, samples) -> samples.map { track to it } }
                .sortedBy { (_, sample) -> sample.info.presentationTimeUs }
                .forEach { (track, sample) -> muxer.writeSampleData(track, ByteBuffer.wrap(sample.bytes), sample.info) }
            muxer.stop()
            muxer.release()
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    private fun video(seconds: Int): Track {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 240).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAMES_PER_SECOND)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val random = Random(1)
        return encode(format, seconds * FRAMES_PER_SECOND) { codec, input, frame ->
            val image = checkNotNull(codec.getInputImage(input))
            // Red, as brightness and the two color differences.
            image.fill(0) { 70 + random.nextInt(24) }
            image.fill(1) { 90 }
            image.fill(2) { 240 }
            // Android 10's encoder ignores the interval above. With one key frame, going to a later place in the video
            // would load everything before it.
            if (frame % FRAMES_PER_SECOND == 0) {
                codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            }
            codec.queueInputBuffer(input, 0, 320 * 240 * 3 / 2, frame * 1_000_000L / FRAMES_PER_SECOND, 0)
        }
    }

    private fun Image.fill(plane: Int, value: () -> Int) {
        val size = if (plane == 0) 1 else 2
        val target = planes[plane]
        for (y in 0 until height / size) for (x in 0 until width / size) {
            target.buffer.put(y * target.rowStride + x * target.pixelStride, value().toByte())
        }
    }

    private fun audio(seconds: Int): Track {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
        }
        val length = 1024
        return encode(format, seconds * RATE / length) { codec, input, block ->
            val buffer = checkNotNull(codec.getInputBuffer(input)).order(ByteOrder.LITTLE_ENDIAN)
            repeat(length) { buffer.putShort(tone(block * length + it, RATE)) }
            codec.queueInputBuffer(input, 0, length * 2, block * length * 1_000_000L / RATE, 0)
        }
    }

    private fun tone(index: Int, rate: Int): Short = (sin(2 * PI * 440 * index / rate) * 3_000).toInt().toShort()

    /** @param write fills an input buffer with the piece of that number, and queues it */
    private fun encode(format: MediaFormat, count: Int, write: (MediaCodec, input: Int, piece: Int) -> Unit): Track {
        val codec = MediaCodec.createEncoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val samples = mutableListOf<Sample>()
            var piece = 0
            while (true) {
                if (piece <= count) {
                    val input = codec.dequeueInputBuffer(1_000)
                    if (input >= 0) {
                        if (piece < count) write(codec, input, piece)
                        else codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        piece++
                    }
                }
                val info = MediaCodec.BufferInfo()
                val output = codec.dequeueOutputBuffer(info, 1_000)
                if (output < 0) continue
                // The configuration is also part of the output format.
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val bytes = ByteArray(info.size)
                    checkNotNull(codec.getOutputBuffer(output)).position(info.offset).let { (it as ByteBuffer).get(bytes) }
                    samples += Sample(bytes, info.apply { offset = 0 })
                }
                codec.releaseOutputBuffer(output, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return Track(codec.outputFormat, samples)
            }
        } finally {
            codec.release()
        }
    }
}
