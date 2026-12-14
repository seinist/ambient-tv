package com.ambient.tv.data.local

import com.ambient.tv.ui.common.SettingsLevel
import com.ambient.tv.ui.common.SettingsLevels
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SettingsBackupExtrasTest {
    @After fun clearLiveSettingsLevel() {
        SettingsLevels.refresh(AppPreferences(memoryPreferences()))
    }

    private fun configured() = AppPreferences(memoryPreferences()).apply {
        allContinueSystems = setOf("jellyfin")
        filterBarShown = false
        launcherIntegrationEnabled = false
        settingsLevelKey = "advanced"
        autoPictureInPicture = false
        projectmShowPresetName = false
        projectmPresetShuffle = false
        gaplessMusicEnabled = false
        teletextSubtitleChoice = "150"
        lyricsVisible = false
        lyricsOnlineEnabled = true
        frameDropOverlayHistory = true
        performanceOsdEnabled = true
        gameFrameDiagnosticsMode = 3
        performanceOsdPosition = 2
        setStatisticsCardPosition("nerds", 5)
        setStatisticsCardLevel("nerds", 4)
        setStatisticsCardMetricIds("nerds", setOf("video", "audio"))
        setStatisticsCardLevel("game", 4)
        setStatisticsCardMetricIds("game", setOf("fps", "audioFormat", "audioQueue", "audioDrops", "audioTiming"))
        setStatisticsCardMetricIds("drops", emptySet())
        setStatisticsCardEnabled("threads", false)
        setStatisticsCardOption("nerds", "offset", 40)
        setStatisticsCardOption("drops", "window", 30)
        statisticsCardsCombined = true
        setStatisticsCardOption("moonlight", "graphMode", 2)
        setStatisticsCardOption("moonlight", "graph_stream:rtt", 1)
        setStatisticsCardOption("nerds", "graph_videoBitrate", 0)
        setStatisticsCardOption("cores", "graph_coreClock", 1)
        saveStatisticsProfile(2)
        performanceOsdOpacity = 40
        performanceGraphWindowSeconds = 120
        performanceGraphSmooth = false
        performanceGraphAutoScale = true
        performanceGraphCpu = true
        performanceGraphMetric = "gpu"
        performanceOsdLevel = 2
        performanceOsdInterval = 2000L
        viewTransitionStyleKey = "cinematic"
        imageCacheMb = 256
        cardImages1080 = true
        tvheadendHtspPort = 10982
    }

    private fun manager(preferences: AppPreferences) =
        SettingsBackupManager(preferences, TokenStore(memoryPreferences(), preferences))

    private fun assertConfigured(target: AppPreferences) {
        assertEquals(setOf("jellyfin"), target.allContinueSystems)
        assertFalse(target.filterBarShown)
        assertFalse(target.launcherIntegrationEnabled)
        assertEquals("advanced", target.settingsLevelKey)
        assertFalse(target.autoPictureInPicture)
        assertFalse(target.projectmShowPresetName)
        assertFalse(target.projectmPresetShuffle)
        assertFalse(target.gaplessMusicEnabled)
        assertEquals("150", target.teletextSubtitleChoice)
        assertFalse(target.lyricsVisible)
        assertTrue(target.lyricsOnlineEnabled)
        assertTrue(target.frameDropOverlayHistory)
        assertTrue(target.performanceOsdEnabled)
        assertEquals(3, target.gameFrameDiagnosticsMode)
        assertEquals(2, target.performanceOsdPosition)
        assertEquals(5, target.statisticsCardPosition("nerds"))
        assertEquals(4, target.statisticsCardLevel("nerds"))
        assertEquals(setOf("video", "audio"), target.statisticsCardMetricIds("nerds"))
        assertEquals(4, target.statisticsCardLevel("game"))
        assertEquals(setOf("fps", "audioFormat", "audioQueue", "audioDrops", "audioTiming"), target.statisticsCardMetricIds("game"))
        assertEquals(emptySet<String>(), target.statisticsCardMetricIds("drops"))
        assertFalse(target.statisticsCardEnabled("threads", true))
        assertEquals(40, target.statisticsCardOption("nerds", "offset", 0))
        assertEquals(30, target.statisticsGraphWindow("drops"))
        assertTrue(target.hasStatisticsProfile(2))
        assertTrue(target.statisticsCardsCombined)
        assertEquals(2, target.statisticsGraphMode("moonlight", 0))
        assertTrue(target.statisticsGraphSelected("moonlight", "stream:rtt", false))
        assertFalse(target.statisticsGraphSelected("nerds", "videoBitrate", true))
        assertTrue(target.statisticsGraphSelected("cores", "coreClock", false))
        assertEquals(40, target.performanceOsdOpacity)
        assertEquals(120, target.performanceGraphWindowSeconds)
        assertFalse(target.performanceGraphSmooth)
        assertTrue(target.performanceGraphAutoScale)
        assertTrue(target.performanceGraphCpu)
        assertEquals("gpu", target.performanceGraphMetric)
        assertEquals(2, target.performanceOsdLevel)
        assertEquals(2000L, target.performanceOsdInterval)
        assertEquals("cinematic", target.viewTransitionStyleKey)
        assertEquals(256, target.imageCacheMb)
        assertTrue(target.cardImages1080)
        assertEquals(10982, target.tvheadendHtspPort)
    }

    @Test fun performanceDefaultsAndManualModeRoundTrip() {
        val fresh = AppPreferences(memoryPreferences())
        assertEquals(0, fresh.performanceOsdMode)
        assertEquals(-1, fresh.performanceOsdPosition)
        fresh.performanceOsdEnabled = true
        assertEquals(2, fresh.performanceOsdMode)
        fresh.performanceOsdMode = 1
        assertFalse(fresh.performanceOsdEnabled)
        assertEquals(1, fresh.performanceOsdMode)
        val snapshot = manager(fresh).previewJson(manager(fresh).exportJson(includeCredentials = false))
        assertEquals(1, snapshot.extras?.portable?.performanceOsdMode)
    }

    @Test fun completeBackupRestoresActualPreferencesIncludingNonDefaultFalseValues() {
        val source = configured()
        val target = AppPreferences(memoryPreferences())
        SettingsLevels.set(target, SettingsLevel.SIMPLE)

        manager(target).importJson(manager(source).exportJson())

        // Comparing exported JSON alone cannot catch settings missing from both exports.
        assertConfigured(target)
        assertEquals(SettingsLevel.ADVANCED, SettingsLevels.current(target))
    }

    @Test fun olderMissingNullAndEmptyExtrasKeepTheReceivingChoices() {
        val documents = listOf(
            """{"schemaVersion":79,"exportedAtEpochMs":0}""",
            """{"schemaVersion":80,"exportedAtEpochMs":0}""",
            """{"schemaVersion":80,"exportedAtEpochMs":0,"extras":null}""",
            """{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{}}""",
            """{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{"portable":{},"device":{},"connections":{}}}""",
            """{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{"portable":{"filterBarShown":null},"device":{"imageCacheMb":null},"connections":{"tvheadendHtspPort":null}}}""",
            """{"schemaVersion":79,"exportedAtEpochMs":0,"extras":{"portable":{"allContinueSystems":[],"lyricsOnlineEnabled":false},"device":{"imageCacheMb":128},"connections":{"tvheadendHtspPort":9982}}}""",
        )
        for (document in documents) {
            val target = configured()
            manager(target).importJson(document)
            assertConfigured(target)
        }
    }

    @Test fun projectMHdrVividTravelsAsDeviceExtraAndOldBackupsKeepTheReceiver() {
        val source = AppPreferences(memoryPreferences()).apply { projectmHdrVivid = true }
        val document = manager(source).exportJson()
        val target = AppPreferences(memoryPreferences())
        manager(target).importJson(document)
        assertTrue(target.projectmHdrVivid)
        manager(target).importJson("""{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{"device":{"imageCacheMb":64}}}""")
        assertTrue(target.projectmHdrVivid)
        manager(target).importJson("""{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{"device":{"projectmHdrVivid":false}}}""")
        assertFalse(target.projectmHdrVivid)
    }

    @Test fun maliCompressedIntermediatesTravelAsDeviceExtraAndOldBackupsKeepTheReceiver() {
        val source = AppPreferences(memoryPreferences()).apply { mpvFragmentFbos = true }
        val document = manager(source).exportJson()
        val target = AppPreferences(memoryPreferences())
        manager(target).importJson(document)
        assertTrue(target.mpvFragmentFbos)
        manager(target).importJson("""{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{"device":{"imageCacheMb":64}}}""")
        assertTrue(target.mpvFragmentFbos)
        manager(target).importJson("""{"schemaVersion":80,"exportedAtEpochMs":0,"extras":{"device":{"mpvFragmentFbos":false}}}""")
        assertFalse(target.mpvFragmentFbos)
    }

    @Test fun explicitEmptyZeroAndFalseValuesReplaceTheReceiverWithoutResettingMissingFields() {
        val target = configured()
        manager(target).importJson("""{
            "schemaVersion":80,"exportedAtEpochMs":0,
            "extras":{
                "portable":{"allContinueSystems":[],"lyricsOnlineEnabled":false,"frameDropOverlayHistory":false},
                "device":{"imageCacheMb":0,"cardImages1080":false}
            }
        }""")
        assertTrue(target.allContinueSystems.isEmpty())
        assertFalse(target.lyricsOnlineEnabled)
        assertFalse(target.frameDropOverlayHistory)
        assertEquals(0, target.imageCacheMb)
        assertFalse(target.cardImages1080)
        assertEquals("advanced", target.settingsLevelKey)
        assertEquals("150", target.teletextSubtitleChoice)
        assertFalse(target.projectmPresetShuffle)
        assertEquals(10982, target.tvheadendHtspPort)
    }

    @Test fun restoredValuesUseTheSettingsNormalizers() {
        val target = configured()
        manager(target).importJson("""{
            "schemaVersion":80,"exportedAtEpochMs":0,
            "extras":{
                "portable":{"settingsLevelKey":"unknown","teletextSubtitleChoice":"9999","viewTransitionStyleKey":"unknown"},
                "device":{"imageCacheMb":9999},
                "connections":{"tvheadendHtspPort":99999}
            }
        }""")
        assertEquals("expert", target.settingsLevelKey)
        assertEquals(SettingsLevel.EXPERT, SettingsLevels.current(target))
        assertEquals("off", target.teletextSubtitleChoice)
        assertEquals("off", target.viewTransitionStyleKey)
        assertEquals(0, target.imageCacheMb)
        assertEquals(65535, target.tvheadendHtspPort)
    }

    @Test fun bundledPresetIdentifiersSurviveTheBackupWireFormat() {
        val favorites = setOf("classic/First.milk", "cream/Second.milk")
        val backup = SettingsBackup(
            schemaVersion = SettingsBackupManager.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 0,
            extras = SettingsBackupExtras(portable = PortableSettingsExtras(projectmFavorites = favorites)),
        )
        assertEquals(favorites, manager(configured()).previewJson(Json.encodeToString(backup)).extras?.portable?.projectmFavorites)
    }

    @Test fun moonlightBackupRestoresOnlyHostProfilesNotDeviceIdentity() {
        val source = configured().apply {
            moonlightEnabled = true
            moonlightHosts = listOf(com.ambient.tv.moonlight.MoonlightHost(
                id = "sunshine-a", host = "gaming-pc.local", port = 47989,
                name = "Gaming PC", macAddress = "AA:BB:CC:DD:EE:FF",
            ))
        }
        val target = configured()
        val receiverId = target.moonlightDeviceId
        manager(target).importJson(manager(source).exportJson(includeCredentials = true, includeSessions = true))
        assertTrue(target.moonlightEnabled)
        assertEquals(source.moonlightHosts, target.moonlightHosts)
        assertEquals(receiverId, target.moonlightDeviceId)
        assertNotEquals(source.moonlightDeviceId, target.moonlightDeviceId)
    }

    @Test fun restoreRevokesOnlyChangedMoonlightPairingOwners() {
        val changed = com.ambient.tv.moonlight.MoonlightHost("changed", "old.local", 47989)
        val retained = com.ambient.tv.moonlight.MoonlightHost("retained", "same.local", 47989)
        val target = configured().apply {
            moonlightEnabled = true
            moonlightHosts = listOf(changed, retained)
        }
        val trust = com.ambient.tv.moonlight.MoonlightHostTrust(memoryPreferences())
        val changedEpoch = trust.epoch(changed.id)
        val retainedEpoch = trust.epoch(retained.id)
        val source = configured().apply {
            moonlightEnabled = true
            moonlightHosts = listOf(changed.copy(host = "new.local"), retained)
        }
        SettingsBackupManager(target, TokenStore(memoryPreferences(), target), null, moonlightTrust = trust)
            .importJson(manager(source).exportJson())
        assertEquals(source.moonlightHosts, target.moonlightHosts)
        assertTrue(trust.epoch(changed.id) > changedEpoch)
        assertEquals(retainedEpoch, trust.epoch(retained.id))
    }

    @Test fun invalidMoonlightHostsRejectBeforeChangingSettings() {
        val target = configured().apply { moonlightEnabled = false }
        val invalid = """{"schemaVersion":85,"exportedAtEpochMs":0,
            "extras":{"connections":{"moonlightEnabled":true,
             "moonlightHosts":[{"id":"bad","host":"http://attacker.invalid","port":47989}]}}}"""
        assertThrows(IllegalArgumentException::class.java) { manager(target).importJson(invalid) }
        assertFalse(target.moonlightEnabled)
        assertTrue(target.moonlightHosts.isEmpty())
    }

    @Test fun receiverActivationPairingTrustAndConsentStayOnTheReceivingDevice() {
        val source = configured()
        val target = AppPreferences(memoryPreferences()).apply {
            youtubeTvLinkEnabled = true
            dlnaRendererEnabled = true
            dlnaRendererAsk = false
            dlnaRendererName = "Living room"
            dlnaRendererTrusted = setOf("local-sender")
            hbbtvConsent = true
        }
        manager(target).importJson(manager(source).exportJson())
        assertTrue(target.youtubeTvLinkEnabled)
        assertTrue(target.dlnaRendererEnabled)
        assertFalse(target.dlnaRendererAsk)
        assertEquals("Living room", target.dlnaRendererName)
        assertEquals(setOf("local-sender"), target.dlnaRendererTrusted)
        assertTrue(target.hbbtvConsent)
    }
}
