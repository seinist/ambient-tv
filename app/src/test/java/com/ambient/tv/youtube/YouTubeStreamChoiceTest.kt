package com.ambient.tv.youtube

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeStreamChoiceTest {
    private val kinds = YouTubeAudioKindNames("Original", "synchronisiert", "automatisch synchronisiert", "Audiodeskription")

    private fun v(h: Int, fps: Int, codec: String, url: String, bitrate: Long = h * 1000L) =
        YouTubeAdaptiveFormat("video/${if (codec == "avc1") "mp4" else "webm"}; codecs=\"$codec\"", url, height = h, fps = fps, bitrate = bitrate)
    private val formats = listOf(
        v(2160, 60, "vp09.00.51.08", "https://g/2160p60vp9"),
        v(2160, 60, "vp09.02.51.10", "https://g/2160p60hdr"),
        v(1440, 60, "vp09.00.50.08", "https://g/1440p60vp9"),
        v(1080, 60, "avc1.64002a", "https://g/1080p60avc"),
        v(1080, 60, "vp09.00.41.08", "https://g/1080p60vp9"),
        v(1080, 30, "avc1.640028", "https://g/1080p30avc"),
        v(720, 30, "av01.0.05M.08", "https://g/720av1"),
        YouTubeAdaptiveFormat("audio/mp4; codecs=\"mp4a.40.2\"", "https://g/en", bitrate = 128_000, xtags = "acont=original:lang=en", audioTrackId = "en.4"),
        YouTubeAdaptiveFormat("audio/webm; codecs=\"opus\"", "https://g/en-opus", bitrate = 160_000, xtags = "acont=original:lang=en", audioTrackId = "en.4"),
        YouTubeAdaptiveFormat("audio/mp4; codecs=\"mp4a.40.2\"", "https://g/de", bitrate = 128_000, xtags = "acont=dubbed:lang=de", audioTrackId = "de.3"),
    )
    /** A 1080p box: H.264 up to 1080p60, no VP9 or AV1 in hardware. */
    private val fullHdBox: YouTubeDecodeCheck = { family, _, h, fps, hdr -> hdr == null && family == "avc" && h <= 1080 && fps <= 60 }
    /** A 4K TV: VP9 up to 2160p60, H.264 up to 1080p. */
    private val uhdTv: YouTubeDecodeCheck = { family, _, h, _, hdr -> hdr == null && ((family == "vp9" && h <= 2160) || (family == "avc" && h <= 1080)) }
    /** The same TV with HDR10 on and a VP9 Profile 2 HDR decoder. */
    private val hdrTv: YouTubeDecodeCheck = { family, w, h, fps, hdr -> (hdr == null || hdr == "hdr10") && (family == "vp9" && h <= 2160 || uhdTv(family, w, h, fps, null)) }

    @Test fun `fractional and regional cadences are distinct and caps are precise`() {
        val variants = listOf(23.976, 24.0, 25.0, 29.97, 30.0, 50.0, 59.94, 60.0).map {
            v(1080, kotlin.math.round(it).toInt(), "avc1.640028", "https://g/$it").copy(frameRate = it)
        }
        assertEquals(8, youtubeVideoOptions(variants, fullHdBox).size)
        assertEquals("https://g/23.976", youtubePickVideo(variants, "auto", YouTubeVideoPreset(1080, 24, "avc", 23.976), fullHdBox)?.url)
        assertEquals("https://g/25.0", youtubePickVideo(variants, "auto", YouTubeVideoPreset(1080, 25, "avc"), fullHdBox)?.url)
        assertEquals("https://g/50.0", youtubePickVideo(variants, "auto", YouTubeVideoPreset(1080, 50, "avc"), fullHdBox)?.url)
        assertEquals("https://g/59.94", youtubePickVideo(variants, "auto", YouTubeVideoPreset(1080, 60, "avc", 59.94), fullHdBox)?.url)
    }

    @Test fun `quality profile round trips and frame rate priority can trade resolution`() {
        val profile = YouTubeVideoPreset(2160, 60, "vp9", 59.94, true, "sdr")
        assertEquals(profile, youtubeVideoPreset(profile.preferenceKey()))
        assertEquals(YouTubeVideoPreset(1080, 30, "avc"), youtubeVideoPreset("1080:30:avc"))
        assertNull(youtubeVideoPreset("1080:NaN:avc"))
        val choices = listOf(v(2160, 25, "vp09.00.51.08", "https://g/4k"), v(1080, 50, "vp09.00.41.08", "https://g/fhd"))
        assertEquals("https://g/4k", youtubePickVideo(choices, "auto", profile.copy(preferFps = false), uhdTv)?.url)
        assertEquals("https://g/fhd", youtubePickVideo(choices, "auto", profile, uhdTv)?.url)
    }

    @Test fun `Media3 selection preserves allowed adaptive representations and exact fractional cap`() {
        val tracks = listOf(
            YouTubeMedia3TrackCandidate(0, 0, v(1080, 30, "avc1.640028", "a").copy(frameRate = 29.97)),
            YouTubeMedia3TrackCandidate(0, 1, v(720, 30, "avc1.640028", "b").copy(frameRate = 29.97)),
            YouTubeMedia3TrackCandidate(0, 2, v(1080, 30, "avc1.640028", "c")),
            YouTubeMedia3TrackCandidate(1, 0, v(2160, 25, "vp09.00.51.08", "d")),
        )
        assertEquals(YouTubeMedia3QualitySelection(0, listOf(0, 1)),
            youtubeMedia3QualitySelection(tracks, YouTubeVideoPreset(2160, 30, "avc", 29.97, true)))
        assertEquals(YouTubeMedia3QualitySelection(1, listOf(0)),
            youtubeMedia3QualitySelection(tracks, YouTubeVideoPreset(2160, 30, "avc", 29.97)))
        assertNull(youtubeMedia3QualitySelection(tracks, YouTubeVideoPreset(480, 24, "avc")))
    }

    @Test fun `automatic follows the display`() {
        assertEquals(1080, youtubeAutoMaxHeight(1080))
        assertEquals(2160, youtubeAutoMaxHeight(2160))
        assertEquals(1440, youtubeAutoMaxHeight(1440))
        assertEquals(1080, youtubeAutoMaxHeight(1200))
        assertEquals(720, youtubeAutoMaxHeight(480))
        assertEquals(1080, youtubeAutoMaxHeight(1036))
    }

    private val vp9_4k = YouTubeVideoPreset(2160, 60, "vp9")
    private val vp9_1080 = YouTubeVideoPreset(1080, 60, "vp9")
    private val avc_1080 = YouTubeVideoPreset(1080, 60, "avc")

    @Test fun `device default follows SmartTube`() {
        assertEquals(vp9_4k, youtubeDefaultVideoPreset(uhdTv))
        assertEquals(YouTubeVideoPreset(720, 30, "avc"), youtubeDefaultVideoPreset(fullHdBox))
        val vp9FullHd: YouTubeDecodeCheck = { family, _, h, _, hdr -> hdr == null && family == "vp9" && h <= 1080 }
        assertEquals(vp9_1080, youtubeDefaultVideoPreset(vp9FullHd))
        // "Automatic" is capped by the display; an explicit preset only by the given cap.
        assertEquals(YouTubeVideoPreset(1080, 60, "vp9"), youtubeVideoTarget(YOUTUBE_PRESET_AUTO, 1080, uhdTv))
        assertEquals(YouTubeVideoPreset(1080, 30, "avc"), youtubeVideoTarget("1080:30:avc", 0, uhdTv))
    }

    @Test fun `automatic picks like SmartTube within the target`() {
        assertEquals("https://g/2160p60vp9", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, vp9_4k, uhdTv)?.url)
        // VP9 target: VP9 at the same quality instead of H.264.
        assertEquals("https://g/1080p60vp9", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, vp9_1080, uhdTv)?.url)
        assertEquals("https://g/1080p60avc", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, avc_1080, uhdTv)?.url)
        // 30 fps target: no 60 fps stream.
        assertEquals("https://g/1080p30avc", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, YouTubeVideoPreset(1080, 30, "avc"), uhdTv)?.url)
        // The 1080p box never gets VP9, HDR or AV1, even if the target allowed more.
        assertEquals("https://g/1080p60avc", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, vp9_4k, fullHdBox)?.url)
        // AV1 target without AV1 at that size: the best of the rest, VP9 before H.264.
        assertEquals("https://g/1080p60vp9", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, YouTubeVideoPreset(1080, 60, "av1"), uhdTv)?.url)
    }

    @Test fun `Auto prefers 1080p over a preferred codec stranded at 360p`() {
        val limitedVp9 = listOf(
            v(360, 30, "vp09.00.31.08", "https://g/vp9-360"),
            v(1080, 30, "avc1.640028", "https://g/avc-1080"),
        )
        // MPV/VLC use a fixed pair; the codec preference must not sacrifice resolution.
        assertEquals("https://g/avc-1080", youtubePickVideo(limitedVp9, YOUTUBE_STREAM_AUTO, vp9_1080, uhdTv)?.url)
        // Media3 must prefer the 1080p-capable codec so DASH can adapt within that group.
        assertEquals("avc", youtubeMedia3PreferredVideoFamily(limitedVp9, vp9_1080, uhdTv))

        // At equal resolution the user's/default codec is still preferred.
        val fullVp9 = limitedVp9 + v(1080, 30, "vp09.00.41.08", "https://g/vp9-1080")
        assertEquals("https://g/vp9-1080", youtubePickVideo(fullVp9, YOUTUBE_STREAM_AUTO, vp9_1080, uhdTv)?.url)
        assertEquals("vp9", youtubeMedia3PreferredVideoFamily(fullVp9, vp9_1080, uhdTv))

        // Only Media3 can play an OTF representation from the generated MPD.
        val otfVp9 = v(1080, 30, "vp09.00.41.08", "https://g/vp9-otf").copy(isOtf = true)
        assertEquals("https://g/avc-1080", youtubePickVideo(limitedVp9 + otfVp9, YOUTUBE_STREAM_AUTO, vp9_1080, uhdTv)?.url)
        assertEquals("vp9", youtubeMedia3PreferredVideoFamily(limitedVp9 + otfVp9, vp9_1080, uhdTv))
    }

    @Test fun `the panel lists every stream and a choice is honoured`() {
        val options = youtubeVideoOptions(formats, uhdTv)
        // Streams without a hardware decoder stay selectable (software decoding in VLC/MPV).
        assertEquals(listOf("2160p · 60 FPS · VP9", "1440p · 60 FPS · VP9", "1080p · 60 FPS · VP9", "1080p · 60 FPS · H.264", "1080p · 30 FPS · H.264", "720p · 30 FPS · AV1 · SW"), options.map { it.label })
        val chosen = options.first { it.label == "1080p · 30 FPS · H.264" }
        assertEquals("https://g/1080p30avc", youtubePickVideo(formats, chosen.key, vp9_4k, uhdTv)?.url)
        assertEquals("https://g/720av1", youtubePickVideo(formats, options.last().key, vp9_4k, uhdTv)?.url)
        // A key from another video falls back to automatic.
        assertEquals("https://g/2160p60vp9", youtubePickVideo(formats, "v:999:0:vp9", vp9_4k, uhdTv)?.url)
    }

    @Test fun `cinemascope counts by its width like YouTube labels it`() {
        val wide = listOf(
            YouTubeAdaptiveFormat("video/webm; codecs=\"vp09.00.50.08\"", "https://g/w1440", width = 2560, height = 1072, fps = 24),
            YouTubeAdaptiveFormat("video/webm; codecs=\"vp09.00.40.08\"", "https://g/w1080", width = 1920, height = 800, fps = 24),
        )
        assertEquals("https://g/w1080", youtubePickVideo(wide, YOUTUBE_STREAM_AUTO, vp9_1080, uhdTv)?.url)
        assertEquals(listOf("1440p · 24 FPS · VP9", "1080p · 24 FPS · VP9"), youtubeVideoOptions(wide, uhdTv).map { it.label })
    }

    @Test fun `automatic keeps original even when German dub is listed first`() {
        val germanFirst = formats.sortedBy { if (it.audioTrackId == "de.3") 0 else 1 }
        assertEquals("https://g/en", youtubePickAudio(germanFirst, YOUTUBE_STREAM_AUTO)?.url)
        assertEquals("https://g/de", youtubePickAudio(germanFirst, "a:de.3")?.url)
    }

    @Test fun `audio languages with the original first`() {
        val options = youtubeAudioOptions(formats)
        assertEquals(listOf("a:en.4", "a:de.3"), options.map { it.key })
        assertEquals("English (Original)", youtubeAudioLabel(options[0], Locale.ENGLISH, kinds, "?"))
        assertEquals("Deutsch (synchronisiert)", youtubeAudioLabel(options[1], Locale.GERMAN, kinds, "?"))
        assertEquals("https://g/en", youtubePickAudio(formats, YOUTUBE_STREAM_AUTO)?.url)
        assertEquals("https://g/de", youtubePickAudio(formats, "a:de.3")?.url)
        assertNull(youtubePickAudio(formats.filter { it.mimeType!!.startsWith("video") }, YOUTUBE_STREAM_AUTO))
        // Language from YouTube's colon-separated xtags when no track id is given.
        val tagged = YouTubeAdaptiveFormat("audio/mp4; codecs=\"mp4a.40.2\"", "https://g/fr", xtags = "acont=dubbed-auto:lang=fr-FR")
        assertEquals("fr-FR", youtubeAudioOptions(listOf(tagged)).single().language)
    }

    @Test fun `audio choices name the codec and bitrate they play`() {
        val single = listOf(
            YouTubeAdaptiveFormat("audio/webm; codecs=\"opus\"", "https://g/opus", bitrate = 160_412),
            YouTubeAdaptiveFormat("audio/mp4; codecs=\"mp4a.40.2\"", "https://g/aac", bitrate = 129_502),
        )
        // One language is still a choice with its details (mpv alone would only say "und · opus").
        val option = youtubeAudioOptions(single).single()
        assertEquals("AAC" to 129_502L, option.codec to option.bitrate)
        assertEquals("AAC · 130 kbit/s", youtubeAudioDetails(option))
        // The running stream wins for the current choice (e.g. a preferred Opus stream).
        assertEquals("Opus · 160 kbit/s", youtubeAudioDetails(option, youtubeAudioFormatOf(single, "https://g/opus")))
        assertNull(youtubeAudioFormatOf(single, "https://g/unknown"))
        assertNull(youtubeAudioDetails(YouTubeAudioOption("a:x", null, true)))
        assertEquals("E-AC-3", youtubeAudioCodecName("audio/mp4; codecs=\"ec-3\""))
        assertNull(youtubeAudioCodecName("audio/unknown"))
    }

    @Test fun `SmartTube track names without xtags still name the language and the original`() {
        // SABR-derived formats: no xtags, the language is SmartTube's "lang (acont)" with a U+2010 hyphen.
        val sabr = listOf(
            YouTubeAdaptiveFormat("audio/mp4; codecs=\"mp4a.40.2\"", "https://g/de", audioTrackId = "de-DE.3", language = "de\u2010DE (dubbed-auto)"),
            YouTubeAdaptiveFormat("audio/mp4; codecs=\"mp4a.40.2\"", "https://g/en", audioTrackId = "en-US.4", language = "en\u2010US (original)"),
        )
        val options = youtubeAudioOptions(sabr)
        assertEquals(listOf("en-US", "de-DE"), options.map { it.language })
        assertEquals(listOf(true, false), options.map { it.original })
        assertEquals(listOf("Englisch (Original)", "Deutsch (automatisch synchronisiert)"), options.map { youtubeAudioLabel(it, Locale.GERMAN, kinds, "?") })
        assertEquals("https://g/en", youtubePickAudio(sabr, YOUTUBE_STREAM_AUTO)?.url)
        // Media3 lower-cases the MPD's lang attribute.
        assertEquals("de-de" to "dubbed", youtubeParseAudioTrack("de\u2010de (dubbed)"))
        assertEquals("ja" to null, youtubeParseAudioTrack("ja"))
        assertNull(youtubeParseAudioTrack("Audio 1"))
    }

    @Test fun `hdr kind comes from the codec string`() {
        assertEquals("hdr10", youtubeHdrKind("video/webm; codecs=\"vp09.02.51.10.01.09.16.09.00\""))
        assertEquals("hlg", youtubeHdrKind("video/webm; codecs=\"vp09.02.51.10.01.09.18.09.00\""))
        assertEquals("hdr10", youtubeHdrKind("video/webm; codecs=\"vp09.02.51.10\""))
        assertEquals("hdr10", youtubeHdrKind("video/mp4; codecs=\"av01.0.13M.10.0.110.09.16.09.0\""))
        assertNull(youtubeHdrKind("video/webm; codecs=\"vp09.00.51.08\""))
        assertNull(youtubeHdrKind("video/mp4; codecs=\"av01.0.05M.08\""))
        assertNull(youtubeHdrKind("video/mp4; codecs=\"avc1.640028\""))
    }

    @Test fun `hdr only where display and decoder allow it, preferred there`() {
        // SDR devices never see the HDR stream.
        assertEquals(false, youtubeVideoOptions(formats, uhdTv).any { it.hdr != null })
        // HDR TV: offered with its label and preferred over SDR at the same size and frame rate.
        val options = youtubeVideoOptions(formats, hdrTv)
        assertEquals("2160p · 60 FPS · VP9 · HDR10", options.first().label)
        assertEquals("https://g/2160p60hdr", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, vp9_4k, hdrTv)?.url)
        // The SDR variant of the same quality stays selectable.
        assertEquals("https://g/2160p60vp9", youtubePickVideo(formats, options[1].key, vp9_4k, hdrTv)?.url)
        // Default check knows nothing about the device: SDR only.
        assertEquals("https://g/2160p60vp9", youtubePickVideo(formats, YOUTUBE_STREAM_AUTO, vp9_4k, youtubeDecodeAnything)?.url)
    }

    @Test fun `vertical shorts are capped by their short side`() {
        val shorts = listOf(
            YouTubeAdaptiveFormat("video/mp4; codecs=\"avc1.640028\"", "https://g/s1080", width = 1080, height = 1920, fps = 30),
            YouTubeAdaptiveFormat("video/mp4; codecs=\"avc1.64001f\"", "https://g/s720", width = 720, height = 1280, fps = 30),
        )
        val portraitOk: YouTubeDecodeCheck = { family, _, _, _, hdr -> family == "avc" && hdr == null }
        assertEquals("https://g/s1080", youtubePickVideo(shorts, YOUTUBE_STREAM_AUTO, YouTubeVideoPreset(1080, 30, "avc"), portraitOk)?.url)
        assertEquals(listOf("1080p · 30 FPS · H.264", "720p · 30 FPS · H.264"), youtubeVideoOptions(shorts, portraitOk).map { it.label })
    }
}
