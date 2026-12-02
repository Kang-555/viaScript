package com.ts2mp4.converter

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ts2mp4.converter.model.AudioProbe
import com.ts2mp4.converter.model.MergeJob
import com.ts2mp4.converter.model.ProbeResult
import com.ts2mp4.converter.model.ProcessingMode
import com.ts2mp4.converter.model.SourceItem
import com.ts2mp4.converter.processing.Media3Fallback
import com.ts2mp4.mediacore.NativeMediaCore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeMediaCoreDeviceTest {
    @Test
    fun probesAndRemuxesH264AacFixture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureDirectory = File(context.filesDir, "release-fixtures")
        val input = File(fixtureDirectory, "h264-aac.ts")
        assumeTrue("Host-provided release fixture is not installed", input.isFile)

        val outputDirectory = File(requireNotNull(context.getExternalFilesDir(null)), "release-fixtures")
            .apply { mkdirs() }
        val output = File(outputDirectory, "h264-aac-remux.mp4")
        output.delete()
        assertTrue("Native FFmpeg core is unavailable", NativeMediaCore.isAvailable())
        assertTrue(NativeMediaCore.buildInfo(), NativeMediaCore.buildInfo().contains("FFmpeg 9.0.1"))

        val inputProbe = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use {
            NativeMediaCore.probe(it.fd)
        }
        assertNotNull("Native probe failed: ${NativeMediaCore.lastError()}", inputProbe)
        assertEquals("h264", inputProbe?.video?.codec)
        assertTrue(inputProbe?.audio?.any { it.codec == "aac" } == true)

        val result = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
            ParcelFileDescriptor.open(
                output,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                    ParcelFileDescriptor.MODE_READ_WRITE,
            ).use { destination ->
                NativeMediaCore.remux(source.fd, destination.fd)
            }
        }
        assertEquals("Native remux failed: ${NativeMediaCore.lastError()}", 0, result)
        assertTrue("Native remux produced an empty output", output.length() > 0)

        val outputProbe = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY).use {
            NativeMediaCore.probe(it.fd)
        }
        assertNotNull("Output probe failed: ${NativeMediaCore.lastError()}", outputProbe)
        assertEquals("h264", outputProbe?.video?.codec)
        assertTrue(outputProbe?.audio?.any { it.codec == "aac" } == true)
    }

    @Test
    fun preservesHevcAndAllMuxableAudioTracks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.filesDir, "release-fixtures/hevc-ac3-aac.ts")
        assumeTrue("Host-provided HEVC release fixture is not installed", input.isFile)
        val output = File(externalFixtureDirectory(), "hevc-preserved.mp4").apply { delete() }

        val result = remux(input, output)
        assertEquals("Native preserve-codec mux failed: ${NativeMediaCore.lastError()}", 0, result)
        val probe = probe(output)
        assertEquals("hevc", probe?.video?.codec)
        assertEquals(listOf("ac3", "aac"), probe?.audio?.map { it.codec })
    }

    @Test
    fun compatibilityTranscodesVideoAndNonAacAudioWhileKeepingAllTracks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.filesDir, "release-fixtures/hevc-ac3-aac.ts")
        assumeTrue("Host-provided HEVC release fixture is not installed", input.isFile)
        val nativeProbe = probe(input)
        assertNotNull("Source probe failed: ${NativeMediaCore.lastError()}", nativeProbe)
        val sourceProbe = ProbeResult(
            videoCodec = nativeProbe?.video?.codec,
            width = nativeProbe?.video?.width ?: 0,
            height = nativeProbe?.video?.height ?: 0,
            frameRate = nativeProbe?.video?.frameRate ?: 0.0,
            audioTracks = nativeProbe?.audio.orEmpty().map {
                AudioProbe(it.codec, it.channels, it.sampleRate)
            },
            durationUs = nativeProbe?.durationUs ?: 0,
        )
        val source = SourceItem(
            uri = input.toURI().toString(),
            name = input.name,
            size = input.length(),
            order = 0,
            probeResult = sourceProbe,
        )
        val job = MergeJob(
            id = "device-compatibility-test",
            sources = listOf(source),
            outputTreeUri = "unused",
            outputName = "compatibility.mp4",
            mode = ProcessingMode.CompatibilityTranscode,
        )
        val outputDirectory = externalFixtureDirectory()
        val videoOnly = File(outputDirectory, "compatibility-video-only.mp4").apply { delete() }
        val output = File(outputDirectory, "compatibility.mp4").apply { delete() }
        val diagnostics = mutableListOf<String>()

        withTimeout(120_000) {
            Media3Fallback(context).transform(input, videoOnly, job, diagnostics::add)
        }
        assertEquals("h264", probe(videoOnly)?.video?.codec)
        val muxResult = ParcelFileDescriptor.open(videoOnly, ParcelFileDescriptor.MODE_READ_ONLY).use { video ->
            ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use { sourceFile ->
                ParcelFileDescriptor.open(
                    output,
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                        ParcelFileDescriptor.MODE_READ_WRITE,
                ).use { destination ->
                    NativeMediaCore.muxTranscodedVideo(video.fd, sourceFile.fd, destination.fd)
                }
            }
        }
        assertEquals("Compatibility mux failed: ${NativeMediaCore.lastError()}", 0, muxResult)
        val outputProbe = probe(output)
        assertEquals("h264", outputProbe?.video?.codec)
        assertEquals(listOf("aac", "aac"), outputProbe?.audio?.map { it.codec })
        assertTrue(diagnostics.any { it.contains("video=H.264") })
    }

    @Test
    fun remuxesMultipleSegmentsWithResetTimestampsThroughPipe() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureDirectory = File(context.filesDir, "release-fixtures")
        val segments = listOf(
            File(fixtureDirectory, "segment-001.ts"),
            File(fixtureDirectory, "segment-002.ts"),
        )
        assumeTrue("Host-provided multi-segment fixtures are not installed", segments.all(File::isFile))
        val output = File(externalFixtureDirectory(), "multi-segment.mp4").apply { delete() }

        val result = withTimeout(30_000) {
            supervisorScope {
                val pipe = ParcelFileDescriptor.createReliablePipe()
                val writer = async(Dispatchers.IO) {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { sink ->
                        segments.forEach { segment -> segment.inputStream().use { it.copyTo(sink) } }
                    }
                }
                val remuxer = async(Dispatchers.IO) {
                    pipe[0].use { source ->
                        ParcelFileDescriptor.open(
                            output,
                            ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                                ParcelFileDescriptor.MODE_READ_WRITE,
                        ).use { destination -> NativeMediaCore.remux(source.fd, destination.fd) }
                    }
                }
                val code = remuxer.await()
                val writerFailure = runCatching { writer.await() }.exceptionOrNull()
                if (code >= 0 && writerFailure != null) throw writerFailure
                code
            }
        }
        assertEquals("Multi-segment remux failed: ${NativeMediaCore.lastError()}", 0, result)
        val outputProbe = probe(output)
        assertEquals("h264", outputProbe?.video?.codec)
        assertTrue(outputProbe?.audio?.any { it.codec == "aac" } == true)
        assertTrue("Merged duration is unexpectedly short", (outputProbe?.durationUs ?: 0) >= 2_500_000)
    }

    private fun remux(input: File, output: File): Int =
        ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY).use { source ->
            ParcelFileDescriptor.open(
                output,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or
                    ParcelFileDescriptor.MODE_READ_WRITE,
            ).use { destination -> NativeMediaCore.remux(source.fd, destination.fd) }
        }

    private fun probe(file: File) = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
        NativeMediaCore.probe(it.fd)
    }

    private fun externalFixtureDirectory(): File {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return File(requireNotNull(context.getExternalFilesDir(null)), "release-fixtures").apply { mkdirs() }
    }
}
