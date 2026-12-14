package com.ambient.tv.moonlight

import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoonlightPairingTlsDetailTest {
    @Test
    fun keepsTheOpenSslReasonAndMasksPointers() {
        val cause = SSLProtocolException("SSL handshake aborted: ssl=0x7b2c3e8f08: Failure in SSL library, " +
            "usually a protocol error\nerror:10000416:SSL routines:OPENSSL_internal:SSLV3_ALERT_CERTIFICATE_UNKNOWN " +
            "(external/boringssl/src/ssl/tls_record.cc:592 0x7b2a1c 0x00000000)")
        val error = SSLHandshakeException("handshake failed").apply { initCause(cause) }
        assertEquals("SSL handshake aborted: ssl=0x…: Failure in SSL library, usually a protocol error " +
            "error:10000416:SSL routines:OPENSSL_internal:SSLV3_ALERT_CERTIFICATE_UNKNOWN " +
            "(external/boringssl/src/ssl/tls_record.cc:592 0x… 0x…)", pairingTlsDetail(error))
    }

    @Test
    fun masksAddresses() {
        val error = SSLProtocolException("Read error: connect to 192.168.178.151 from fe80::1%wlan0 failed; [2001:db8::5] reset")
        assertEquals("Read error: connect to <ip> from <addr> failed; <addr> reset", pairingTlsDetail(error))
    }

    @Test
    fun noMessageGivesNoDetail() {
        assertNull(pairingTlsDetail(SSLHandshakeException(null)))
    }
}
