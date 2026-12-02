@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ts2mp4.converter.processing

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.TransformationRequest
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.ProcessingMode
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

class Media3Fallback(private val context: Context) {
    @Volatile private var activeTransformer: Transformer? = null

    suspend fun transform(
        input: File,
        output: File,
        job: MergeJob,
        onDiagnostic: (String) -> Unit = {},
    ) {
        require(job.mode == ProcessingMode.CompatibilityTranscode) {
            "Media3 is reserved for compatibility video transcoding"
        }
        output.delete()
        val inputProbe = job.sources.firstNotNullOfOrNull { it.probeResult }
            ?: PlatformMediaProbe.probe(input)
        suspendCancellableCoroutine { continuation ->
            val completed = AtomicBoolean(false)
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                val listener = object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) {
                        activeTransformer = null
                        if (!completed.compareAndSet(false, true)) return
                        val outputProbe = PlatformMediaProbe.probe(output)
                        if (
                            job.mode == ProcessingMode.CompatibilityTranscode &&
                            inputProbe != null && outputProbe != null &&
                            !TranscodeOutputPolicy.isAlignmentOnlyChange(
                                inputProbe.width,
                                inputProbe.height,
                                outputProbe.width,
                                outputProbe.height,
                            )
                        ) {
                            output.delete()
                            continuation.resumeWithException(
                                IllegalStateException(
                                    "The encoder changed resolution from " +
                                        "${inputProbe.width}x${inputProbe.height} to " +
                                        "${outputProbe.width}x${outputProbe.height}; " +
                                        "this device cannot preserve the requested size",
                                ),
                            )
                            return
                        }
                        if (
                            inputProbe != null && outputProbe != null &&
                            TranscodeOutputPolicy.hasDimensionChangeIgnoringRotation(
                                inputProbe.width,
                                inputProbe.height,
                                outputProbe.width,
                                outputProbe.height,
                            )
                        ) {
                            onDiagnostic(
                                "Encoder alignment adjusted resolution: " +
                                    "${inputProbe.width}x${inputProbe.height} -> " +
                                    "${outputProbe.width}x${outputProbe.height}",
                            )
                        }
                        continuation.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        result: ExportResult,
                        exception: ExportException,
                    ) {
                        activeTransformer = null
                        if (completed.compareAndSet(false, true)) {
                            val cause = exception.cause?.message?.takeIf { it.isNotBlank() }
                            onDiagnostic(
                                "Media3 export error ${exception.errorCodeName}: " +
                                    listOfNotNull(exception.message, cause).joinToString("; "),
                            )
                            val reportedError = if (exception.errorCode == ExportException.ERROR_CODE_MUXING_TIMEOUT) {
                                IllegalStateException(
                                    "The hardware video encoder made no output progress for 30 seconds; " +
                                        "this device cannot complete compatibility transcoding for this file",
                                    exception,
                                )
                            } else {
                                exception
                            }
                            continuation.resumeWithException(reportedError)
                        }
                    }

                    override fun onFallbackApplied(
                        composition: Composition,
                        originalTransformationRequest: TransformationRequest,
                        fallbackTransformationRequest: TransformationRequest,
                    ) {
                        val detail = "Media3 fallback: $originalTransformationRequest -> $fallbackTransformationRequest"
                        onDiagnostic(detail)
                        val compatibilityFallbackAllowed = TranscodeOutputPolicy.keepsCompatibilityVideoCodec(
                            fallbackTransformationRequest.videoMimeType,
                        )
                        if (!compatibilityFallbackAllowed) {
                            activeTransformer?.cancel()
                            if (completed.compareAndSet(false, true)) {
                                continuation.resumeWithException(
                                    IllegalStateException("The device cannot produce H.264 video with the requested media characteristics"),
                                )
                            }
                        }
                    }
                }

                val builder = Transformer.Builder(context).addListener(listener)
                if (job.mode == ProcessingMode.CompatibilityTranscode) {
                    val bitrate = bitrateFor(inputProbe?.width ?: 1920, inputProbe?.height ?: 1080)
                    val encoderFactory = DefaultEncoderFactory.Builder(context)
                        .setEnableFallback(true)
                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                        .build()
                    onDiagnostic(
                        "Compatibility video transcode requested: video=H.264, audio=removed, " +
                            "input=${inputProbe?.width ?: 0}x${inputProbe?.height ?: 0}, bitrate=$bitrate",
                    )
                    builder.setEncoderFactory(encoderFactory)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setMaxDelayBetweenMuxerSamplesMs(MUXER_SAMPLE_TIMEOUT_MS)
                }
                val transformer = builder.build()
                activeTransformer = transformer
                val videoOnlyItem = EditedMediaItem.Builder(MediaItem.fromUri(input.toURI().toString()))
                    .setRemoveAudio(true)
                    .build()
                runCatching { transformer.start(videoOnlyItem, output.absolutePath) }
                    .onFailure {
                        activeTransformer = null
                        if (completed.compareAndSet(false, true)) continuation.resumeWithException(it)
                    }
            }
            continuation.invokeOnCancellation {
                mainHandler.post {
                    activeTransformer?.cancel()
                    activeTransformer = null
                    output.delete()
                }
            }
        }
    }

    fun cancel() {
        Handler(Looper.getMainLooper()).post { activeTransformer?.cancel() }
    }

    private fun bitrateFor(width: Int, height: Int): Int {
        val pixels = width.toLong() * height.toLong()
        return when {
            pixels <= 1280L * 720L -> 5_000_000
            pixels <= 1920L * 1080L -> 10_000_000
            pixels <= 2560L * 1440L -> 20_000_000
            pixels <= 3840L * 2160L -> 35_000_000
            else -> 50_000_000
        }
    }

    private companion object {
        const val MUXER_SAMPLE_TIMEOUT_MS = 30_000L
    }
}
