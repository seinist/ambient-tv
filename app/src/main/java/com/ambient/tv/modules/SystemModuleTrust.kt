package com.ambient.tv.modules

/**
 * Which key authenticates a module catalog depends only on its tag:
 * GitHub catalogs use the pinned core channel key, local catalogs
 * ("modules-local-*", built by ./build.sh modular-local) the APK signing
 * certificate. Neither key can vouch for the other kind of catalog.
 */
internal class SystemModuleTrust(
    private val channelKey: String,
    /** Verifies a signature against the app's own signing certificate(s); null without a context. */
    private val localVerifier: (() -> ((ByteArray, ByteArray) -> Boolean)?)? = null,
) {
    val channelEnabled: Boolean get() = channelKey.isNotBlank()

    fun maxSignatureBytes(tag: String): Int =
        if (SystemModuleChannel.isLocalTag(tag)) SystemModuleChannel.MAX_LOCAL_SIGNATURE_BYTES
        else SystemModuleChannel.MAX_CHANNEL_SIGNATURE_BYTES

    fun authenticate(manifest: ByteArray, signature: ByteArray, tag: String): SystemModuleManifest {
        if (SystemModuleChannel.isLocalTag(tag)) {
            val verify = localVerifier?.invoke()
                ?: throw SystemModuleTrustException("Local module catalogs are not trusted here")
            return SystemModuleChannel.authenticateLocal(manifest, signature, tag, verify)
        }
        if (!channelEnabled) throw SystemModuleTrustException("Module channel key missing")
        return SystemModuleChannel.authenticate(manifest, signature, channelKey, tag)
    }

    companion object {
        /** Lazily reads the signing certificates; the result is cached for the process. */
        fun forApp(context: android.content.Context, channelKey: String): SystemModuleTrust {
            val signers by lazy {
                runCatching { com.ambient.tv.data.l10n.LanguagePackSignature.forApp(context.applicationContext) }
                    .onFailure { timber.log.Timber.w(it, "App signing certificate unavailable for local modules") }
                    .getOrNull()
            }
            return SystemModuleTrust(channelKey) { signers?.let { it::verify } }
        }
    }
}
