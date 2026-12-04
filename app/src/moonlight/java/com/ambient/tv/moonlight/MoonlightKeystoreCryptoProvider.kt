package com.ambient.tv.moonlight

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.limelight.nvstream.http.LimelightCryptoProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Inject
import javax.inject.Singleton
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/**
 * The Moonlight client identity: the certificate Sunshine pairs with and the key that signs the
 * pairing secret and every HTTPS request as TLS client certificate.
 *
 * v3 (current): a software RSA key, stored only sealed with AES-GCM under a non-exportable
 * AndroidKeyStore key in no-backup storage, so backup or Companion cannot clone a paired client.
 * TLS signs with it in Conscrypt's own code. Earlier identities were opaque Keystore keys; for a
 * TLS signature Conscrypt must then ask the Keystore for a raw RSA operation, which some devices'
 * KeyMint refuses (log 2026-12-04, realme RMX3301 / Android 17: AEADBadTagException in
 * CryptoUpcalls.rsaOpWithPrivateKey). Sunshine had accepted the PIN, but the final HTTPS pairing
 * step then failed on every attempt.
 *
 * v1/v2 Keystore identities stay in use only while a host is paired with them; an unused one is
 * replaced by v3 before the next pairing.
 */
@Singleton
class MoonlightKeystoreCryptoProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : LimelightCryptoProvider {
    private val lock = Any()
    /** Preference order of identities from earlier versions (as before: v2, then v1). */
    private val legacyAliases = listOf("ambienttv_moonlight_client_v2", "ambienttv_moonlight_client_v1")
    private val sealingAlias = "ambienttv_moonlight_identity_seal_v3"
    private val identityFile get() = File(context.noBackupFilesDir, "moonlight/client-v3.bin")
    private var cached: Identity? = null

    private class Identity(val certificate: X509Certificate, val privateKey: PrivateKey)

    /**
     * Before pairing: Keystore identities that no host is paired with are removed, so the pairing
     * uses a v3 identity. Identities still in use are kept, so existing pairings stay valid.
     */
    internal fun retireUnusedLegacyIdentity(legacyInUse: Boolean): Boolean = synchronized(lock) {
        if (legacyInUse || identityFile.isFile) return@synchronized false
        val ks = keyStore()
        val present = legacyAliases.filter(ks::containsAlias)
        if (present.isEmpty()) return@synchronized false
        present.forEach(ks::deleteEntry)
        cached = null
        true
    }

    /** Which identity the next request uses, for the pairing log: v3, a legacy alias, or new. */
    internal fun identityKind(): String = synchronized(lock) {
        if (identityFile.isFile) return@synchronized "v3"
        val ks = runCatching { keyStore() }.getOrNull() ?: return@synchronized "unknown"
        legacyAliases.firstOrNull(ks::containsAlias)?.substringAfterLast('_') ?: "new"
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun identity(): Identity = synchronized(lock) {
        cached?.let { current ->
            current.certificate.checkValidity()
            return@synchronized current
        }
        val loaded = loadSealed() ?: legacy() ?: createSealed()
        loaded.certificate.checkValidity()
        cached = loaded
        loaded
    }

    private fun legacy(): Identity? {
        val ks = keyStore()
        val alias = legacyAliases.firstOrNull(ks::containsAlias) ?: return null
        val certificate = ks.getCertificate(alias) as? X509Certificate ?: return null
        val key = ks.getKey(alias, null) as? PrivateKey ?: return null
        return Identity(certificate, key)
    }

    private fun loadSealed(): Identity? {
        val data = MoonlightIdentityFile.read(identityFile) ?: return null
        val sealing = keyStore().getKey(sealingAlias, null) as? SecretKey
        val contents = try {
            MoonlightIdentityFile.open(data, sealing ?: throw IllegalStateException("sealing key missing"))
        } catch (error: Exception) {
            // Unreadable (sealing key lost, file damaged): the identity is gone; hosts must re-pair.
            timber.log.Timber.tag("moonlight").w("Client identity unreadable (%s); creating a new one",
                error.javaClass.simpleName)
            identityFile.delete()
            return null
        }
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(contents.certificateDer.inputStream()) as X509Certificate
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(contents.privateKeyPkcs8))
        contents.privateKeyPkcs8.fill(0)
        return Identity(certificate, key)
    }

    private fun createSealed(): Identity {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val now = System.currentTimeMillis()
        // Same subject and lifetime as before; GameStream hosts only read the key and signature.
        val subject = X500Name("CN=NVIDIA GameStream Client")
        val holder = JcaX509v3CertificateBuilder(
            subject, BigInteger(64, SecureRandom()).add(BigInteger.ONE),
            Date(now - 86_400_000L), Date(now + 20L * 365 * 86_400_000L), subject, pair.public,
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
        val certificate = JcaX509CertificateConverter().getCertificate(holder)
        val pkcs8 = pair.private.encoded
        try {
            MoonlightIdentityFile.write(identityFile,
                MoonlightIdentityFile.seal(MoonlightIdentityFile.Contents(certificate.encoded, pkcs8), sealingKey()))
        } finally {
            pkcs8.fill(0)
        }
        return Identity(certificate, pair.private)
    }

    private fun sealingKey(): SecretKey {
        (keyStore().getKey(sealingAlias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(sealingAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(false)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }.generateKey()
    }

    internal fun resetIdentity() = synchronized(lock) {
        val ks = keyStore()
        legacyAliases.forEach(ks::deleteEntry)
        identityFile.delete()
        ks.deleteEntry(sealingAlias)
        cached = null
    }

    override fun getClientCertificate(): X509Certificate = identity().certificate

    override fun getClientPrivateKey(): PrivateKey = identity().privateKey

    override fun getPemEncodedClientCertificate(): ByteArray {
        val base64 = Base64.encodeToString(identity().certificate.encoded, Base64.NO_WRAP)
        val pem = "-----BEGIN CERTIFICATE-----\n" +
            base64.chunked(64).joinToString("\n") +
            "\n-----END CERTIFICATE-----\n"
        return pem.toByteArray(StandardCharsets.US_ASCII)
    }

    override fun encodeBase64String(data: ByteArray): String =
        Base64.encodeToString(data, Base64.NO_WRAP)
}
