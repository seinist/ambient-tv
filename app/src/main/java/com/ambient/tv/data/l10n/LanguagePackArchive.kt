package com.ambient.tv.data.l10n

import android.content.Context
import android.content.pm.PackageManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.ZipInputStream

/** The file is not a language pack for this app (format, content or signature). */
class InvalidLanguagePack(message: String, cause: Throwable? = null) : IOException(message, cause)

/** pack.json plus its signature, read from a downloaded or user-selected ZIP. */
class LanguagePackArchive(val payload: ByteArray, val signature: ByteArray) {
    companion object {
        const val PAYLOAD = "pack.json"
        const val SIGNATURE = "pack.json.sig"
        const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024
        private const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
        private const val MAX_SIGNATURE_BYTES = 2048

        fun archiveName(tag: String) = "ambient-tv-lang-$tag.zip"

        /** Exactly the two entries; anything else (paths, extra files, oversize content) is rejected. */
        fun read(bytes: ByteArray): LanguagePackArchive {
            if (bytes.size > MAX_ARCHIVE_BYTES) throw InvalidLanguagePack("Language pack too large")
            var payload: ByteArray? = null
            var signature: ByteArray? = null
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val limit = when (entry.name) {
                        PAYLOAD -> MAX_PAYLOAD_BYTES
                        SIGNATURE -> MAX_SIGNATURE_BYTES
                        else -> throw InvalidLanguagePack("Unexpected file in language pack: ${entry.name.take(80)}")
                    }
                    if (entry.isDirectory) throw InvalidLanguagePack("Unexpected folder in language pack")
                    val data = readBounded(zip, limit)
                    when (entry.name) {
                        PAYLOAD -> { if (payload != null) throw InvalidLanguagePack("Duplicate language pack entry"); payload = data }
                        else -> { if (signature != null) throw InvalidLanguagePack("Duplicate language pack entry"); signature = data }
                    }
                }
            }
            return LanguagePackArchive(
                payload ?: throw InvalidLanguagePack("Not a language pack"),
                signature ?: throw InvalidLanguagePack("Unsigned language pack"),
            )
        }

        private fun readBounded(input: ZipInputStream, limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > limit) throw InvalidLanguagePack("Language pack entry too large")
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}

/**
 * Packs are signed with the APK signing key (scripts/lang_packs.py), so the app trusts exactly
 * what its own signer published. Packs are only ever signed with the release key (GitHub and
 * `./build.sh lang-packs`), so debug builds accept none; they bundle languages via LANG_BUILTIN.
 */
class LanguagePackSignature(private val keys: List<PublicKey>) {
    /** Number of trusted signing keys (0 for a debug-signed app). */
    internal val keyCount: Int get() = keys.size

    fun verify(payload: ByteArray, signature: ByteArray): Boolean = keys.any { key ->
        val algorithm = when (key.algorithm) {
            "RSA" -> "SHA256withRSA"
            "EC" -> "SHA256withECDSA"
            else -> return@any false
        }
        runCatching {
            Signature.getInstance(algorithm).run {
                initVerify(key)
                update(payload)
                verify(signature)
            }
        }.getOrDefault(false)
    }

    companion object {
        /** Subject of the SDK debug keystore; its key is effectively public. */
        private val DEBUG_SUBJECT = javax.security.auth.x500.X500Principal("CN=Android Debug, O=Android, C=US")

        fun forApp(context: Context): LanguagePackSignature {
            val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signers = info.signingInfo?.apkContentsSigners.orEmpty()
            val factory = CertificateFactory.getInstance("X.509")
            return fromCertificates(signers.mapNotNull { signer ->
                runCatching {
                    factory.generateCertificate(ByteArrayInputStream(signer.toByteArray())) as X509Certificate
                }.getOrNull()
            })
        }

        /**
         * Only the release key vouches for packs: an APK signed with the Android debug key
         * trusts none, since anyone can sign with that key. Debug builds bundle languages instead.
         */
        internal fun fromCertificates(certificates: List<X509Certificate>): LanguagePackSignature =
            LanguagePackSignature(certificates.filter { it.subjectX500Principal != DEBUG_SUBJECT }.map { it.publicKey })
    }
}
