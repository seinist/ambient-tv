package com.ambient.tv.ui.common

import com.ambient.tv.domain.model.MediaTrack
import com.ambient.tv.domain.model.MediaTrackType
import com.ambient.tv.domain.model.MediaVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class StreamPropertiesTest {
    @Test
    fun `hdr labels remain precise for technical badges`() {
        assertEquals("DOLBY VISION P8.1", formatHdrMetadata("Dolby Vision P8.1", "main 10"))
        assertEquals("HDR10+", formatHdrMetadata("HDR10Plus"))
        assertEquals("HDR10", formatHdrMetadata("smpte2084 bt2020"))
        assertEquals("HLG", formatHdrMetadata("arib-std-b67"))
        assertNull(formatHdrMetadata(null, "main 10"))
    }

    @Test
    fun `resolution reads the same from every provider`() {
        assertEquals("4K", formatResolution("4k"))
        assertEquals("4K", formatResolution("2160p"))
        assertEquals("1080p", formatResolution("1080"))
        assertEquals("1080p", formatResolution("1080p"))
        assertEquals("SD", formatResolution("sd"))
        assertNull(formatResolution(null))
    }

    @Test
    fun `duplicate labels retain the earliest property and emphasis`() {
        val version = MediaVersion(
            streamUrl = null, resolution = "2160p", videoCodec = "4k",
            audioCodec = "4k", container = null, videoDynamicRange = "HDR10Plus",
        )
        val properties = MediaVersionStreamProperties(version)
        assertEquals(listOf("4K", "HDR10+"), properties.map { it.label })
        assertTrue(properties.first().emphasized)
        assertEquals(MediaVersionStreamProperties(version.copy(videoCodec = null, audioCodec = null)), properties)
    }

    @Test
    fun `distinct metadata keeps canonical order and codec aliases`() {
        val subtitle = MediaTrack(
            id = null, type = MediaTrackType.SUBTITLE, codec = null,
            language = null, languageCode = null, title = null, channels = null,
            selected = false, forced = false, externalUrl = null,
        )
        val version = MediaVersion(
            streamUrl = null, resolution = "1080", videoCodec = "h265",
            audioCodec = "ec-3", container = null, videoDynamicRange = "HDR10Plus",
            tracks = listOf(subtitle),
        )
        assertEquals(
            listOf("1080p", "HDR10+", "HEVC", "E-AC3", "SUB 1"),
            MediaVersionStreamProperties(version).map { it.label },
        )
        for (alias in listOf("eac3", "e-ac-3", "ec-3")) {
            assertEquals(MediaVersionStreamProperties(version), MediaVersionStreamProperties(version.copy(audioCodec = alias)))
        }
        for (alias in listOf("ac3", "ac-3")) {
            assertEquals("AC3", MediaVersionStreamProperties(version.copy(audioCodec = alias))[3].label)
        }
    }
}
