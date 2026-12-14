package com.ambient.tv.moonlight

import java.io.IOException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MoonlightIdentityFileTest {
    @get:Rule val temp = TemporaryFolder()

    private fun aesKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val contents = MoonlightIdentityFile.Contents(ByteArray(900) { it.toByte() }, ByteArray(1200) { (it * 7).toByte() })

    @Test fun roundTripsCertificateAndKey() {
        val key = aesKey()
        val opened = MoonlightIdentityFile.open(MoonlightIdentityFile.seal(contents, key), key)
        assertArrayEquals(contents.certificateDer, opened.certificateDer)
        assertArrayEquals(contents.privateKeyPkcs8, opened.privateKeyPkcs8)
    }

    @Test fun doesNotStoreTheKeyInClear() {
        val sealed = MoonlightIdentityFile.seal(contents, aesKey())
        val needle = contents.privateKeyPkcs8.copyOfRange(100, 132)
        assertFalse(sealed.toList().windowed(needle.size).any { it == needle.toList() })
    }

    @Test fun rejectsAnotherKeyOrAnyChangedByte() {
        val key = aesKey()
        val sealed = MoonlightIdentityFile.seal(contents, key)
        assertThrows(AEADBadTagException::class.java) { MoonlightIdentityFile.open(sealed, aesKey()) }
        for (index in listOf(0, 6, 20, sealed.size - 1)) {
            val changed = sealed.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows("byte $index", Exception::class.java) { MoonlightIdentityFile.open(changed, key) }
        }
        assertThrows(IOException::class.java) { MoonlightIdentityFile.open(ByteArray(10), key) }
    }

    @Test fun writesAtomicallyAndReadsBack() {
        val file = temp.root.resolve("moonlight/client-v3.bin")
        MoonlightIdentityFile.write(file, byteArrayOf(1, 2, 3))
        MoonlightIdentityFile.write(file, byteArrayOf(4, 5))
        assertArrayEquals(byteArrayOf(4, 5), MoonlightIdentityFile.read(file))
        assertFalse(temp.root.resolve("moonlight/client-v3.bin.tmp").exists())
        assertArrayEquals(null, MoonlightIdentityFile.read(temp.root.resolve("missing.bin")))
    }
}
