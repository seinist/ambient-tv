package com.ambient.tv.moonlight

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.limelight.nvstream.http.LimelightCryptoProvider
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import javax.security.auth.x500.X500Principal

/**
 * Moonlight-native client certificate backed by AndroidKeyStore, not a plaintext client.key.
 * The private signing key never leaves the device; backup/Companion cannot clone a paired client.
 *
 * The same key signs the pairing secret (SHA256withRSA) and authenticates every HTTPS request to
 * Sunshine as the TLS client certificate, starting with the last pairing step. The v1 key only
 * allowed SHA-256 with PKCS#1 padding. TLS 1.3 requires RSA-PSS for the client signature, and
 * Conscrypt signs with an opaque Keystore key through raw RSA operations, so the TLS handshake
 * failed after Sunshine had already accepted the pairing. The v2 key allows those operations.
 */
@Singleton
class MoonlightKeystoreCryptoProvider @Inject constructor() : LimelightCryptoProvider {
    private val lock = Any()
    private val legacyAlias = "ambienttv_moonlight_client_v1"
    private val currentAlias = "ambienttv_moonlight_client_v2"

    /** v2 when present or when nothing exists yet; v1 only where a host is still paired with it. */
    private fun alias(ks: KeyStore): String =
        if (!ks.containsAlias(currentAlias) && ks.containsAlias(legacyAlias)) legacyAlias else currentAlias

    /**
     * Before pairing: a v1 key that no host is paired with is replaced by a v2 key. A v1 key that
     * is still in use is kept, so existing pairings stay valid.
     */
    internal fun retireUnusedLegacyIdentity(legacyInUse: Boolean): Boolean = synchronized(lock) {
        val ks = keyStore()
        if (legacyInUse || ks.containsAlias(currentAlias) || !ks.containsAlias(legacyAlias)) return@synchronized false
        ks.deleteEntry(legacyAlias)
        true
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun certificate(): X509Certificate = synchronized(lock) {
        val ks = keyStore()
        val alias = alias(ks)
        (ks.getCertificate(alias) as? X509Certificate)?.let { existing ->
            existing.checkValidity()
            return@synchronized existing
        }
        val now = System.currentTimeMillis()
        val spec = KeyGenParameterSpec.Builder(
            alias,
            // DECRYPT: Conscrypt computes an RSA-PSS signature with an opaque key as a raw RSA operation.
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or KeyProperties.PURPOSE_DECRYPT,
        ).setKeySize(2048)
            // NONE: TLS signs a digest it computed itself; SHA-256: the pairing secret.
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            // PSS for TLS 1.3, PKCS#1 for TLS 1.2 and the GameStream pairing signature.
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(false)
            // The pairing handshake uses the certificate's own signature bytes.
            .setCertificateSubject(X500Principal("CN=NVIDIA GameStream Client"))
            .setCertificateSerialNumber(BigInteger(64, SecureRandom()).add(BigInteger.ONE))
            .setCertificateNotBefore(Date(now - 86_400_000L))
            .setCertificateNotAfter(Date(now + 20L * 365 * 86_400_000L))
            .setUserAuthenticationRequired(false)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            .apply { initialize(spec) }.generateKeyPair()
        val newCert = keyStore().getCertificate(alias) as? X509Certificate
            ?: throw IllegalStateException("Moonlight client certificate not available")
        newCert.checkValidity()
        newCert
    }

    internal fun resetIdentity() = synchronized(lock) {
        val ks = keyStore()
        ks.deleteEntry(currentAlias)
        ks.deleteEntry(legacyAlias)
    }

    override fun getClientCertificate(): X509Certificate = certificate()

    override fun getClientPrivateKey(): PrivateKey {
        certificate()
        return synchronized(lock) {
            keyStore().let { ks -> ks.getKey(alias(ks), null) } as? PrivateKey
                ?: throw IllegalStateException("Moonlight hardware-backed signing key is unavailable")
        }
    }

    override fun getPemEncodedClientCertificate(): ByteArray {
        val base64 = Base64.encodeToString(certificate().encoded, Base64.NO_WRAP)
        val pem = "-----BEGIN CERTIFICATE-----\n" +
            base64.chunked(64).joinToString("\n") +
            "\n-----END CERTIFICATE-----\n"
        return pem.toByteArray(StandardCharsets.US_ASCII)
    }

    override fun encodeBase64String(data: ByteArray): String =
        Base64.encodeToString(data, Base64.NO_WRAP)
}
