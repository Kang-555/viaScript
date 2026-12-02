package com.ts2mp4.converter

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.core.content.edit
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ts2mp4.converter.data.DocumentRepository
import com.ts2mp4.converter.data.JobStore
import com.ts2mp4.converter.model.AudioProbe
import com.ts2mp4.converter.model.JobStatus
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.OutputContainer
import com.ts2mp4.converter.model.PersistedJobState
import com.ts2mp4.converter.model.ProbeResult
import com.ts2mp4.converter.model.ProcessingMode
import com.ts2mp4.converter.model.SegmentEncryption
import com.ts2mp4.converter.model.SourceItem
import com.ts2mp4.converter.processing.MediaProcessingService
import com.ts2mp4.converter.processing.PlatformMediaProbe
import com.ts2mp4.converter.processing.IJobStatusCallback
import com.ts2mp4.converter.processing.IMediaProcessingService
import com.ts2mp4.converter.processing.SegmentStreams
import com.ts2mp4.converter.util.Aes128
import com.ts2mp4.converter.util.NaturalOrder
import com.ts2mp4.converter.util.OutputNames
import com.ts2mp4.mediacore.NativeMediaCore
import com.ts2mp4.mediacore.NativeProbeResult
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

sealed interface PendingDecision {
    data class Damaged(val job: MergeJob, val failures: Map<String, String>) : PendingDecision
    data class Compatibility(val job: MergeJob, val summary: String) : PendingDecision
}

