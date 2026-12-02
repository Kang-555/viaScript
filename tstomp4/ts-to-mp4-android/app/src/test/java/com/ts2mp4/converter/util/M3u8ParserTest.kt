package com.ts2mp4.converter.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M3u8ParserTest {
    private val resolver: (String) -> String? = { "content://local/${it.trim('"')}" }

    @Test
    fun derivesIvFromMediaSequenceAndHandlesKeyRotation() {
        val playlist = M3u8Parser(resolver).parse(
            """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:42
            #EXT-X-KEY:METHOD=AES-128,URI="first.key"
            #EXTINF:5,
            00042.ts
            #EXT-X-KEY:METHOD=AES-128,URI="second.key",IV=0x000000000000000000000000000000ff
            #EXTINF:5,
            00043.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:5,
            00044.ts
            """.trimIndent(),
        )
        assertTrue(playlist.encrypted)
        assertEquals(42L, playlist.segments[0].mediaSequence)
        assertEquals("0000000000000000000000000000002a", playlist.segments[0].ivHex)
        assertEquals("000000000000000000000000000000ff", playlist.segments[1].ivHex)
        assertEquals(null, playlist.segments[2].keyUri)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsRemoteReferences() {
        M3u8Parser(resolver).parse("#EXTM3U\nhttps://example.com/segment.ts")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsSampleAes() {
        M3u8Parser(resolver).parse("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=key\nsegment.ts")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFmp4AndByteRangePlaylists() {
        M3u8Parser(resolver).parse("#EXTM3U\n#EXT-X-MAP:URI=init.mp4\nsegment.m4s")
    }
}
