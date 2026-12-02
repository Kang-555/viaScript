package com.ts2mp4.converter.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Aes128Test {
    @Test
    fun parsesRawAndHexKeys() {
        val raw = ByteArray(16) { it.toByte() }
        assertArrayEquals(raw, Aes128.parseKey(raw))
        assertArrayEquals(raw, Aes128.parseKey(raw.joinToString("") { "%02x".format(it) }.toByteArray()))
    }

    @Test
    fun keyExtensionTreatsAsciiHexCharactersAsRawBytes() {
        val raw = "0123456789abcdef".toByteArray()
        assertArrayEquals(raw, Aes128.parseKey(raw, "video.key"))
        assertThrows(IllegalArgumentException::class.java) { Aes128.parseKey(raw, "video.txt") }
    }

    @Test
    fun sequenceIvIsBigEndian() {
        assertEquals("00000000000000000000000001020304", Aes128.sequenceIv(0x01020304).toHex())
    }

    @Test
    fun decryptsCbcPkcs7Stream() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (15 - it).toByte() }
        val clear = ByteArray(188 * 3) { (it % 251).toByte() }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(clear)
        val output = ByteArrayOutputStream()
        Aes128.decrypt(ByteArrayInputStream(encrypted), output, key, iv)
        assertArrayEquals(clear, output.toByteArray())
    }

    @Test
    fun rejectsWrongKeyPadding() {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = cipher.doFinal(ByteArray(188 * 3) { 0x47 })
        assertThrows(Exception::class.java) {
            Aes128.decrypt(ByteArrayInputStream(encrypted), ByteArrayOutputStream(), ByteArray(16) { 0x55 }, iv)
        }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
