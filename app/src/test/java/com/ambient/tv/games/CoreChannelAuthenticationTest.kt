package com.ambient.tv.games

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CancellationException
import org.junit.Test

class CoreChannelAuthenticationTest {
    @Test fun signedManifestBytesMustBeBothAuthenticAndUnambiguous() {
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
        fun sign(bytes: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(bytes)
            sign()
        }
        fun accepted(text: String, indexed: Boolean) {
            val bytes = text.toByteArray()
            check(authenticateCoreManifestJson(bytes, sign(bytes), publicKey, indexed) == text)
        }
        fun rejected(text: String, indexed: Boolean) {
            val bytes = text.toByteArray()
            val signature = sign(bytes)
            check(verifyCoreChannelSignature(bytes, signature, publicKey))
            check(runCatching { authenticateCoreManifestJson(bytes, signature, publicKey, indexed) }
                .exceptionOrNull() is GameCoreSignatureException)
        }
        for (profile in listOf("baseline", "optimized", "optimized-a57")) {
            val tag = if (profile == "baseline") "cores-1" else "core-experiments-$profile--1"
            val manifest = """{"version":1,"tag":"$tag","created":"2026-11-30T00:00:00Z","profile":"$profile","cores":[]}"""
            accepted(manifest, true)
            accepted(manifest, false)
            for (bad in listOf(manifest.replace("\"version\":1", "\"version\":\"1\""),
                manifest.dropLast(1) + ",\"cores\":[]}",
                manifest.dropLast(1) + ""","extra":{"x":0,"\u0078":1}}""",
                manifest.dropLast(1) + ",\"extra\":NaN}")) {
                rejected(bad, true)
                rejected(bad, false)
            }
            val legacy = """{"tag":"$tag","cores":[]}"""
            accepted(legacy, false)
            rejected(legacy, true)
            val bytes = manifest.toByteArray()
            val signature = sign(bytes)
            val changed = bytes + byteArrayOf(32)
            check(runCatching { authenticateCoreManifestJson(changed, signature, publicKey, true) }
                .exceptionOrNull() is GameCoreSignatureException)
            check(runCatching { authenticateCoreManifestJson(bytes, signature, "not-a-key", true) }
                .exceptionOrNull() is GameCoreSignatureException)
            val cancelled = CancellationException("cancelled")
            check(runCatching { authenticateCoreManifestJson(bytes, signature, publicKey, true) { throw cancelled } }
                .exceptionOrNull() === cancelled)
        }
    }
}
