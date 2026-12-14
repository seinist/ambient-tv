package com.ambient.tv.x

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Expected values come from the reference implementation (XClientTransaction 1.0.3) on the same fixture. */
class XTransactionIdTest {
    private fun resource(name: String) =
        requireNotNull(javaClass.classLoader?.getResource("x/$name")) { name }.readText()

    @Test fun matchesTheReferenceImplementation() {
        val generator = XTransactionId.fromSources(resource("transaction_home.html"), resource("transaction_sign.js"))
        assertEquals(
            "TTQP8L9sS73JOi+9voYAOwCKSm0cWNdCxL+Ll4euCfZ8XwiwIsmS15qI/p074UPCHp0SqUlgaL4xJE8o4V4KGhD2hayMTg",
            generator.generate("GET", "/i/api/graphql/abc/UserMedia", nowMs = 1_765_000_000_000L, random = 77),
        )
    }

    @Test fun decoyElementsWithTheSameIdPrefixAreIgnored() {
        val html = resource("transaction_home.html").replace("<body>", """<body><div id="loading-x-anim-0"></div>""")
        val generator = XTransactionId.fromSources(html, resource("transaction_sign.js"))
        assertEquals(
            "TTQP8L9sS73JOi+9voYAOwCKSm0cWNdCxL+Ll4euCfZ8XwiwIsmS15qI/p074UPCHp0SqUlgaL4xJE8o4V4KGhD2hayMTg",
            generator.generate("GET", "/i/api/graphql/abc/UserMedia", nowMs = 1_765_000_000_000L, random = 77),
        )
    }

    @Test fun helpersMirrorTheReference() {
        assertEquals("2.C", XTransactionId.floatToHex(2.75))
        assertEquals("", XTransactionId.floatToHex(0.0))
        assertEquals(-2, XTransactionId.jsRound(-2.5))
        assertEquals(3, XTransactionId.jsRound(2.5))
    }

    @Test fun aChangedPageIsReportedAsSuch() {
        assertThrows(XClientChanged::class.java) { XTransactionId.fromSources("<html></html>", resource("transaction_sign.js")) }
        assertThrows(XClientChanged::class.java) { XTransactionId.fromSources(resource("transaction_home.html"), "nothing") }
    }
}
