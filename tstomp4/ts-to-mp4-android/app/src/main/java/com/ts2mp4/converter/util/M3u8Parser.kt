package com.ts2mp4.converter.util

data class HlsSegment(
    val path: String,
    val uri: String,
    val mediaSequence: Long,
    val keyUri: String? = null,
    val ivHex: String? = null,
)

data class HlsPlaylist(
    val segments: List<HlsSegment>,
    val encrypted: Boolean,
)

class M3u8Parser(private val resolveLocalUri: (String) -> String?) {
    fun parse(text: String): HlsPlaylist {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        require(lines.firstOrNull() == "#EXTM3U") { "Not an M3U8 playlist" }
        require(lines.none { it.startsWith("#EXT-X-STREAM-INF") }) { "Master playlists are not supported" }
        require(lines.none { it.startsWith("#EXT-X-MAP") }) { "fMP4 playlists are not supported" }
        require(lines.none { it.startsWith("#EXT-X-BYTERANGE") }) { "Byte-range playlists are not supported" }

        var nextSequence = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }
            ?.substringAfter(':')?.toLongOrNull() ?: 0L
        var currentKeyPath: String? = null
        var currentIv: String? = null
        var encrypted = false
        val output = mutableListOf<HlsSegment>()

        for (line in lines) {
            if (line.startsWith("#EXT-X-KEY:")) {
                val attributes = parseAttributes(line.substringAfter(':'))
                when (attributes["METHOD"]?.uppercase()) {
                    "NONE" -> {
                        currentKeyPath = null
                        currentIv = null
                    }
                    "AES-128" -> {
                        require(attributes["KEYFORMAT"] == null || attributes["KEYFORMAT"].equals("identity", true)) {
                            "Only identity AES-128 keys are supported"
                        }
                        val keyPath = requireNotNull(attributes["URI"]) { "AES-128 key URI is missing" }
                        rejectRemote(keyPath)
                        currentKeyPath = keyPath
                        currentIv = attributes["IV"]?.removePrefix("0x")?.removePrefix("0X")
                        currentIv?.let { require(Regex("^[0-9a-fA-F]{32}$").matches(it)) { "Invalid AES-128 IV" } }
                        encrypted = true
                    }
                    "SAMPLE-AES" -> throw IllegalArgumentException("SAMPLE-AES is not supported")
                    else -> throw IllegalArgumentException("Unsupported HLS encryption method")
                }
                continue
            }
            if (line.startsWith('#')) continue
            rejectRemote(line)
            val pathWithoutQuery = line.substringBefore('?')
            require(pathWithoutQuery.endsWith(".ts", true) || pathWithoutQuery.endsWith(".tsv", true)) {
                "Only MPEG-TS segments are supported: $line"
            }
            val segmentUri = requireNotNull(resolveLocalUri(line)) { "Missing local segment: $line" }
            val keyUri = currentKeyPath?.let { requireNotNull(resolveLocalUri(it)) { "Missing local key: $it" } }
            val iv = if (keyUri == null) null else currentIv ?: Aes128.sequenceIv(nextSequence).toHex()
            output += HlsSegment(line, segmentUri, nextSequence, keyUri, iv)
            nextSequence++
        }
        require(output.isNotEmpty()) { "Playlist contains no local TS segments" }
        return HlsPlaylist(output, encrypted)
    }

    private fun rejectRemote(value: String) {
        val decoded = value.trim().trim('"')
        require(!decoded.contains("://") && !decoded.startsWith('/') && !decoded.startsWith("\\")) {
            "Remote or absolute playlist references are not supported: $decoded"
        }
        require(decoded.split('/', '\\').none { it == ".." }) { "Parent directory references are not supported" }
    }

    private fun parseAttributes(value: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var start = 0
        var quoted = false
        val fields = mutableListOf<String>()
        value.forEachIndexed { index, char ->
            if (char == '"') quoted = !quoted
            if (char == ',' && !quoted) {
                fields += value.substring(start, index)
                start = index + 1
            }
        }
        fields += value.substring(start)
        for (field in fields) {
            val split = field.indexOf('=')
            if (split > 0) result[field.substring(0, split).trim()] = field.substring(split + 1).trim().trim('"')
        }
        return result
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
