package com.ts2mp4.converter.processing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.RemoteCallbackList
import android.os.SystemClock
import android.os.storage.StorageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.ts2mp4.converter.MainActivity
import com.ts2mp4.converter.R
import com.ts2mp4.converter.data.JobStore
import com.ts2mp4.converter.model.JobProgress
import com.ts2mp4.converter.model.JobStatus
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.OutputContainer
import com.ts2mp4.converter.model.PersistedJobState
import com.ts2mp4.converter.model.ProcessingMode
import com.ts2mp4.converter.model.ProgressStage
import com.ts2mp4.converter.util.LogSanitizer
import com.ts2mp4.converter.util.OutputNames
import com.ts2mp4.mediacore.NativeMediaCore
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class MediaProcessingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private lateinit var store: JobStore
    private lateinit var fallback: Media3Fallback
    private var processingJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val logs = ArrayDeque<String>()
    private var startedAtMs = 0L
    private val callbacks = RemoteCallbackList<IJobStatusCallback>()
    private val binderJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val binder = object : IMediaProcessingService.Stub() {
        override fun getCurrentState(): String = store.readState()?.let(binderJson::encodeToString).orEmpty()
        override fun isJobRunning(): Boolean = running.get()
        override fun cancelCurrentJob() = requestCancellation()
        override fun registerCallback(callback: IJobStatusCallback?) {
            callback?.let(callbacks::register)
        }
        override fun unregisterCallback(callback: IJobStatusCallback?) {
            callback?.let(callbacks::unregister)
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = JobStore(this)
        fallback = Media3Fallback(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            requestCancellation()
            return START_NOT_STICKY
        }
        startForegroundCompat(notification(0, getString(R.string.status_probing)))
        if (running.compareAndSet(false, true)) {
            processingJob = scope.launch { runCurrentJob() }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        processingJob?.cancel()
        NativeMediaCore.cancel()
        fallback.cancel()
        callbacks.kill()
        releaseWakeLock()
        super.onDestroy()
    }

    private suspend fun runCurrentJob() {
        val job = store.readJob()
        if (job == null) {
            finishFailure("No pending job was found", null)
            running.set(false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        var partial: DocumentFile? = null
        try {
            startedAtMs = SystemClock.elapsedRealtime()
            acquireWakeLock()
            appendLog(
                "Job ${job.id} started with ${job.sources.size} segment(s); " +
                    "mode=${job.mode}; container=${job.container}; nativeCore=${NativeMediaCore.isAvailable()}",
            )
            val nativeRequired = job.container != OutputContainer.Ts
            check(!nativeRequired || NativeMediaCore.isAvailable()) {
                "This installation is missing the native FFmpeg core; reinstall the complete ARM64 build"
            }
            if (NativeMediaCore.isAvailable()) appendLog(NativeMediaCore.buildInfo())
            update(job, JobStatus.Processing, JobProgress(ProgressStage.Merging, totalBytes = job.sources.sumOf { it.size }))
            val outputDirectory = DocumentFile.fromTreeUri(this, job.outputTreeUri.toUri())
                ?: error("Output folder is no longer accessible")
            val extension = job.container.extension
            val finalName = uniqueName(
                outputDirectory,
                OutputNames.normalize(job.outputName, extension),
                extension,
            )
            val partialName = ".${finalName.removeSuffix(extension)}.${job.id.take(8)}.partial$extension"
            partial = outputDirectory.createFile(job.container.mimeType, partialName)
                ?: error("Unable to create output file")

            when {
                job.container == OutputContainer.Ts -> {
                    appendLog("Writing a raw MPEG-TS concatenation (byte-level, no re-mux)")
                    runTsPassthrough(job, partial.uri)
                }
                job.mode == ProcessingMode.CompatibilityTranscode -> {
                    appendLog("Using MediaCodec for video and native FFmpeg for audio/final mux")
                    runCompatibilityTranscode(job, partial.uri)
                }
                else -> {
                    appendLog("Using native FFmpeg stream-copy engine")
                    runNative(job, partial.uri)
                }
            }

            update(job, JobStatus.Finalizing, JobProgress(ProgressStage.Verifying, 1, 1))
            require(partial.length() > 0) { "The output file is empty" }
            require(partial.renameTo(finalName)) { "Output was created but could not be renamed" }
            val finalDocument = outputDirectory.findFile(finalName) ?: partial
            appendLog("Completed: $finalName (${finalDocument.length()} bytes)")
            update(
                job,
                JobStatus.Completed,
                JobProgress(ProgressStage.Saving, 1, 1),
                outputUri = finalDocument.uri.toString(),
            )
        } catch (cancelled: CancellationException) {
            partial?.delete()
            appendLog("Job cancelled; partial output removed")
            update(job, JobStatus.Cancelled, JobProgress(), error = null)
        } catch (error: Throwable) {
            partial?.delete()
            finishFailure(error.message ?: error.javaClass.simpleName, job)
        } finally {
            releaseWakeLock()
            running.set(false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /**
     * Stream-copy merge, one segment at a time. Each segment gets its own pipe and
     * therefore its own demuxer, which is what keeps a boundary from being read as
     * a corrupt packet: nothing carries over but the output clock, and that clock
     * advances by the real duration of the segment that just ended.
     */
    private suspend fun runNative(job: MergeJob, outputUri: Uri) = withContext(Dispatchers.IO) {
        val provider = NativeSegmentProvider(job)
        try {
            val output = contentResolver.openFileDescriptor(outputUri, "rw")
                ?: error("Unable to open output file")
            output.use { destination ->
                val code = NativeMediaCore.remuxSegments(provider, destination.fd)
                provider.failure()?.let { throw it }
                if (code < 0) {
                    // A user cancel also surfaces as a negative code; report it as a
                    // cancellation so the job ends as "cancelled", not "failed".
                    currentCoroutineContext().ensureActive()
                    error(NativeMediaCore.lastError().ifBlank { "FFmpeg failed with code $code" })
                }
            }
        } finally {
            provider.release()
        }
    }

    /**
     * Feeds segments on demand through one pipe at a time. Only a single source
     * descriptor is open at any moment, so recordings with hundreds of segments
     * cannot run into the process descriptor limit, and byte-level progress still
     * works for both plain and AES-encrypted segments.
     */
    private inner class NativeSegmentProvider(private val job: MergeJob) : NativeMediaCore.SegmentProvider {
        private val sources = job.sources
        private val totalBytes = sources.sumOf { it.size }.coerceAtLeast(1)
        private val streams = SegmentStreams(contentResolver)
        private var completedBytes = 0L
        private var read: ParcelFileDescriptor? = null
        private var write: ParcelFileDescriptor? = null
        private var writer: Job? = null

        @Volatile private var recordedFailure: Throwable? = null
        @Volatile private var stopping = false

        fun failure(): Throwable? = recordedFailure

        override fun segmentCount(): Int = sources.size

        override fun openSegment(index: Int): Int {
            val source = sources.getOrNull(index) ?: error("Missing segment ${index + 1}")
            val pipe = ParcelFileDescriptor.createReliablePipe()
            read = pipe[0]
            write = pipe[1]
            val base = completedBytes
            val sink = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
            writer = scope.launch(Dispatchers.IO) {
                try {
                    sink.use { output ->
                        streams.writeAll(listOf(source), output) { completed, _ ->
                            update(
                                job,
                                JobStatus.Processing,
                                JobProgress(
                                    stage = if (source.encryptionInfo == null) ProgressStage.Merging else ProgressStage.Decrypting,
                                    completedBytes = base + completed,
                                    totalBytes = totalBytes,
                                    currentFile = source.name,
                                ),
                                broadcastEveryPercent = true,
                            )
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (throwable: Throwable) {
                    if (!stopping) recordedFailure = throwable
                    runCatching { pipe[1].closeWithError(throwable.message) }
                }
            }
            return pipe[0].fd
        }

        override fun closeSegment(index: Int, fd: Int) {
            // Closing the read end first unblocks a writer that is still pushing
            // bytes after the engine stopped reading (failure or cancellation).
            runCatching { read?.close() }
            read = null
            val pending = writer
            writer = null
            if (pending != null) {
                runBlocking { withTimeoutOrNull(SEGMENT_DRAIN_TIMEOUT_MS) { pending.join() } }
                if (pending.isActive) {
                    pending.cancel()
                    runCatching { write?.closeWithError("segment aborted") }
                }
            }
            runCatching { write?.close() }
            write = null
            completedBytes += sources.getOrNull(index)?.size ?: 0L
        }

        fun release() {
            stopping = true
            runCatching { read?.close() }
            runCatching { write?.close() }
            read = null
            write = null
            writer?.cancel()
            writer = null
        }
    }

    /**
     * Raw MPEG-TS concatenation: the authorized output receives the source segments
     * byte for byte (AES payloads decrypted on the fly). Nothing is re-muxed, so no
     * container index can be written incorrectly; the timeline is exactly the one the
     * segments already carry.
     */
    private suspend fun runTsPassthrough(job: MergeJob, outputUri: Uri) = withContext(Dispatchers.IO) {
        val total = job.sources.sumOf { it.size }.coerceAtLeast(1)
        val raw = contentResolver.openOutputStream(outputUri, "w")
            ?: error("Unable to open output file")
        raw.buffered(256 * 1024).use { sink ->
            SegmentStreams(contentResolver).writeAll(job.sources, sink) { completed, source ->
                val progress = JobProgress(
                    stage = if (source.encryptionInfo == null) ProgressStage.Merging else ProgressStage.Decrypting,
                    completedBytes = completed,
                    totalBytes = total,
                    currentFile = source.name,
                )
                update(job, JobStatus.Processing, progress, broadcastEveryPercent = true)
            }
        }
    }

    private suspend fun runCompatibilityTranscode(job: MergeJob, outputUri: Uri) {
        val workDirectory = File(cacheDir, "processing/${job.id}").apply { mkdirs() }
        val aggregate = File(workDirectory, "input.ts")
        val videoOnly = File(workDirectory, "video-only.mp4")
        try {
            ensureCacheSpace(job.sources.sumOf { it.size })
            aggregate.outputStream().buffered().use { aggregateOutput ->
                SegmentStreams(contentResolver).writeAll(job.sources, aggregateOutput) { completed, source ->
                    update(
                        job,
                        JobStatus.Processing,
                        JobProgress(ProgressStage.Decrypting, completed, job.sources.sumOf { it.size }, source.name),
                        broadcastEveryPercent = true,
                    )
                }
            }
            update(job, JobStatus.Processing, JobProgress(ProgressStage.Transcoding, 0, 1))
            fallback.transform(aggregate, videoOnly, job, ::appendLog)
            appendLog("Video transcode completed (${videoOnly.length()} bytes); starting native audio/final mux")
            update(job, JobStatus.Processing, JobProgress(ProgressStage.Merging, 0, videoOnly.length()))
            ParcelFileDescriptor.open(aggregate, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
                ParcelFileDescriptor.open(videoOnly, ParcelFileDescriptor.MODE_READ_ONLY).use { video ->
                    contentResolver.openFileDescriptor(outputUri, "rw")?.use { output ->
                        val code = NativeMediaCore.muxTranscodedVideo(video.fd, source.fd, output.fd)
                        if (code < 0) {
                            error(NativeMediaCore.lastError().ifBlank { "FFmpeg compatibility mux failed with code $code" })
                        }
                    } ?: error("Unable to open compatibility output")
                }
            }
            appendLog("Native audio/final mux completed; AAC tracks copied and other audio converted to AAC")
        } finally {
            aggregate.delete()
            videoOnly.delete()
            workDirectory.delete()
        }
    }

    private fun ensureCacheSpace(inputBytes: Long) {
        val required = (inputBytes * 2.5).toLong().coerceAtLeast(64L * 1024 * 1024)
        val allocatable = runCatching {
            getSystemService(StorageManager::class.java).getAllocatableBytes(StorageManager.UUID_DEFAULT)
        }.getOrElse { cacheDir.freeSpace }
        require(allocatable >= required) {
            "Not enough private storage for compatibility transcoding; need about ${required / 1024 / 1024} MB"
        }
    }

    private var lastBroadcastPercent = -1
    private fun update(
        job: MergeJob,
        status: JobStatus,
        progress: JobProgress,
        outputUri: String? = null,
        error: String? = null,
        broadcastEveryPercent: Boolean = false,
    ) {
        val timedProgress = progress.copy(
            elapsedTimeMs = if (startedAtMs == 0L) 0L else SystemClock.elapsedRealtime() - startedAtMs,
        )
        val state = PersistedJobState(job.id, status, timedProgress, outputUri, error, logSnapshot())
        val shouldBroadcast = !broadcastEveryPercent || timedProgress.percent != lastBroadcastPercent
        if (shouldBroadcast) {
            lastBroadcastPercent = timedProgress.percent
            store.saveState(state)
            sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
            notifyCallbacks(state)
            val label = when (status) {
                JobStatus.Processing -> if (timedProgress.stage == ProgressStage.Transcoding) getString(R.string.status_transcoding) else getString(R.string.status_processing)
                JobStatus.Finalizing -> getString(R.string.status_finalizing)
                else -> status.name
            }
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(timedProgress.percent, label))
        }
    }

    private fun finishFailure(message: String, job: MergeJob?) {
        appendLog("Failed: $message")
        val id = job?.id ?: "unknown"
        val lastProgress = store.readState()
            ?.takeIf { it.jobId == id }
            ?.progress
            ?: JobProgress()
        store.saveState(
            PersistedJobState(
                jobId = id,
                status = JobStatus.Failed,
                progress = lastProgress,
                error = LogSanitizer.sanitize(message),
                logs = logSnapshot(),
            ),
        )
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
        store.readState()?.let(::notifyCallbacks)
    }

    private fun requestCancellation() {
        appendLog("Cancellation requested")
        NativeMediaCore.cancel()
        fallback.cancel()
        processingJob?.cancel()
    }

    private fun notifyCallbacks(state: PersistedJobState) {
        val encoded = binderJson.encodeToString(state)
        val count = callbacks.beginBroadcast()
        try {
            repeat(count) { index -> runCatching { callbacks.getBroadcastItem(index).onStateChanged(encoded) } }
        } finally {
            callbacks.finishBroadcast()
        }
    }

    private fun appendLog(message: String) {
        val safe = "${java.time.LocalTime.now()}  ${LogSanitizer.sanitize(message)}"
        synchronized(logs) {
            if (logs.size >= 500) logs.removeFirst()
            logs.addLast(safe)
        }
    }

    private fun logSnapshot(): List<String> = synchronized(logs) { logs.toList() }

    private fun uniqueName(directory: DocumentFile, requested: String, extension: String): String {
        if (directory.findFile(requested) == null) return requested
        val base = requested.removeSuffix(extension)
        var index = 1
        while (directory.findFile("$base ($index)$extension") != null) index++
        return "$base ($index)$extension"
    }

    private fun acquireWakeLock() {
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:media-processing")
            .apply { acquire(6 * 60 * 60 * 1000L) }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun notification(percent: Int, label: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, MediaProcessingService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_processing))
            .setContentText(label)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, percent == 0)
            .addAction(0, getString(R.string.notification_cancel), cancelIntent)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    companion object {
        const val ACTION_START = "com.ts2mp4.converter.action.START"
        const val ACTION_CANCEL = "com.ts2mp4.converter.action.CANCEL"
        const val ACTION_STATE_CHANGED = "com.ts2mp4.converter.action.STATE_CHANGED"
        private const val CHANNEL_ID = "media_processing"
        private const val NOTIFICATION_ID = 2001
        private const val SEGMENT_DRAIN_TIMEOUT_MS = 10_000L
    }
}
