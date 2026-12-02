package com.ts2mp4.mediacore

data class NativeVideoTrack(
    val codec: String,
    val width: Int,
    val height: Int,
    val frameRate: Double,
)

data class NativeAudioTrack(
    val codec: String,
    val channels: Int,
    val sampleRate: Int,
)

data class NativeProbeResult(
    val video: NativeVideoTrack?,
    val audio: List<NativeAudioTrack>,
    val durationUs: Long,
)

object NativeMediaCore {
    /**
     * Supplies one authorized file descriptor per segment, on demand. The native
     * engine opens a fresh demuxer for every segment (what `-f concat` does), so
     * a segment boundary never reaches a demuxer with foreign state. Only one
     * segment is open at a time, which keeps the descriptor count at two.
     */
    interface SegmentProvider {
        fun segmentCount(): Int

        /** Returns a readable fd for [index]; the caller never closes it. */
        fun openSegment(index: Int): Int

        /** Called once the engine is done with [fd]; close it here. */
        fun closeSegment(index: Int, fd: Int)
    }

    private val libraryLoaded = runCatching {
        System.loadLibrary("ts2mp4_core")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = libraryLoaded && nativeIsAvailable()

    fun buildInfo(): String = if (isAvailable()) nativeBuildInfo() else "FFmpeg unavailable"

    fun probe(fd: Int): NativeProbeResult? {
        if (!isAvailable()) return null
        val descriptor = nativeProbe(fd) ?: return null
        return parseProbe(descriptor)
    }

    fun remux(inputFd: Int, outputFd: Int): Int {
        check(isAvailable()) { "Native FFmpeg core is unavailable" }
        return nativeRemux(inputFd, outputFd)
    }

    /**
     * Merges [provider]'s segments into one MP4 at [outputFd]. Each segment is
     * demuxed independently and re-stamped onto a contiguous timeline, which is
     * why seeking and the progress bar stay stable across segment boundaries.
     */
    fun remuxSegments(provider: SegmentProvider, outputFd: Int): Int {
        check(isAvailable()) { "Native FFmpeg core is unavailable" }
        return nativeRemuxSegments(provider, outputFd)
    }

    fun muxTranscodedVideo(videoFd: Int, sourceFd: Int, outputFd: Int): Int {
        check(isAvailable()) { "Native FFmpeg core is unavailable" }
        return nativeMuxTranscodedVideo(videoFd, sourceFd, outputFd)
    }

    fun cancel() {
        if (libraryLoaded) nativeCancel()
    }

    fun lastError(): String = if (libraryLoaded) nativeLastError().orEmpty() else "Native library not loaded"

    private fun parseProbe(value: String): NativeProbeResult? = runCatching {
        val sections = value.split(';').associate { section ->
            val split = section.indexOf('=')
            if (split < 0) section to "" else section.substring(0, split) to section.substring(split + 1)
        }
        val video = sections["video"]?.takeIf { it.isNotBlank() }?.split(',')?.let {
            NativeVideoTrack(
                codec = it.getOrElse(0) { "unknown" },
                width = it.getOrElse(1) { "0" }.toIntOrNull() ?: 0,
                height = it.getOrElse(2) { "0" }.toIntOrNull() ?: 0,
                frameRate = it.getOrElse(3) { "0" }.toDoubleOrNull() ?: 0.0,
            )
        }
        val audio = sections["audio"].orEmpty().split('|').filter { it.isNotBlank() }.map {
            val fields = it.split(',')
            NativeAudioTrack(
                codec = fields.getOrElse(0) { "unknown" },
                channels = fields.getOrElse(1) { "0" }.toIntOrNull() ?: 0,
                sampleRate = fields.getOrElse(2) { "0" }.toIntOrNull() ?: 0,
            )
        }
        NativeProbeResult(video, audio, sections["durationUs"]?.toLongOrNull() ?: 0L)
    }.getOrNull()

    private external fun nativeIsAvailable(): Boolean
    private external fun nativeBuildInfo(): String
    private external fun nativeProbe(fd: Int): String?
    private external fun nativeRemux(inputFd: Int, outputFd: Int): Int
    private external fun nativeRemuxSegments(provider: SegmentProvider, outputFd: Int): Int
    private external fun nativeMuxTranscodedVideo(videoFd: Int, sourceFd: Int, outputFd: Int): Int
    private external fun nativeCancel()
    private external fun nativeLastError(): String?
}
