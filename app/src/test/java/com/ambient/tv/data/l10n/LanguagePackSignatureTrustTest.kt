package com.ambient.tv.data.l10n

import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.Assert.assertEquals
import org.junit.Test

/** Packs (and local module catalogs) are trusted only through the release key, never the debug key. */
class LanguagePackSignatureTrustTest {
    private fun certificate(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate

    // Self-signed fixtures; only their subjects matter here.
    private val debug = certificate("""
-----BEGIN CERTIFICATE-----
MIIBxDCCAWugAwIBAgIUSotBqYIrPDwDSWVOSi/54MF+zRwwCgYIKoZIzj0EAwIw
NzELMAkGA1UEBhMCVVMxEDAOBgNVBAoMB0FuZHJvaWQxFjAUBgNVBAMMDUFuZHJv
aWQgRGVidWcwIBcNMjYxMjE0MTM1NTE4WhgPMjEyNjExMjAxMzU1MThaMDcxCzAJ
BgNVBAYTAlVTMRAwDgYDVQQKDAdBbmRyb2lkMRYwFAYDVQQDDA1BbmRyb2lkIERl
YnVnMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE0Cs4ynRDE8UIzk7FAHOkbJZR
rS6dtUhZ11lsGJl7Wox9v10clCRQ1vQRDN9S62pYCv7Oafa3q425Yt3UNsJg0qNT
MFEwHQYDVR0OBBYEFPH9qH0qcT79YkKxmrl9I4raD7FJMB8GA1UdIwQYMBaAFPH9
qH0qcT79YkKxmrl9I4raD7FJMA8GA1UdEwEB/wQFMAMBAf8wCgYIKoZIzj0EAwID
RwAwRAIgKk+36y/u3cbBtbYX/JXzwjOvOUd7YS7PG5Z3dSR6X0sCIBfbxe8YZGEj
9Dum5mVl9JrcyqUoJfmWxeIihVoYgUkt
-----END CERTIFICATE-----
""".trimIndent())
    private val release = certificate("""
-----BEGIN CERTIFICATE-----
MIIBpjCCAUugAwIBAgIUdusE3wkGdlXE38kLXahLUVYrCwUwCgYIKoZIzj0EAwIw
JzEQMA4GA1UECgwHc2VpbmlzdDETMBEGA1UEAwwKQW1iaWVudCBUVjAgFw0yNjEy
MTQxMzU1MThaGA8yMTI2MTEyMDEzNTUxOFowJzEQMA4GA1UECgwHc2VpbmlzdDET
MBEGA1UEAwwKQW1iaWVudCBUVjBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABLN7
niDtnJU2+HajCUCHj593O6xsjYNw63GthlIm2ZXDFj2ugtX8evNA2XHnFtDOvzFK
78EpuVHvB7wybMSUpEyjUzBRMB0GA1UdDgQWBBRl5KAvJDaqSj/fm0uveU7NMBh6
8jAfBgNVHSMEGDAWgBRl5KAvJDaqSj/fm0uveU7NMBh68jAPBgNVHRMBAf8EBTAD
AQH/MAoGCCqGSM49BAMCA0kAMEYCIQDZMs8gTpwveme6F9LRTVcJLyxi7oKvMFX4
jqM4QDS62gIhALgLEcA5G1ZZJewAEpwUyVCUc9lxvoVtrWMWVsfMWcqZ
-----END CERTIFICATE-----
""".trimIndent())

    @Test fun debugSignedAppTrustsNoPack() {
        assertEquals(0, LanguagePackSignature.fromCertificates(listOf(debug)).keyCount)
        assertEquals(1, LanguagePackSignature.fromCertificates(listOf(release)).keyCount)
        assertEquals(1, LanguagePackSignature.fromCertificates(listOf(debug, release)).keyCount)
    }
}
