package com.ts2mp4.converter.util

import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object Aes128 {
    private val hexPattern = Regex("^[0-9a-fA-F]{32}$")

    fun parseKey(bytes: ByteArray, fileName: String? = null): ByteArray {
        when (fileName?.substringAfterLast('.', "")?.lowercase()) {
            "key" -> {
                require(bytes.size == 16) { "${fileName} must contain exactly 16 raw bytes" }
                return bytes.copyOf()
            }
            "txt" -> return parseHexKey(bytes, fileName)
        }
        if (bytes.size == 16 && !looksLikeHexText(bytes)) return bytes.copyOf()
        return parseHexKey(bytes, fileName)
    }

    private fun parseHexKey(bytes: ByteArray, fileName: String?): ByteArray {
        val text = bytes.toString(Charsets.UTF_8).trim().removePrefix("0x")
        require(hexPattern.matches(text)) {
            if (fileName?.endsWith(".txt", ignoreCase = true) == true) {
                "$fileName must contain exactly 32 hexadecimal digits"
            } else {
                "${fileName ?: "Key"} must contain 16 raw bytes or 32 hexadecimal digits"
            }
        }
        return hexToBytes(text)
    }

    fun parseIv(value: String?): ByteArray {
        val normalized = value.orEmpty().trim().removePrefix("0x")
        if (normalized.isEmpty()) return ByteArray(16)
        require(hexPattern.matches(normalized)) { "IV must contain exactly 32 hexadecimal digits" }
        return hexToBytes(normalized)
    }

    fun sequenceIv(sequence: Long): ByteArray = ByteArray(16).also { output ->
        var value = sequence
        for (index in 15 downTo 8) {
            output[index] = (value and 0xff).toByte()
            value = value ushr 8
        }
    }

    fun decrypt(input: InputStream, output: OutputStream, key: ByteArray, iv: ByteArray, bufferSize: Int = 256 * 1024): Long {
        require(key.size == 16) { "AES-128 key must be 16 bytes" }
        require(iv.size == 16) { "AES-CBC IV must be 16 bytes" }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return CipherInputStream(input, cipher).use { decrypted ->
            val buffer = ByteArray(bufferSize)
            try {
                var total = 0L
                while (true) {
                    val count = decrypted.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    total += count
                }
                total
            } finally {
                buffer.fill(0)
            }
        }
    }

    fun hexToBytes(value: String): ByteArray {
        require(value.length % 2 == 0)
        return ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun looksLikeHexText(value: ByteArray): Boolean = value.all {
        it.toInt().toChar().isWhitespace() || it.toInt().toChar().isDigit() || it.toInt().toChar().lowercaseChar() in 'a'..'f'
    }
}
