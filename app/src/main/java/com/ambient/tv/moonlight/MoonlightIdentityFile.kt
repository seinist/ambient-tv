package com.ambient.tv.moonlight

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Storage format of the Moonlight client identity (certificate and PKCS#8 private key), sealed
 * with AES-256-GCM under a key the caller keeps in AndroidKeyStore. Kept free of Android and
 * Moonlight classes so it can be tested on the JVM.
 *
 * Layout: magic "AMLC3" + version byte, 12-byte IV, then GCM ciphertext of
 * [u32 certificate length][certificate DER][PKCS#8 key]. The header is authenticated as AAD.
 */
internal object MoonlightIdentityFile {
    private val MAGIC = byteArrayOf('A'.code.toByte(), 'M'.code.toByte(), 'L'.code.toByte(), 'C'.code.toByte(), '3'.code.toByte(), 1)
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_BYTES = 64 * 1024

    class Contents(val certificateDer: ByteArray, val privateKeyPkcs8: ByteArray)

    fun seal(contents: Contents, key: SecretKey, random: SecureRandom = SecureRandom()): ByteArray {
        require(contents.certificateDer.isNotEmpty() && contents.privateKeyPkcs8.isNotEmpty())
        val plain = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use {
                it.writeInt(contents.certificateDer.size)
                it.write(contents.certificateDer)
                it.write(contents.privateKeyPkcs8)
            }
        }.toByteArray()
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // AndroidKeyStore chooses its own IV for encryption; take whichever the cipher used.
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        } catch (_: java.security.InvalidAlgorithmParameterException) {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        }
        val usedIv = cipher.iv ?: iv
        require(usedIv.size == IV_BYTES)
        cipher.updateAAD(MAGIC)
        val sealed = cipher.doFinal(plain)
        plain.fill(0)
        return MAGIC + usedIv + sealed
    }

    fun open(data: ByteArray, key: SecretKey): Contents {
        if (data.size !in (MAGIC.size + IV_BYTES + TAG_BITS / 8 + 5)..MAX_BYTES ||
            !data.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw IOException("Not a Moonlight identity file")
        val iv = data.copyOfRange(MAGIC.size, MAGIC.size + IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        val plain = cipher.doFinal(data, MAGIC.size + IV_BYTES, data.size - MAGIC.size - IV_BYTES)
        try {
            DataInputStream(plain.inputStream()).use { input ->
                val certificateLength = input.readInt()
                if (certificateLength !in 1..(plain.size - 5)) throw IOException("Damaged Moonlight identity file")
                val certificate = ByteArray(certificateLength).also(input::readFully)
                val privateKey = plain.copyOfRange(4 + certificateLength, plain.size)
                return Contents(certificate, privateKey)
            }
        } finally {
            plain.fill(0)
        }
    }

    /** Replace [target] atomically: a crash leaves either the old or the new identity. */
    fun write(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.outputStream().use { stream ->
            stream.write(data)
            stream.fd.sync()
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            throw IOException("Could not store the Moonlight identity")
        }
    }

    fun read(target: File): ByteArray? =
        target.takeIf { it.isFile }?.let { file ->
            if (file.length() !in 1..MAX_BYTES.toLong()) throw IOException("Moonlight identity file out of bounds")
            file.readBytes()
        }
}
