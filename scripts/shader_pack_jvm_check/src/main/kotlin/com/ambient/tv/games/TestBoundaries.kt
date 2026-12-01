package com.ambient.tv.games

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

// Only Android / core-channel boundaries are substituted. The archive parser,
// storage, graph policy, migration and shader config assembly are production source.
enum class GameShader(val key: String) {
    SCALEFX("scalefx"), SABR("sabr"), XBR_LV2("xbr-lv2"), XBRZ_FREESCALE("xbrz-freescale"),
    XSAL_2X("2xsal"), SUPER_2XSAI("super-2xsai"), SUPER_EAGLE("super-eagle"), SCALEHQ2X("scalehq2x"), PIXEL("pixel")
}
object GameCoreChannel {
    fun verify(data: ByteArray, signature: ByteArray, publicKeyBase64: String): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getMimeDecoder().decode(publicKeyBase64)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    }.getOrDefault(false)
}
