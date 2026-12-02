package com.ts2mp4.converter.processing

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.ts2mp4.converter.model.SourceItem
import com.ts2mp4.converter.util.Aes128
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

class SegmentStreams(private val resolver: ContentResolver) {
    suspend fun writeAll(
        sources: List<SourceItem>,
        output: OutputStream,
        onProgress: (completedBytes: Long, source: SourceItem) -> Unit,
    ): Long {
        val keyCache = mutableMapOf<String, ByteArray>()
        var completed = 0L
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 16)
        try {
            for (source in sources) {
                coroutineContext.ensureActive()
                val input = resolver.openInputStream(source.uri.toUri())
                    ?: error("Unable to open ${source.name}")
                input.use { stream ->
                    val encryption = source.encryptionInfo
                    if (encryption == null) {
                        copy(stream, output, buffer) { delta ->
                            completed += delta
                            onProgress(completed, source)
                        }
                    } else {
                        val key = keyCache.getOrPut(encryption.keyUri) { readKey(encryption.keyUri) }
                        val counting = ProgressOutputStream(output) { delta ->
                            completed += delta
                            onProgress(completed, source)
                        }
                        val iv = Aes128.parseIv(encryption.ivHex)
                        try {
                            Aes128.decrypt(stream, counting, key, iv)
                        } finally {
                            iv.fill(0)
                        }
                    }
                }
                output.flush()
            }
            return completed
        } finally {
            buffer.fill(0)
            keyCache.values.forEach { it.fill(0) }
        }
    }

    fun validate(source: SourceItem): Result<Unit> = runCatching {
        val clear = if (source.encryptionInfo == null) {
            resolver.openInputStream(source.uri.toUri())?.use { readPrefix(it, 188 * 5) }
                ?: error("Unable to open ${source.name}")
        } else {
            val key = readKey(source.encryptionInfo.keyUri)
            val iv = Aes128.parseIv(source.encryptionInfo.ivHex)
            try {
                resolver.openInputStream(source.uri.toUri())?.use { encrypted ->
                    val cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
                    cipher.init(
                        javax.crypto.Cipher.DECRYPT_MODE,
                        javax.crypto.spec.SecretKeySpec(key, "AES"),
                        javax.crypto.spec.IvParameterSpec(iv),
                    )
                    val encryptedPrefix = readPrefix(encrypted, 188 * 5 + 16)
                    try {
                        val aligned = encryptedPrefix.copyOf(encryptedPrefix.size - encryptedPrefix.size % 16)
                        try {
                            cipher.update(aligned)
                        } finally {
                            aligned.fill(0)
                        }
                    } finally {
                        encryptedPrefix.fill(0)
                    }
                } ?: error("Unable to open ${source.name}")
            } finally {
                key.fill(0)
                iv.fill(0)
            }
        }
        try {
            require(hasTsSync(clear)) { "${source.name} is not a valid MPEG-TS segment or uses the wrong key/IV" }
        } finally {
            clear.fill(0)
        }
    }

    private fun readKey(uri: String): ByteArray {
        val parsedUri = uri.toUri()
        val bytes = resolver.openInputStream(parsedUri)?.use { it.readBytesLimited(4096) }
            ?: error("Unable to open AES key")
        return try {
            Aes128.parseKey(bytes, displayName(parsedUri))
        } finally {
            bytes.fill(0)
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    private suspend fun copy(
        input: InputStream,
        output: OutputStream,
        buffer: ByteArray,
        progress: (Long) -> Unit,
    ): Long {
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            total += count
            progress(count.toLong())
        }
        return total
    }

    private fun hasTsSync(bytes: ByteArray): Boolean {
        if (bytes.size < 188 * 3) return false
        for (offset in 0 until minOf(188, bytes.size)) {
            if (bytes[offset] == 0x47.toByte() &&
                offset + 188 < bytes.size && bytes[offset + 188] == 0x47.toByte() &&
                offset + 376 < bytes.size && bytes[offset + 376] == 0x47.toByte()
            ) return true
        }
        return false
    }

    private fun readPrefix(input: InputStream, limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream(limit)
        val buffer = ByteArray(1024)
        try {
            while (output.size() < limit) {
                val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally {
            buffer.fill(0)
        }
    }

    private fun InputStream.readBytesLimited(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream(limit.coerceAtMost(1024))
        val buffer = ByteArray(512)
        val bytes = try {
            while (output.size() <= limit) {
                val count = read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } finally {
            buffer.fill(0)
        }
        if (bytes.size > limit) {
            bytes.fill(0)
            error("AES key file is unexpectedly large")
        }
        return bytes
    }

    private class ProgressOutputStream(
        private val delegate: OutputStream,
        private val progress: (Long) -> Unit,
    ) : OutputStream() {
        override fun write(value: Int) {
            delegate.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            delegate.write(buffer, offset, length)
            progress(length.toLong())
        }

        override fun flush() = delegate.flush()
    }
}
