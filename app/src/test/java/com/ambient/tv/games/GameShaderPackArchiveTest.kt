package com.ambient.tv.games

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GameShaderPackArchiveTest {
    private val pair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val publicKey = Base64.getEncoder().encodeToString(pair.public.encoded)
    private val fragment = """
        precision highp float;
        uniform sampler2D texture;
        varying highp vec2 coords;
        void main() { gl_FragColor = texture2D(texture, coords); }
    """.trimIndent().toByteArray()

    private fun signedZip(
        fragmentBytes: ByteArray = fragment,
        filename: String = "shaders/pixel.frag",
        signedHash: String = GameShaderPackArchive.digest(fragment),
        signed: Boolean = true,
        add: Pair<String, ByteArray>? = null,
        version: Int = 1,
        sourceFormat: String = "fragment",
        scale: Int = 1,
        nativePasses: List<GameShaderNativePass> = emptyList(),
    ): ByteArray {
        val metadata = GameShaderPackManifest(
            version = version,
            id = "sample",
            title = "Sample",
            presets = listOf(GameShaderPackPreset(
                id = "pixel", title = "Pixel", category = "scaling",
                sha256 = signedHash, license = "MIT", sourceUrl = "https://example.org/source",
                sourceFormat = sourceFormat, scale = scale, nativePasses = nativePasses,
            )),
        )
        val manifest = Json.encodeToString(metadata).toByteArray()
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(if (signed) manifest else "unrelated".toByteArray())
            sign()
        }
        return ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { zip ->
                fun entry(name: String, data: ByteArray) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
                entry("manifest.json", manifest)
                entry("manifest.sig", sig)
                entry(filename, fragmentBytes)
                if (add != null) entry(add.first, add.second)
            }
        }.toByteArray()
    }

    private fun verify(bytes: ByteArray) =
        GameShaderPackArchive.verify(ByteArrayInputStream(bytes), publicKey)

    @Test fun acceptsVettedSourceAndPinnedSignature() {
        val verified = verify(signedZip())
        assertEquals("sample", verified.manifest.id)
        assertEquals("pixel", verified.manifest.presets.single().id)
        assertEquals(fragment.toList(), verified.shaderSources.values.single().toList())
    }

    @Test fun rejectsUntrustedOrTamperedShaderSources() {
        assertThrows(IOException::class.java) { verify(signedZip(signed = false)) }
        assertThrows(IOException::class.java) { verify(signedZip(fragmentBytes = fragment + byteArrayOf(1))) }
        assertThrows(IOException::class.java) { verify(signedZip(signedHash = "0".repeat(64))) }
    }

    @Test fun blocksTraversalUnknownFilesAndOversizedAssets() {
        assertThrows(IOException::class.java) { verify(signedZip(filename = "../escape.frag")) }
        assertThrows(IOException::class.java) { verify(signedZip(filename = "shaders/../pixel.frag")) }
        assertThrows(IOException::class.java) {
            verify(signedZip(add = "unlisted.frag" to fragment))
        }
        assertThrows(IOException::class.java) {
            verify(signedZip(fragmentBytes = ByteArray(16 * 1024 + 1) { 88 }))
        }
        assertTrue(GameShaderPackArchive.MAX_ARCHIVE_BYTES < 1024 * 1024)
    }

    @Test fun acceptsSignedV2RetroarchProgramsButRejectsUnsupportedFormats() {
        val program = """
            #if defined(VERTEX)
            attribute vec4 VertexCoord;
            attribute vec4 TexCoord;
            void main() { gl_Position = VertexCoord; }
            #elif defined(FRAGMENT)
            precision highp float;
            uniform sampler2D Texture;
            void main() { gl_FragColor = texture2D(Texture, vec2(0.0)); }
            #endif
        """.trimIndent().toByteArray()
        fun archive(version: Int, format: String, scale: Int) = signedZip(
            fragmentBytes = program, signedHash = GameShaderPackArchive.digest(program),
            version = version, sourceFormat = format, scale = scale,
        )
        assertEquals(2, verify(archive(2, "retroarch-glsl", 2)).manifest.version)
        assertThrows(IOException::class.java) { verify(archive(1, "retroarch-glsl", 2)) }
        assertThrows(IOException::class.java) { verify(archive(2, "retroarch-glsl", 10)) }
        assertThrows(IOException::class.java) { verify(archive(2, "slang", 1)) }
    }

    @Test fun signedNativeClosureMustBeCompleteAndBounded() {
        val program = """
            #if defined(VERTEX)
            attribute vec4 VertexCoord;
            attribute vec4 TexCoord;
            void main() { gl_Position = VertexCoord; }
            #elif defined(FRAGMENT)
            precision highp float;
            uniform sampler2D Texture;
            void main() { gl_FragColor = texture2D(Texture, vec2(0.0)); }
            #endif
        """.trimIndent().toByteArray()
        val slang = """
            #version 450
            #pragma stage vertex
            void main() {}
            #pragma stage fragment
            void main() {}
        """.trimIndent().toByteArray()
        val nativePass = GameShaderNativePass(GameShaderPackArchive.digest(slang), 1, false)
        fun archive(version: Int = 3, stages: List<GameShaderNativePass> = listOf(nativePass),
                    entry: Pair<String, ByteArray>? = "slang/pixel-0.slang" to slang) =
            signedZip(fragmentBytes = program, signedHash = GameShaderPackArchive.digest(program),
                version = version, sourceFormat = "retroarch-glsl", nativePasses = stages, add = entry)
        assertEquals(2, verify(archive()).shaderSources.size)
        assertThrows(IOException::class.java) { verify(archive(version = 2)) }
        assertThrows(IOException::class.java) { verify(archive(entry = null)) }
        assertThrows(IOException::class.java) { verify(archive(entry = "slang/pixel-0.slang" to (slang + 1.toByte()))) }
        assertThrows(IOException::class.java) { verify(archive(stages = listOf(nativePass.copy(scale = 4)))) }
        assertThrows(IOException::class.java) { verify(archive(stages = List(3) { nativePass })) }
        val include = slang + "\n#include \"../escape.slang\"".toByteArray()
        assertThrows(IOException::class.java) {
            verify(archive(stages = listOf(nativePass.copy(sha256 = GameShaderPackArchive.digest(include))),
                entry = "slang/pixel-0.slang" to include))
        }
    }

    @Test fun missingTrustedKeyFailsClosed() {
        assertThrows(IOException::class.java) {
            GameShaderPackArchive.verify(ByteArrayInputStream(signedZip()), "")
        }
    }
}
