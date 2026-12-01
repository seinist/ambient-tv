package com.ambient.tv.youtube

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeLiveHlsVariantTest {
    private val base = "https://manifest.googlevideo.com/api/manifest/hls_variant/id/x/index.m3u8".toHttpUrl()
    private val master = """
        #EXTM3U
        #EXT-X-INDEPENDENT-SEGMENTS
        #EXT-X-STREAM-INF:BANDWIDTH=290288,CODECS="avc1.4d400c,mp4a.40.5",RESOLUTION=256x144,FRAME-RATE=30
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/91/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2969452,CODECS="avc1.4d401f,mp4a.40.2",RESOLUTION=1280x720,FRAME-RATE=30
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/95/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5640280,CODECS="avc1.4d4028,mp4a.40.2",RESOLUTION=1920x1080,FRAME-RATE=30
        https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/96/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=1255004,CODECS="avc1.4d401e,mp4a.40.2",RESOLUTION=854x480,FRAME-RATE=30
        ../relative/itag/94/index.m3u8
    """.trimIndent()

    @Test fun picksTheHighestBandwidthLikeMpvsDefault() {
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/96/index.m3u8",
            selectYouTubeLiveHlsVariant(master, base, maxHeight = 0))
    }

    @Test fun honoursTheSmartTubeQualityCapAndResolvesRelativeUris() {
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_playlist/itag/95/index.m3u8",
            selectYouTubeLiveHlsVariant(master, base, maxHeight = 720))
        val relativeOnly = master.replace("RESOLUTION=1280x720", "RESOLUTION=1280x1440")
        assertEquals("https://manifest.googlevideo.com/api/manifest/hls_variant/id/relative/itag/94/index.m3u8",
            selectYouTubeLiveHlsVariant(relativeOnly, base, maxHeight = 720))
    }

    @Test fun keepsTheMasterWhenOneVariantWouldLoseAudioOrIsAlreadyAMediaPlaylist() {
        val separateAudio = master.replaceFirst("#EXT-X-INDEPENDENT-SEGMENTS",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"en\",URI=\"https://example.com/audio.m3u8\"")
        assertNull(selectYouTubeLiveHlsVariant(separateAudio, base, 0))
        assertNull(selectYouTubeLiveHlsVariant("#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5.0,\nseg1.ts", base, 0))
        assertNull(selectYouTubeLiveHlsVariant("not a playlist", base, 0))
    }
}
