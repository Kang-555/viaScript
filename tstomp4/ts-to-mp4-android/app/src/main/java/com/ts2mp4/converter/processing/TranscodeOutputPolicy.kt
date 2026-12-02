package com.ts2mp4.converter.processing

import kotlin.math.abs

internal object TranscodeOutputPolicy {
    const val MAX_ALIGNMENT_DELTA_PX = 8

    fun keepsCompatibilityVideoCodec(videoMime: String?): Boolean =
        videoMime.equals("video/avc", ignoreCase = true)

    /** Compares encoded dimensions without treating a 90/270 degree rotation as resizing. */
    fun isAlignmentOnlyChange(
        expectedWidth: Int,
        expectedHeight: Int,
        actualWidth: Int,
        actualHeight: Int,
    ): Boolean {
        if (expectedWidth <= 0 || expectedHeight <= 0 || actualWidth <= 0 || actualHeight <= 0) return true
        val expected = listOf(expectedWidth, expectedHeight).sorted()
        val actual = listOf(actualWidth, actualHeight).sorted()
        return abs(expected[0] - actual[0]) <= MAX_ALIGNMENT_DELTA_PX &&
            abs(expected[1] - actual[1]) <= MAX_ALIGNMENT_DELTA_PX
    }

    fun hasDimensionChangeIgnoringRotation(
        expectedWidth: Int,
        expectedHeight: Int,
        actualWidth: Int,
        actualHeight: Int,
    ): Boolean {
        val expected = listOf(expectedWidth, expectedHeight).sorted()
        val actual = listOf(actualWidth, actualHeight).sorted()
        return expected != actual
    }
}
