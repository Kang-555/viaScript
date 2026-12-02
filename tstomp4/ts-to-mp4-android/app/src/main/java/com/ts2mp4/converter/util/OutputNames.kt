package com.ts2mp4.converter.util

import java.time.Clock
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object OutputNames {
    const val MP4 = ".mp4"
    const val TS = ".ts"

    private val trailingSequence = Regex("[\\s._-]*\\d+[\\s._-]*$")
    private val invalidFileChars = Regex("[\\x00-\\x1f\\x7f/\\\\:*?\"<>|]")
    private val knownExtensions = listOf(".mp4", ".ts", ".tsv", ".m3u8", ".m2ts", ".mov")

    fun fromPlaylist(name: String, extension: String = MP4): String =
        sanitize(name.substringBeforeLast('.')) + extension

    fun fromSources(
        names: List<String>,
        clock: Clock = Clock.systemDefaultZone(),
        extension: String = MP4,
    ): String {
        val stems = names.map { it.substringBeforeLast('.') }
        val cleaned = stems.map { it.replace(trailingSequence, "") }
        val prefix = commonPrefix(cleaned).trim(' ', '.', '_', '-')
        val base = prefix.takeIf { it.length >= 2 } ?: "merged_${timestamp(clock)}"
        return sanitize(base) + extension
    }

    fun normalize(value: String, extension: String = MP4): String {
        var base = value.trim()
        knownExtensions.firstOrNull { base.endsWith(it, ignoreCase = true) }?.let {
            base = base.dropLast(it.length)
        }
        val sanitized = sanitize(base).ifBlank { "merged" }
        return sanitized + extension
    }

    /** Swaps the container extension while keeping the stem untouched. */
    fun withExtension(value: String, extension: String): String = normalize(value, extension)

    private fun commonPrefix(values: List<String>): String {
        if (values.isEmpty()) return ""
        var prefix = values.first()
        for (value in values.drop(1)) {
            var index = 0
            val maximum = minOf(prefix.length, value.length)
            while (index < maximum && prefix[index].equals(value[index], ignoreCase = true)) index++
            prefix = prefix.substring(0, index)
            if (prefix.isEmpty()) break
        }
        return prefix
    }

    private fun sanitize(value: String): String = value.replace(invalidFileChars, "_").trim().take(120)

    private fun timestamp(clock: Clock): String = LocalDateTime.now(clock)
        .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
}
