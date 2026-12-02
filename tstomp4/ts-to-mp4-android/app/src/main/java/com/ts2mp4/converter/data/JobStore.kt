package com.ts2mp4.converter.data

import android.content.Context
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.PersistedJobState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class JobStore(context: Context) {
    private val directory = File(context.filesDir, "jobs").apply { mkdirs() }
    private val jobFile = File(directory, "current_job.json")
    private val stateFile = File(directory, "current_state.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Synchronized
    fun saveJob(job: MergeJob) = atomicWrite(jobFile, json.encodeToString(job))

    @Synchronized
    fun readJob(): MergeJob? = read(jobFile) { json.decodeFromString<MergeJob>(it) }

    @Synchronized
    fun saveState(state: PersistedJobState) = atomicWrite(stateFile, json.encodeToString(state))

    @Synchronized
    fun readState(): PersistedJobState? = read(stateFile) { json.decodeFromString<PersistedJobState>(it) }

    private fun atomicWrite(target: File, value: String) {
        val temporary = File(target.parentFile, "${target.name}.tmp")
        temporary.writeText(value, Charsets.UTF_8)
        if (!temporary.renameTo(target)) {
            target.writeText(value, Charsets.UTF_8)
            temporary.delete()
        }
    }

    private fun <T> read(file: File, parser: (String) -> T): T? = runCatching {
        if (!file.exists()) null else parser(file.readText(Charsets.UTF_8))
    }.getOrNull()
}