data class MainUiState(
    val sources: List<SourceItem> = emptyList(),
    val outputTreeUri: String? = null,
    val outputName: String = "merged.mp4",
    val container: OutputContainer = OutputContainer.Mp4,
    val playlistUri: String? = null,
    val playlistModified: Boolean = false,
    val manualAes: Boolean = false,
    val keyUri: String? = null,
    val ivHex: String = "",
    val busy: Boolean = false,
    val error: String? = null,
    val pendingDecision: PendingDecision? = null,
    val jobState: PersistedJobState? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val documents = DocumentRepository(app)
    private val store = JobStore(app)
    private val preferences = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        MainUiState(
            outputTreeUri = preferences.getString("output_tree", null),
            outputName = "merged" + savedContainer().extension,
            container = savedContainer(),
            jobState = store.readState(),
        ),
    )
    val state: StateFlow<MainUiState> = _state.asStateFlow()
    private val binderJson = Json { ignoreUnknownKeys = true }
    private var mediaService: IMediaProcessingService? = null
    private var serviceBound = false
    private val statusCallback = object : IJobStatusCallback.Stub() {
        override fun onStateChanged(stateJson: String?) {
            val next = stateJson?.let {
                runCatching { binderJson.decodeFromString<PersistedJobState>(it) }.getOrNull()
            } ?: return
            _state.update { current -> current.copy(jobState = next, busy = next.status.isActive()) }
        }
    }
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mediaService = IMediaProcessingService.Stub.asInterface(service)
            runCatching {
                mediaService?.registerCallback(statusCallback)
                mediaService?.currentState?.takeIf(String::isNotBlank)?.let(statusCallback::onStateChanged)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mediaService = null
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val next = store.readState()
            _state.update { it.copy(jobState = next, busy = next?.status?.isActive() == true) }
        }
    }

    init {
        ContextCompat.registerReceiver(
            app,
            stateReceiver,
            IntentFilter(MediaProcessingService.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        serviceBound = app.bindService(
            Intent(app, MediaProcessingService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE,
        )
    }

    override fun onCleared() {
        runCatching { app.unregisterReceiver(stateReceiver) }
        if (serviceBound) {
            runCatching { mediaService?.unregisterCallback(statusCallback) }
            runCatching { app.unbindService(serviceConnection) }
        }
        super.onCleared()
    }

    fun addFiles(uris: List<Uri>) {
        viewModelScope.launch {
            setBusy(true)
            runCatching {
                val existing = _state.value.sources.associateBy { it.uri }.toMutableMap()
                uris.forEach { uri ->
                    documents.persistReadPermission(uri)
                    documents.sourceFromUri(uri, existing.size)?.let { existing.putIfAbsent(it.uri, it) }
                }
                val sorted = NaturalOrder.sort(existing.values.toList())
                _state.update {
                    it.copy(
                        sources = sorted,
                        outputName = OutputNames.fromSources(
                            sorted.map { source -> source.name },
                            extension = it.container.extension,
                        ),
                        playlistUri = null,
                        playlistModified = false,
                        error = if (sorted.isEmpty()) "Only .ts and .tsv files are accepted" else null,
                    )
                }
            }.onFailure { showError(it) }
            setBusy(false)
        }
    }

    fun importFolder(uri: Uri) {
        viewModelScope.launch {
            setBusy(true)
            runCatching {
                documents.persistTreePermission(uri)
                val imported = documents.importFolder(uri)
                _state.update {
                    it.copy(
                        sources = imported.sources,
                        playlistUri = imported.playlistUri,
                        playlistModified = false,
                        outputName = OutputNames.normalize(imported.outputName, it.container.extension),
                        manualAes = false,
                        error = null,
                    )
                }
            }.onFailure { showError(it) }
            setBusy(false)
        }
    }

    fun setOutputTree(uri: Uri) {
        documents.persistTreePermission(uri, write = true)
        preferences.edit { putString("output_tree", uri.toString()) }
        _state.update { it.copy(outputTreeUri = uri.toString(), error = null) }
    }

    fun setKey(uri: Uri) {
        documents.persistReadPermission(uri)
        _state.update { it.copy(keyUri = uri.toString(), error = null) }
    }

    fun setManualAes(enabled: Boolean) = _state.update { it.copy(manualAes = enabled, error = null) }
    fun setIv(value: String) = _state.update { it.copy(ivHex = value.filterNot(Char::isWhitespace).take(34), error = null) }
    fun setOutputName(value: String) = _state.update { it.copy(outputName = value, error = null) }

    fun setContainer(value: OutputContainer) {
        if (_state.value.container == value) return
        preferences.edit { putString("output_container", value.name) }
        _state.update {
            it.copy(
                container = value,
                outputName = OutputNames.withExtension(it.outputName, value.extension),
                error = null,
            )
        }
    }

    private fun savedContainer(): OutputContainer =
        preferences.getString("output_container", null)
            ?.let { name -> runCatching { OutputContainer.valueOf(name) }.getOrNull() }
            ?: OutputContainer.Mp4

    fun dismissError() = _state.update { it.copy(error = null) }
    fun dismissDecision() = _state.update { it.copy(pendingDecision = null, busy = false) }

    fun clearSources() = _state.update {
        it.copy(
            sources = emptyList(),
            playlistUri = null,
            playlistModified = false,
            outputName = "merged" + it.container.extension,
        )
    }

    fun reverseSources() = reorder(_state.value.sources.reversed())

    fun moveSource(from: Int, to: Int) {
        val current = _state.value.sources.toMutableList()
        if (from !in current.indices || to !in current.indices || from == to) return
        val item = current.removeAt(from)
        current.add(to, item)
        reorder(current)
    }

    private fun reorder(items: List<SourceItem>) {
        _state.update { state ->
            state.copy(
                sources = items.mapIndexed { index, item -> item.copy(order = index) },
                playlistModified = state.playlistUri != null || state.playlistModified,
            )
        }
    }

    fun requestStart() {
        viewModelScope.launch {
            setBusy(true)
            val snapshot = _state.value
            runCatching {
                require(snapshot.sources.isNotEmpty()) { "Add at least one TS segment" }
                require(!snapshot.outputTreeUri.isNullOrBlank()) { "Choose an output folder" }
                val sources = applyManualEncryption(snapshot)
                val outputName = OutputNames.normalize(snapshot.outputName, snapshot.container.extension)
                var job = MergeJob(
                    id = UUID.randomUUID().toString(),
                    sources = sources,
                    outputTreeUri = snapshot.outputTreeUri,
                    outputName = outputName,
                    mode = ProcessingMode.StreamCopy,
                    container = snapshot.container,
                    playlistModified = snapshot.playlistModified,
                )
                val failures = validate(job.sources)
                if (failures.isNotEmpty()) {
                    _state.update { it.copy(pendingDecision = PendingDecision.Damaged(job, failures), busy = false) }
                    return@runCatching
                }
                job = job.copy(sources = probe(job.sources))
                askCompatibilityOrStart(job)
            }.onFailure {
                showError(it)
                setBusy(false)
            }
        }
    }

    fun skipDamagedAndContinue() {
        val decision = _state.value.pendingDecision as? PendingDecision.Damaged ?: return
        viewModelScope.launch {
            setBusy(true)
            runCatching {
                val filtered = decision.job.sources.filterNot { it.uri in decision.failures }
                require(filtered.isNotEmpty()) { "All selected segments are unreadable" }
                val probed = probe(filtered)
                askCompatibilityOrStart(
                    decision.job.copy(
                        sources = probed.mapIndexed { index, item -> item.copy(order = index) },
                        skippedSources = decision.failures.keys.toList(),
                    ),
                )
            }.onFailure {
                _state.update { current -> current.copy(pendingDecision = null) }
                showError(it)
            }
        }
    }

    fun choosePreserveCodec() {
        val job = (_state.value.pendingDecision as? PendingDecision.Compatibility)?.job ?: return
        launchJob(job.copy(mode = ProcessingMode.PreserveCodec))
    }

    fun chooseCompatibilityTranscode() {
        val job = (_state.value.pendingDecision as? PendingDecision.Compatibility)?.job ?: return
        launchJob(job.copy(mode = ProcessingMode.CompatibilityTranscode))
    }

    fun cancelJob() {
        if (mediaService != null) mediaService?.cancelCurrentJob()
        else app.startService(Intent(app, MediaProcessingService::class.java).setAction(MediaProcessingService.ACTION_CANCEL))
    }

    fun resetAfterCompletion() {
        _state.update { it.copy(jobState = null, pendingDecision = null, error = null) }
    }

    private fun applyManualEncryption(snapshot: MainUiState): List<SourceItem> {
        if (!snapshot.manualAes) return snapshot.sources
        val key = snapshot.keyUri ?: error("Choose an AES-128 key file")
        val ivBytes = Aes128.parseIv(snapshot.ivHex)
        val iv = try {
            ivBytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        } finally {
            ivBytes.fill(0)
        }
        return snapshot.sources.map { it.copy(encryptionInfo = SegmentEncryption(key, iv)) }
    }

    private suspend fun validate(sources: List<SourceItem>): Map<String, String> = withContext(Dispatchers.IO) {
        val streams = SegmentStreams(app.contentResolver)
        sources.mapNotNull { source ->
            streams.validate(source).exceptionOrNull()?.let { source.uri to (it.message ?: "Unreadable segment") }
        }.toMap()
    }

    private suspend fun probe(sources: List<SourceItem>): List<SourceItem> = withContext(Dispatchers.IO) {
        sources.map { source ->
            val native = if (NativeMediaCore.isAvailable()) {
                runCatching { probeSource(source) }.getOrNull()
            } else {
                null
            }
            val result = native?.let {
                ProbeResult(
                    videoCodec = it.video?.codec,
                    width = it.video?.width ?: 0,
                    height = it.video?.height ?: 0,
                    frameRate = it.video?.frameRate ?: 0.0,
                    audioTracks = it.audio.map { audio -> AudioProbe(audio.codec, audio.channels, audio.sampleRate) },
                    durationUs = it.durationUs,
                )
            } ?: if (source.encryptionInfo == null) {
                PlatformMediaProbe.probe(app.contentResolver, source.uri.toUri())
            } else {
                null
            }
            if (result == null) source else source.copy(probeResult = result)
        }
    }

    private suspend fun probeSource(source: SourceItem): NativeProbeResult? {
        if (source.encryptionInfo == null) {
            return app.contentResolver.openFileDescriptor(source.uri.toUri(), "r")?.use {
                NativeMediaCore.probe(it.fd)
            }
        }
        return coroutineScope {
            val pipe = ParcelFileDescriptor.createReliablePipe()
            val reader = pipe[0]
            val writer = pipe[1]
            val decryptTask = async(Dispatchers.IO) {
                ParcelFileDescriptor.AutoCloseOutputStream(writer).use { output ->
                    SegmentStreams(app.contentResolver).writeAll(listOf(source), output) { _, _ -> }
                }
            }
            val probeTask = async(Dispatchers.IO) {
                reader.use { NativeMediaCore.probe(it.fd) }
            }
            try {
                val result = probeTask.await()
                decryptTask.await()
                result
            } catch (error: Throwable) {
                runCatching { writer.closeWithError(error.message) }
                throw error
            }
        }
    }

    private fun askCompatibilityOrStart(job: MergeJob) {
        // A raw TS concatenation needs no compatibility decision: the output keeps
        // the original codecs and never passes through MediaCodec.
        if (job.container == OutputContainer.Ts) {
            launchJob(job.copy(mode = ProcessingMode.StreamCopy))
            return
        }
        val unknown = job.sources.filter { it.probeResult == null }
        val incompatible = job.sources.mapNotNull { it.probeResult }.filterNot { it.isBroadlyCompatible }
        val nativeUnavailable = !NativeMediaCore.isAvailable()
        if (incompatible.isEmpty() && unknown.isEmpty() && !nativeUnavailable) {
            launchJob(job)
        } else {
            val codecs = incompatible.flatMap { result ->
                listOfNotNull(result.videoCodec) + result.audioTracks.map { it.codec }
            }.distinct().joinToString(", ")
            val summary = buildList {
                if (codecs.isNotBlank()) add(app.getString(R.string.detected_codecs, codecs))
                if (unknown.isNotEmpty()) {
                    add(app.resources.getQuantityString(R.plurals.unknown_media_count, unknown.size, unknown.size))
                }
                if (nativeUnavailable) add(app.getString(R.string.native_core_unavailable))
            }.joinToString("\n")
            _state.update {
                it.copy(
                    pendingDecision = PendingDecision.Compatibility(job, summary),
                    busy = false,
                    sources = job.sources,
                )
            }
        }
    }

    private fun launchJob(job: MergeJob) {
        // TS output is a byte-level concatenation; transcoding would force MP4, so
        // any compatibility mode is downgraded to a plain stream copy.
        val effective = if (job.container == OutputContainer.Ts && job.mode != ProcessingMode.StreamCopy) {
            job.copy(mode = ProcessingMode.StreamCopy)
        } else {
            job
        }
        store.saveJob(effective)
        store.saveState(PersistedJobState(effective.id, JobStatus.Probing))
        _state.update { it.copy(pendingDecision = null, busy = true, jobState = store.readState()) }
        ContextCompat.startForegroundService(
            app,
            Intent(app, MediaProcessingService::class.java).setAction(MediaProcessingService.ACTION_START),
        )
    }

    private fun setBusy(value: Boolean) = _state.update { it.copy(busy = value) }
    private fun showError(error: Throwable) = _state.update {
        it.copy(error = error.message ?: error.javaClass.simpleName, busy = false)
    }
}

private fun JobStatus.isActive(): Boolean = this in setOf(
    JobStatus.Probing,
    JobStatus.AwaitingDecision,
    JobStatus.Processing,
    JobStatus.Finalizing,
)
