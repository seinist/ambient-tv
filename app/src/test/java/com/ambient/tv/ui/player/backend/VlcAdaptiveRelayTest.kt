package com.ambient.tv.ui.player.backend

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.io.IOException

class VlcAdaptiveRelayTest {
    private val source = "https://media.example.org/live/master.mpd?ticket=abc".toHttpUrl()
    private val routes = HlsRelayRoutes(source, "/secret")
    private val dollar = '$'

    @Test fun inheritedDashTemplatesResolveOnlyDeclaredNumericSlots() {
        val xml = """
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011">
              <Period><AdaptationSet>
                <SegmentTemplate initialization="init-${dollar}RepresentationID${dollar}.mp4"
                  media="video-${dollar}RepresentationID${dollar}-${dollar}Number%05d${dollar}.m4s" startNumber="1"/>
                <Representation id="h264" bandwidth="1000000"><BaseURL>variant/</BaseURL></Representation>
              </AdaptationSet></Period>
            </MPD>
        """.trimIndent()
        val rewritten = rewriteVlcDashManifest(xml, source, { url, manifest -> routes.register(url, manifest) },
            { routes.registerTemplate(it) })
        val media = Regex("""media="([^"]+)"""").find(rewritten)!!.groupValues[1]
        val init = Regex("""initialization="([^"]+)"""").find(rewritten)!!.groupValues[1]
        assertEquals("https://media.example.org/live/variant/init-h264.mp4", routes.resolve(init)?.url.toString())
        val requested = media.replace(dollar + "Number%05d" + dollar, "00012")
        assertEquals("https://media.example.org/live/variant/video-h264-00012.m4s", routes.resolve(requested)?.url.toString())
        assertNull(routes.resolve(media.replace(dollar + "Number%05d" + dollar, "../private")))
        assertNull(routes.resolve(requested + "?ticket=other"))
    }

    @Test fun segmentListAndSingleFileRangesUseRegisteredUrls() {
        val xml = """
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period><AdaptationSet>
                <Representation id="a" bandwidth="1">
                    <SegmentList><Initialization sourceURL="init.mp4"/>
                        <SegmentURL media="one.m4s" mediaRange="10-20"/>
                    </SegmentList>
                </Representation>
                <Representation id="b" bandwidth="2">
                    <BaseURL>whole.mp4</BaseURL><SegmentBase indexRange="5-9"><Initialization range="0-4"/></SegmentBase>
                </Representation>
            </AdaptationSet></Period></MPD>
        """.trimIndent()
        val rewritten = rewriteVlcDashManifest(xml, source, { url, manifest -> routes.register(url, manifest) },
            { routes.registerTemplate(it) })
        assertTrue(rewritten.contains("mediaRange=\"10-20\""))
        assertTrue(rewritten.contains("indexRange=\"5-9\""))
        assertTrue(rewritten.contains("range=\"0-4\""))
        val local = Regex("""/secret/\d+""").findAll(rewritten).map { routes.resolve(it.value)?.url?.encodedPath }.toSet()
        assertTrue(local.containsAll(listOf("/live/init.mp4", "/live/one.m4s", "/live/whole.mp4")))
    }

    @Test fun dashDtdAndDynamicAuthorityAreRejected() {
        assertThrows(IOException::class.java) {
            rewriteVlcDashManifest("<!DOCTYPE MPD [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><MPD>&x;</MPD>",
                source, { _, _ -> error("no URL") }, { error("no template") })
        }
        assertThrows(IOException::class.java) {
            compileDashRelayTemplate(source, "https://${dollar}Number${dollar}.example.org/seg", "a", "1")
        }
    }

    @Test fun publicCdnCapabilitiesNeverReacquireParentCredentials() {
        val cdn = "https://cdn.example.net/variant.m3u8".toHttpUrl()
        val child = routes.register(cdn, true)
        assertFalse(routes.resolve(child)!!.credentialed)
        val sameOriginAgain = routes.register(source, true, parentCredentialed = false)
        assertFalse(routes.resolve(sameOriginAgain)!!.credentialed)
        assertTrue(routes.resolve(routes.register(source, true))!!.credentialed)
        assertThrows(IOException::class.java) {
            routes.register("http://127.0.0.1:8080/private".toHttpUrl(), false, parentCredentialed = false)
        }
    }

    @Test fun foreignDnsRejectsPrivateAndSpecialAddresses() {
        for (host in listOf("127.0.0.1", "10.1.2.3", "100.64.0.1", "169.254.1.1",
            "172.16.0.1", "192.168.1.1", "198.18.0.1", "::1", "fc00::1", "fe80::1",
            "2001:db8::1", "2002:7f00:1::1", "::ffff:127.0.0.1")) {
            assertFalse(host, vlcRelayPublicAddress(InetAddress.getByName(host)))
        }
        assertFalse(vlcRelayCdnUrlAllowed("https://127.0.0.1/private".toHttpUrl()))
        assertFalse(vlcRelayCdnUrlAllowed("https://[::1]/private".toHttpUrl()))
        assertFalse(vlcRelayCdnUrlAllowed("https://192.168.1.1/private".toHttpUrl()))
        assertTrue(vlcRelayPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(vlcRelayPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test fun hlsVariablesAreExpandedAndImportsAreScopedToTheParent() {
        val master = "#EXTM3U\n#EXT-X-DEFINE:NAME=\"dir\",VALUE=\"variant\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=1\n{\$dir}/child.m3u8\n"
        var inherited = emptyMap<String, String>()
        rewriteVlcHlsManifest(master, source, emptyMap()) { url, playlist, vars ->
            assertEquals("/live/variant/child.m3u8", url.encodedPath)
            assertTrue(playlist)
            inherited = vars
            routes.register(url, playlist, variables = vars)
        }
        val child = "#EXTM3U\n#EXT-X-DEFINE:IMPORT=\"dir\"\n#EXT-X-DEFINE:QUERYPARAM=\"ticket\"\n" +
            "#EXTINF:4,\n{\$dir}/seg.m4s?token={\$ticket}\n"
        val rewritten = rewriteVlcHlsManifest(child, source, inherited) { url, playlist, _ ->
            assertEquals("abc", url.queryParameter("token"))
            assertEquals("/live/variant/seg.m4s", url.encodedPath)
            routes.register(url, playlist)
        }
        assertFalse(rewritten.contains("#EXT-X-DEFINE:"))
        assertThrows(IOException::class.java) {
            rewriteVlcHlsManifest(child, source, emptyMap()) { _, _, _ -> error("missing import") }
        }
    }

    @Test fun hlsUriRewritePreservesQuotedCommasAndNonAttributeText() {
        val manifest = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="News, URI=label",URI="audio.m3u8"
            #EXTINF:4,title,URI="not-a-resource"
            # Comment,URI="also-not-a-resource"
            segment.ts
        """.trimIndent()
        val seen = mutableListOf<String>()
        val rewritten = rewriteVlcHlsManifest(manifest, source) { url, playlist ->
            seen += url.encodedPath
            routes.register(url, playlist)
        }
        assertEquals(listOf("/live/audio.m3u8", "/live/segment.ts"), seen)
        assertTrue(rewritten.contains("NAME=\"News, URI=label\""))
        assertTrue(rewritten.contains("#EXTINF:4,title,URI=\"not-a-resource\""))
        assertTrue(rewritten.contains("# Comment,URI=\"also-not-a-resource\""))
        assertFalse(rewritten.contains("URI=\"audio.m3u8\""))
    }

    @Test fun hlsRejectsMalformedAndDuplicateUriAttributes() {
        for (attributes in listOf("URI=key.bin", "URI=\"\"", "URI=\"first\",URI=\"second\"", "URI=\"unterminated")) {
            assertThrows(IOException::class.java) {
                rewriteVlcHlsManifest("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,$attributes\n", source) { url, playlist ->
                    routes.register(url, playlist)
                }
            }
        }
    }

    @Test fun hlsVariableExpansionIsBoundedBeforeMapping() {
        val definition = "#EXT-X-DEFINE:NAME=\"big\",VALUE=\"" + "x".repeat(2048) + "\"\n"
        val manifest = "#EXTM3U\n" + definition + "{\$big}".repeat(9) + "\n"
        assertThrows(IOException::class.java) {
            rewriteVlcHlsManifest(manifest, source) { _, _ -> error("Oversized expansion must not be mapped") }
        }
    }

    @Test fun hlsRewrittenManifestHasAnAggregateLimit() {
        val manifest = "#EXTM3U\n" + "segment.ts\n".repeat(1000)
        assertThrows(IOException::class.java) {
            rewriteVlcHlsManifest(manifest, source) { _, _ -> "/" + "x".repeat(8192) }
        }
    }

    @Test fun httpsUpgradeCannotDowngradeToConfiguredPlaintextOrigin() {
        val http = "http://media.example.org/live/master.m3u8".toHttpUrl()
        val https = "https://media.example.org/live/master.m3u8".toHttpUrl()
        assertTrue(vlcRelayOriginAllowed(http, https))
        requireVlcRelayTransport(http, https)
        requireVlcRelayTransport(http, http)
        requireVlcRelayTransport(https, https)
        assertThrows(IOException::class.java) { requireVlcRelayTransport(https, http) }
        assertThrows(IOException::class.java) {
            requireVlcRelayTransport(https, "http://cdn.example.net/segment.ts".toHttpUrl())
        }
    }

    @Test fun unsupportedHlsExternalResourcesNeverBypassTheRelay() {
        for (tag in listOf(
            "#EXT-X-DATERANGE:ID=\"ad\",X-ASSET-URI=\"https://example.org/ad.m3u8\"",
            "#EXT-X-DATERANGE:ID=\"ad\",X-ASSET-LIST=\"https://example.org/list.json\"",
            "#EXT-X-VENDOR:URI=\"https://example.org/resource\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",X-KEY-URL=\"https://example.org/other\"",
        )) {
            assertThrows(IOException::class.java) {
                rewriteVlcHlsManifest("#EXTM3U\n$tag\n", source) { url, playlist -> routes.register(url, playlist) }
            }
        }
        val text = "#EXTM3U\n#EXT-X-DATERANGE:ID=\"id\",X-TITLE=\"text,URI=label\"\n#EXTINF:4,title\nsegment.ts\n"
        assertTrue(rewriteVlcHlsManifest(text, source) { url, playlist ->
            routes.register(url, playlist)
        }.contains("X-TITLE=\"text,URI=label\""))
    }
}


class VlcRelayAuditBudgetTest {
    private val origin = "https://media.example.org/master.mpd".toHttpUrl()

    @Test fun failedManifestRestoresEvictedCapabilitiesAndRoot() {
        val routes = HlsRelayRoutes(origin, "/secret", capacity = 1)
        val old = routes.register(origin.resolve("old.ts")!!, false)
        var rejected = ""
        assertThrows(IOException::class.java) {
            routes.transaction {
                routes.markRootPlaylist()
                rejected = routes.register(origin.resolve("new.ts")!!, false)
                throw IOException("invalid late attribute")
            }
        }
        assertNotNull(routes.resolve(old))
        assertNull(routes.resolve(rejected))
        assertNull(routes.resolve("/secret?_HLS_msn=1"))
        val next = routes.register(origin.resolve("next.ts")!!, false)
        assertNotEquals(rejected, next)
    }

    @Test fun successfulManifestCannotPublishAnAlreadyEvictedCapability() {
        val routes = HlsRelayRoutes(origin, "/secret", capacity = 1)
        val old = routes.register(origin.resolve("old.ts")!!, false)
        assertThrows(IOException::class.java) {
            routes.transaction {
                routes.register(origin.resolve("first.ts")!!, false)
                routes.register(origin.resolve("second.ts")!!, false)
            }
        }
        assertNotNull(routes.resolve(old))
    }

    @Test fun oversizedCapabilityCannotEvictExistingResource() {
        val routes = HlsRelayRoutes(origin, "/secret", characterBudget = 500)
        val old = routes.register(origin.resolve("old.ts")!!, false)
        assertThrows(IOException::class.java) {
            routes.transaction {
                routes.register(origin.resolve("x".repeat(600))!!, false)
            }
        }
        assertNotNull(routes.resolve(old))
    }

    @Test fun inheritedTimelineExpansionIsBoundedBeforeCloningAllRepresentations() {
        val timeline = "<S d=\"1\"/>".repeat(3000)
        val reps = (1..100).joinToString("") { "<Representation id=\"r$it\" bandwidth=\"1\"/>" }
        val manifest = "<MPD><Period><AdaptationSet><SegmentTemplate media=\"seg.m4s\"><SegmentTimeline>" +
            timeline + "</SegmentTimeline></SegmentTemplate>" + reps + "</AdaptationSet></Period></MPD>"
        assertThrows(IOException::class.java) {
            rewriteVlcDashManifest(manifest, origin, { _, _ -> "/local" }, { "/local" })
        }
    }
}
