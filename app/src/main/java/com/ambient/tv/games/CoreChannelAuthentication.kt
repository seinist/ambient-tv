package com.ambient.tv.games

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Verify the exact received bytes; JSON validation must never canonicalize signed content. */
internal fun verifyCoreChannelSignature(data: ByteArray, signature: ByteArray, publicKeyBase64: String): Boolean = runCatching {
    val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(publicKeyBase64)))
    Signature.getInstance("SHA256withECDSA").run {
        initVerify(key)
        update(data)
        verify(signature)
    }
}.getOrDefault(false)

/** The history and indexed paths use the same authentication and grammar checks. */
internal fun authenticateCoreManifestJson(
    bytes: ByteArray,
    signature: ByteArray,
    publicKeyBase64: String,
    indexed: Boolean,
    checkActive: () -> Unit = {},
): String {
    checkActive()
    if (!verifyCoreChannelSignature(bytes, signature, publicKeyBase64)) {
        checkActive()
        throw GameCoreSignatureException("Core manifest signature invalid")
    }
    checkActive()
    return decodeStrictCoreChannelJson(bytes,
        if (indexed) CoreChannelJsonKind.INDEX_MANIFEST else CoreChannelJsonKind.LEGACY_MANIFEST, checkActive)
}
