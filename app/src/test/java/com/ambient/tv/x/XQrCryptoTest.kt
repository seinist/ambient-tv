package com.ambient.tv.x

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XQrCryptoTest {
    @Test fun sealedSessionOpensOnlyWithItsSecret() {
        val secret = XQrCrypto.newSecret()
        val sealed = XQrCrypto.seal(secret, """{"a":"token"}""")
        assertEquals("""{"a":"token"}""", XQrCrypto.open(secret, sealed))
        assertNull(XQrCrypto.open(XQrCrypto.newSecret(), sealed))
        assertNull(XQrCrypto.open(secret, "not-base64!"))
    }

    @Test fun onlyLocalNetworkRelaysReceiveASession() {
        assertTrue(XQrCrypto.acceptableRelay("http://192.168.1.20:41234/x/abcdefghijklmnopqrstuv/session"))
        assertTrue(XQrCrypto.acceptableRelay("http://10.0.0.5:8080/x/abcdefghij_klmn-opqrst/session"))
        assertFalse(XQrCrypto.acceptableRelay("https://evil.example/x/abcdefghijklmnopqrstuv/session"))
        assertFalse(XQrCrypto.acceptableRelay("http://8.8.8.8/x/abcdefghijklmnopqrstuv/session"))
        assertFalse(XQrCrypto.acceptableRelay("http://192.168.1.20/other"))
        assertFalse(XQrCrypto.acceptableRelay("http://user@192.168.1.20/x/abcdefghijklmnopqrstuv/session"))
    }
}
