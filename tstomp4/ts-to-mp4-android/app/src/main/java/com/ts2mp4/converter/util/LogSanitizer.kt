package com.ts2mp4.converter.util

object LogSanitizer {
    private val sensitiveQuery = Regex("(?i)(key|iv|token|auth)=([^&\\s]+)")
    private val contentUri = Regex("content://[^\\s]+")

    fun sanitize(value: String): String = value
        .replace(sensitiveQuery) { "${it.groupValues[1]}=<redacted>" }
        .replace(contentUri, "content://<redacted>")
}
