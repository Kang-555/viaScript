package com.ts2mp4.converter.processing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscodeOutputPolicyTest {
    @Test
    fun acceptsH264VideoOnlyFallback() {
        assertTrue(TranscodeOutputPolicy.keepsCompatibilityVideoCodec("video/avc"))
        assertFalse(TranscodeOutputPolicy.keepsCompatibilityVideoCodec("video/hevc"))
        assertFalse(TranscodeOutputPolicy.keepsCompatibilityVideoCodec(null))
    }

    @Test
    fun acceptsRotationAndSmallEncoderAlignment() {
        assertTrue(TranscodeOutputPolicy.isAlignmentOnlyChange(1280, 2276, 2272, 1280))
        assertTrue(TranscodeOutputPolicy.isAlignmentOnlyChange(1920, 1080, 1080, 1920))
        assertFalse(TranscodeOutputPolicy.hasDimensionChangeIgnoringRotation(1920, 1080, 1080, 1920))
        assertTrue(TranscodeOutputPolicy.hasDimensionChangeIgnoringRotation(1280, 2276, 2272, 1280))
    }

    @Test
    fun rejectsMaterialResolutionReduction() {
        assertFalse(TranscodeOutputPolicy.isAlignmentOnlyChange(3840, 2160, 1920, 1080))
        assertFalse(TranscodeOutputPolicy.isAlignmentOnlyChange(1280, 2276, 2256, 1280))
    }
}
