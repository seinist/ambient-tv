package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsAutosaveTest {
    private val saved = SettingsUiState(
        host = "10.0.0.2", port = "32400", token = "old", macAddress = "",
        jellyfinHost = "jf", jellyfinPassword = "pw", tvheadendHost = "tvh", tvheadendPassword = "x",
        spotifyClientId = "id", customAccentHex = "#E5A00D",
    )

    @Test fun `credentials addresses and keys stay at the saved value until committed`() {
        val typing = saved.copy(
            host = "10.0.", port = "3", token = "ne", macAddress = "AA:BB",
            jellyfinHost = "j", jellyfinPassword = "p", embyUsername = "u",
            tvheadendHost = "t", tvheadendPassword = "", tvheadendMacAddress = "11",
            spotifyClientId = "i", spotifyDeviceName = "Liv",
        )
        assertEquals(saved.copy(spotifyDeviceName = saved.spotifyDeviceName), typing.deferredSettingsFrom(saved))
    }

    @Test fun `ordinary settings are saved immediately`() {
        val changed = saved.copy(nextUp = saved.nextUp.copy(enabled = !saved.nextUpEnabled),
            uiDisplay = saved.uiDisplay.copy(scale = saved.uiScale + 0.1f), host = "typing")
        val target = changed.deferredSettingsFrom(saved)
        assertEquals(changed.nextUpEnabled, target.nextUpEnabled)
        assertEquals(changed.uiScale, target.uiScale)
        assertEquals(saved.host, target.host)
    }

    @Test fun `rewind changes save immediately and merge independently from other seek options`() {
        val draft = saved.copy(seekPlayback = saved.seekPlayback.copy(pauseRewindSeconds = 5))
        val stored = saved.copy(seekPlayback = saved.seekPlayback.copy(
            bigSeekJumpSeconds = 90, pauseRewindMinPauseSeconds = 30, resumeRewindSeconds = 10,
        ))
        assertEquals(5, draft.deferredSettingsFrom(saved).pauseRewindSeconds)
        val merged = mergeStoredSettings(draft, saved, stored)
        assertEquals(5, merged.pauseRewindSeconds)
        assertEquals(90, merged.bigSeekJumpSeconds)
        assertEquals(30, merged.pauseRewindMinPauseSeconds)
        assertEquals(10, merged.resumeRewindSeconds)
        org.junit.Assert.assertNotEquals(saved.editableValues(), draft.editableValues())
    }

    @Test fun `minimal Next Up layout saves and merges independently from playback rules`() {
        val draft = saved.copy(nextUp = saved.nextUp.copy(minimalEnabled = true))
        val stored = saved.copy(nextUp = saved.nextUp.copy(
            enabled = false, overlayEnabled = false, leadSeconds = 60, creditsDelaySeconds = 10,
            autoplayEpisodes = true, autoplayCollections = true, stillWatchingEpisodes = 5,
        ))
        assertEquals(true, draft.deferredSettingsFrom(saved).nextUpMinimalEnabled)
        val merged = mergeStoredSettings(draft, saved, stored)
        assertEquals(stored.nextUp.copy(minimalEnabled = true), merged.nextUp)
        assertEquals(true, mergeStoredSettings(saved, saved, draft).nextUpMinimalEnabled)
        org.junit.Assert.assertNotEquals(saved.editableValues(), draft.editableValues())
    }

    @Test fun `source NextUp settings merge independent edits`() {
        val draft = saved.copy(nextUp = saved.nextUp.copy(
            smartTube = saved.nextUp.smartTube.copy(minimalEnabled = true),
        ))
        val stored = saved.copy(nextUp = saved.nextUp.copy(
            smartTube = saved.nextUp.smartTube.copy(leadSeconds = 60),
            monogram = saved.nextUp.monogram.copy(autoplay = true),
            leadSeconds = 10,
        ))
        val merged = mergeStoredSettings(draft, saved, stored)
        assertEquals(stored.nextUp.smartTube.copy(minimalEnabled = true), merged.nextUp.smartTube)
        assertEquals(stored.nextUp.monogram, merged.nextUp.monogram)
        assertEquals(10, merged.nextUpLeadSeconds)
        org.junit.Assert.assertNotEquals(saved.editableValues(), draft.editableValues())
    }

    @Test fun `accent colour is saved only once it is a complete hex value`() {
        assertEquals("#E5A00D", saved.copy(customAccentHex = "#12").deferredSettingsFrom(saved).customAccentHex)
        assertEquals("#123456", saved.copy(customAccentHex = "#123456").deferredSettingsFrom(saved).customAccentHex)
    }

    @Test fun `mouse timeout saves immediately and merges independently of display settings`() {
        val draft = saved.copy(uiDisplay = saved.uiDisplay.copy(mousePointerHideSeconds = 0))
        val stored = saved.copy(uiDisplay = saved.uiDisplay.copy(scale = .8f, renderResolutionKey = "1080p"))
        assertEquals(0, draft.deferredSettingsFrom(saved).mousePointerHideSeconds)
        val merged = mergeStoredSettings(draft, saved, stored)
        assertEquals(0, merged.mousePointerHideSeconds)
        assertEquals(.8f, merged.uiScale, 0f)
        assertEquals("1080p", merged.uiRenderResolutionKey)
        assertEquals(0, mergeStoredSettings(saved, saved, draft).mousePointerHideSeconds)
        org.junit.Assert.assertNotEquals(saved.editableValues(), draft.editableValues())
    }
}
