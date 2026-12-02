package com.ts2mp4.converter.processing

import android.content.ContentResolver
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.ts2mp4.converter.model.AudioProbe
import com.ts2mp4.converter.model.ProbeResult
import java.io.File

/** Lightweight platform probe used when the optional native FFmpeg core is unavailable. */
object PlatformMediaProbe {
    fun probe(resolver: ContentResolver, uri: Uri): ProbeResult? = runCatching {
        resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
            val extractor = MediaExtractor()
            try {
                if (descriptor.declaredLength >= 0) {
                    extractor.setDataSource(
                        descriptor.fileDescriptor,
                        descriptor.startOffset,
                        descriptor.declaredLength,
                    )
                } else {
                    extractor.setDataSource(descriptor.fileDescriptor)
                }
                extractor.toProbeResult()
            } finally {
                extractor.release()
            }
        }
    }.getOrNull()

    fun probe(file: File): ProbeResult? = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            extractor.toProbeResult()
        } finally {
            extractor.release()
        }
    }.getOrNull()

    private fun MediaExtractor.toProbeResult(): ProbeResult? {
        var videoCodec: String? = null
        var width = 0
        var height = 0
        var frameRate = 0.0
        var durationUs = 0L
        val audioTracks = mutableListOf<AudioProbe>()

        repeat(trackCount) { index ->
            val format = getTrackFormat(index)
            val mime = format.string(MediaFormat.KEY_MIME) ?: return@repeat
            durationUs = maxOf(durationUs, format.long(MediaFormat.KEY_DURATION))
            when {
                mime.startsWith("video/") && videoCodec == null -> {
                    videoCodec = codecName(mime)
                    width = format.int(MediaFormat.KEY_WIDTH)
                    height = format.int(MediaFormat.KEY_HEIGHT)
                    frameRate = format.double(MediaFormat.KEY_FRAME_RATE)
                }
                mime.startsWith("audio/") -> audioTracks += AudioProbe(
                    codec = codecName(mime),
                    channels = format.int(MediaFormat.KEY_CHANNEL_COUNT),
                    sampleRate = format.int(MediaFormat.KEY_SAMPLE_RATE),
                )
            }
        }

        if (videoCodec == null && audioTracks.isEmpty()) return null
        return ProbeResult(videoCodec, width, height, frameRate, audioTracks, durationUs)
    }

    private fun MediaFormat.string(key: String): String? =
        if (containsKey(key)) getString(key) else null

    private fun MediaFormat.int(key: String): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(0) else 0

    private fun MediaFormat.long(key: String): Long =
        if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(0L) else 0L

    private fun MediaFormat.double(key: String): Double {
        if (!containsKey(key)) return 0.0
        return runCatching { getInteger(key).toDouble() }
            .recoverCatching { getFloat(key).toDouble() }
            .getOrDefault(0.0)
    }

    internal fun codecName(mime: String): String = when (mime.lowercase()) {
        "video/avc" -> "h264"
        "video/hevc" -> "hevc"
        "video/mpeg2" -> "mpeg2video"
        "video/mp4v-es" -> "mpeg4"
        "audio/mp4a-latm" -> "aac"
        "audio/ac3" -> "ac3"
        "audio/eac3" -> "eac3"
        "audio/mpeg" -> "mp3"
        else -> mime.substringAfter('/', mime)
    }
}
