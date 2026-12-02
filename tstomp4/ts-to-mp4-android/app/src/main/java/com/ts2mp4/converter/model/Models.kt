package com.ts2mp4.converter.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ProbeResult(
    val videoCodec: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Double = 0.0,
    val audioTracks: List<AudioProbe> = emptyList(),
    val durationUs: Long = 0,
) {
    val isBroadlyCompatible: Boolean
        get() = videoCodec.equals("h264", true) && audioTracks.all { it.codec.equals("aac", true) }
}

@Serializable
data class AudioProbe(
    val codec: String,
    val channels: Int,
    val sampleRate: Int,
)

@Serializable
data class SegmentEncryption(
    val keyUri: String,
    val ivHex: String,
)

@Serializable
data class SourceItem(
    val uri: String,
    val name: String,
    val size: Long,
    val order: Int,
    val probeResult: ProbeResult? = null,
    val encryptionInfo: SegmentEncryption? = null,
    val mediaSequence: Long? = null,
)

@Serializable
sealed class EncryptionConfig {
    @Serializable
    @SerialName("none")
    data object None : EncryptionConfig()

    @Serializable
    @SerialName("manual")
    data class Manual(val keyUri: String, val ivHex: String) : EncryptionConfig()

    @Serializable
    @SerialName("local_hls")
    data class LocalHls(val playlistUri: String) : EncryptionConfig()
}

@Serializable
enum class ProcessingMode { StreamCopy, PreserveCodec, CompatibilityTranscode }

/**
 * Output container. [Ts] writes the authorized output as a raw MPEG-TS
 * concatenation of the source segments: no re-muxing, no index, and therefore
 * nothing that can be written incorrectly.
 */
@Serializable
enum class OutputContainer {
    Mp4,
    Ts,
    ;

    val extension: String
        get() = if (this == Ts) ".ts" else ".mp4"

    val mimeType: String
        get() = if (this == Ts) "video/mp2t" else "video/mp4"

    val label: String
        get() = if (this == Ts) "TS" else "MP4"
}

@Serializable
enum class JobStatus {
    Idle, Probing, AwaitingDecision, Processing, Finalizing, Completed, Failed, Cancelled,
}

@Serializable
enum class ProgressStage { Checking, Decrypting, Merging, Transcoding, Verifying, Saving }

@Serializable
data class JobProgress(
    val stage: ProgressStage = ProgressStage.Checking,
    val completedBytes: Long = 0,
    val totalBytes: Long = 0,
    val currentFile: String? = null,
    val elapsedTimeMs: Long = 0,
) {
    val percent: Int
        get() = if (totalBytes <= 0) 0 else ((completedBytes.coerceAtMost(totalBytes) * 100) / totalBytes).toInt()
}

@Serializable
data class MergeJob(
    val id: String,
    val sources: List<SourceItem>,
    val outputTreeUri: String,
    val outputName: String,
    val mode: ProcessingMode,
    val container: OutputContainer = OutputContainer.Mp4,
    val status: JobStatus = JobStatus.Idle,
    val playlistModified: Boolean = false,
    val skippedSources: List<String> = emptyList(),
)

@Serializable
data class PersistedJobState(
    val jobId: String,
    val status: JobStatus,
    val progress: JobProgress = JobProgress(),
    val outputUri: String? = null,
    val error: String? = null,
    val logs: List<String> = emptyList(),
)
