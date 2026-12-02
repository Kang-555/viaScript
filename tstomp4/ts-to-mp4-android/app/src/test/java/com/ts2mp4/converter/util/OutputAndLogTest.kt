package com.ts2mp4.converter.util

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OutputAndLogTest {
    @Test
    fun derivesCommonPrefixOrTimestamp() {
        assertEquals("episode.mp4", OutputNames.fromSources(listOf("episode001.ts", "episode002.ts")))
        val clock = Clock.fixed(Instant.parse("2026-08-29T12:34:56Z"), ZoneOffset.UTC)
        assertEquals("merged_20260829_123456.mp4", OutputNames.fromSources(listOf("a1.ts", "b2.ts"), clock))
    }

    @Test
    fun redactsUrisAndSecrets() {
        val sanitized = LogSanitizer.sanitize("content://provider/private key=001122 iv=aabb")
        assertFalse(sanitized.contains("private"))
        assertFalse(sanitized.contains("001122"))
        assertFalse(sanitized.contains("aabb"))
    }
}
