package com.ts2mp4.converter.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelContractTest {
    @Test
    fun onlyH264WithAacIsMarkedBroadlyCompatible() {
        assertTrue(
            ProbeResult("h264", audioTracks = listOf(AudioProbe("aac", 2, 48_000))).isBroadlyCompatible,
        )
        assertFalse(ProbeResult("hevc", audioTracks = listOf(AudioProbe("aac", 2, 48_000))).isBroadlyCompatible)
        assertFalse(ProbeResult("h264", audioTracks = listOf(AudioProbe("ac3", 6, 48_000))).isBroadlyCompatible)
    }

    @Test
    fun progressIsBoundedAndHandlesUnknownTotals() {
        assertEquals(0, JobProgress(completedBytes = 10, totalBytes = 0).percent)
        assertEquals(50, JobProgress(completedBytes = 50, totalBytes = 100).percent)
        assertEquals(100, JobProgress(completedBytes = 150, totalBytes = 100).percent)
    }
}
