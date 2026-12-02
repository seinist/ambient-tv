package com.ambient.tv.modules

import org.junit.Assert.*
import org.junit.Test

class SystemModuleAvailabilityTest {
    private val module = SystemModule.PROJECTM

    @Test fun selectionFailureDoesNotDisableActiveRuntime() {
        val registry = ModuleAvailabilityRegistry { true }
        registry.reportProbe(module, external = false, success = true)
        registry.reportSelectionFailure(module)
        assertTrue(registry.state(module).usable)
        assertTrue(registry.state(module).selectionError)
        registry.observeSelection(module, null)
        assertFalse(registry.state(module).selectionError)
        assertTrue(registry.state(module).usable)
        registry.reportFailure(module)
        assertFalse(registry.state(module).usable)
    }

    @Test fun installationAloneNeverMakesModuleUsable() {
        val registry = ModuleAvailabilityRegistry { false }
        assertEquals(ModuleRuntimeState.MISSING, registry.state(module).runtime)
        registry.selectionChanged(module, 2)
        assertFalse(registry.state(module).usable)
        assertTrue(registry.state(module).restartRequired)
        registry.observeSelection(module, 2)
        assertEquals(ModuleRuntimeState.MISSING, registry.state(module).runtime)
        val restarted = ModuleAvailabilityRegistry { false }
        restarted.observeSelection(module, 2)
        assertEquals(ModuleRuntimeState.EXTERNAL_UNVERIFIED, restarted.state(module).runtime)
        assertFalse(restarted.state(module).usable)
        restarted.reportProbe(module, external = true, success = true)
        assertEquals(ModuleRuntimeState.ACTIVE_EXTERNAL, restarted.state(module).runtime)
        assertTrue(restarted.state(module).usable)
        assertFalse(restarted.state(module).restartRequired)
    }

    @Test fun removalPreservesCurrentProcessUntilRestart() {
        val registry = ModuleAvailabilityRegistry { false }
        registry.observeSelection(module, 1)
        registry.reportProbe(module, external = true, success = true)
        registry.selectionChanged(module, null)
        assertTrue(registry.state(module).usable)
        assertTrue(registry.state(module).restartRequired)
        assertNull(registry.state(module).installedVersion)
        val restarted = ModuleAvailabilityRegistry { false }
        restarted.observeSelection(module, null)
        assertFalse(restarted.state(module).usable)
    }

    @Test fun failedProbeNeverEnablesBundledOrDownloadedCode() {
        val registry = ModuleAvailabilityRegistry { true }
        assertFalse(registry.state(module).usable)
        registry.reportProbe(module, external = false, success = false)
        assertEquals(ModuleRuntimeState.FAILED, registry.state(module).runtime)
        registry.observeSelection(module, 3)
        assertFalse(registry.state(module).usable)
        registry.reportProbe(module, external = true, success = false)
        assertEquals(ModuleRuntimeState.FAILED, registry.state(module).runtime)
    }

    @Test fun incompatibleSelectionCanUseBundledCodeOnlyAfterProbe() {
        val registry = ModuleAvailabilityRegistry { true }
        registry.observeSelection(module, 2)
        registry.reportIncompatibleSelection(module, 2)
        assertTrue(registry.state(module).incompatibleSelection)
        assertFalse(registry.state(module).usable)
        registry.observeSelection(module, 2)
        assertEquals(ModuleRuntimeState.BUNDLED_UNVERIFIED, registry.state(module).runtime)
        registry.reportProbe(module, external = false, success = true)
        assertTrue(registry.state(module).usable)
        assertTrue(registry.state(module).incompatibleSelection)
        registry.selectionChanged(module, 3)
        assertFalse(registry.state(module).incompatibleSelection)
        assertTrue(registry.state(module).restartRequired)
        val modular = ModuleAvailabilityRegistry { false }
        modular.reportIncompatibleSelection(module, 2)
        assertEquals(ModuleRuntimeState.FAILED, modular.state(module).runtime)
    }

    @Test fun observedCrossProcessSelectionChangeRequiresRestartWithoutHotSwap() {
        val registry = ModuleAvailabilityRegistry { false }
        registry.observeSelection(module, 1)
        registry.reportProbe(module, external = true, success = true)
        registry.observeSelection(module, 1)
        assertFalse(registry.state(module).restartRequired)
        registry.observeSelection(module, 2)
        assertTrue(registry.state(module).restartRequired)
        assertEquals(ModuleRuntimeState.ACTIVE_EXTERNAL, registry.state(module).runtime)
        assertEquals(2L, registry.state(module).installedVersion)
        registry.observeSelection(module, null)
        assertTrue(registry.state(module).usable)
        assertTrue(registry.state(module).restartRequired)
    }

    @Test fun bundledEngineRemainsUsableWhileNewSelectionAwaitsRestart() {
        val registry = ModuleAvailabilityRegistry { true }
        registry.reportProbe(module, external = false, success = true)
        registry.selectionChanged(module, 4)
        assertEquals(ModuleRuntimeState.ACTIVE_BUNDLED, registry.state(module).runtime)
        assertTrue(registry.state(module).usable)
        assertTrue(registry.state(module).restartRequired)
        assertEquals(4L, registry.state(module).installedVersion)
    }

    @Test fun anEngineIsPresentWhenEmbeddedOrWhenAPackageIsSelected() {
        // Full build: presence equals what the APK embeds, for every engine.
        SystemModule.entries.forEach { module ->
            assertEquals(module.id, SystemModuleAvailability.bundled(module), SystemModuleAvailability.present(module))
        }
        // The rule itself, independent of this build: a selected package makes a missing engine present.
        val registry = ModuleAvailabilityRegistry { false }
        assertNull(registry.state(SystemModule.SPOTIFY).installedVersion)
        registry.observeSelection(SystemModule.SPOTIFY, 7L)
        assertEquals(7L, registry.state(SystemModule.SPOTIFY).installedVersion)
    }

    @Test fun externalModuleListParsesAndRejectsUnknownNames() {
        assertEquals(emptySet<String>(), externalModuleIds(""))
        assertEquals(setOf("spotify"), externalModuleIds("spotify"))
        assertEquals(setOf("spotify", "vlc"), externalModuleIds(" spotify, vlc ,"))
        assertThrows(IllegalArgumentException::class.java) { externalModuleIds("spotify,unknown") }
    }

    @Test fun theFullBuildLeavesNoEngineOut() {
        // Unit tests run against the Full build: nothing is external, so bundled() is what the
        // build flags say and nothing depends on a download.
        SystemModule.entries.forEach { assertFalse(it.id, SystemModuleAvailability.external(it)) }
        listOf(SystemModule.PROJECTM, SystemModule.MPV, SystemModule.SVP, SystemModule.VLC, SystemModule.LIBRETRODROID)
            .forEach { assertTrue(it.id, SystemModuleAvailability.bundled(it)) }
    }

    @Test fun fullBuildNeverOffersOrMissesAnEngine() {
        // Full: nothing is installable-instead-of-embedded, so "Add system" behaves exactly as before.
        SystemModule.entries.forEach { assertFalse(it.id, SystemModuleHost.offered(it)) }
        com.ambient.tv.ui.common.MediaSystem.entries.forEach { system ->
            // Also for an engine this build does not contain (Spotify off, Moonlight experimental
            // only): choosing the system must never open an install dialog in the Full build.
            assertNull(system.key, missingEngine(system))
        }
        assertEquals(SystemModule.SPOTIFY, engineOf(com.ambient.tv.ui.common.MediaSystem.SPOTIFY))
        assertEquals(SystemModule.MOONLIGHT, engineOf(com.ambient.tv.ui.common.MediaSystem.MOONLIGHT))
    }

    @Test fun moonlightQuestionsEqualTheBuildFlagsInTheFullBuild() {
        assertEquals(com.ambient.tv.BuildConfig.MOONLIGHT_NATIVE, com.ambient.tv.moonlight.MoonlightFeature.nativeAvailable)
        assertEquals(com.ambient.tv.BuildConfig.MOONLIGHT_EXPERIMENTAL, com.ambient.tv.moonlight.MoonlightFeature.setupAvailable)
    }

    @Test fun shaderRuntimeQuestionEqualsTheBuildFlagInTheFullBuild() {
        assertEquals(com.ambient.tv.BuildConfig.LIBRASHADER_NATIVE, com.ambient.tv.games.GameShaderRuntime.nativeAvailable)
    }

    @Test fun mpvIsShownAndUnfilteredInTheFullBuild() {
        val mpv = com.ambient.tv.ui.player.backend.MpvBackendAvailability
        assertTrue(mpv.shown)
        assertEquals("mpv", mpv.displayed("mpv"))
        assertEquals("vlc", mpv.displayed("vlc"))
        val options = listOf("media3", "vlc", "mpv")
        assertEquals(options, mpv.offered(options) { it })
    }

    @Test fun svpIsNeverTakenFromAPackageInABuildThatEmbedsIt() {
        // Full build: no SVP contract, so no package can be installed or loaded next to the embedded copy.
        assertFalse(SystemModule.SVP in SystemModuleHost.supported)
        assertTrue(SystemModuleAvailability.present(SystemModule.SVP))
    }

    @Test fun projectMIsShownAndUnfilteredInTheFullBuild() {
        val projectM = com.ambient.tv.ui.common.projectm.ProjectMAvailability
        assertTrue(projectM.shown)
        assertEquals("projectm", projectM.displayed("projectm"))
        val modes = listOf("cover", "spectrum", "projectm", "off")
        assertEquals(modes, projectM.offered(modes))
    }

    @Test fun gameEngineIsPresentInTheFullBuild() {
        assertTrue(com.ambient.tv.games.GameEngine.present)
        assertEquals(SystemModule.LIBRETRODROID, engineOf(com.ambient.tv.ui.common.MediaSystem.ROMM))
    }

    @Test fun ffmpegIsNeverTakenFromAPackageInABuildThatEmbedsIt() {
        // Full build: FFmpeg has no contract, MPV requires nothing, and nothing links across packages.
        assertFalse(SystemModule.FFMPEG in SystemModuleHost.supported)
        assertTrue(SystemModuleAvailability.present(SystemModule.FFMPEG))
        SystemModule.entries.forEach { assertEquals(it.id, emptySet<SystemModule>(), SystemModuleHost.requirements(it)) }
        assertTrue(com.ambient.tv.ui.player.backend.MpvBackendAvailability.shown)
    }

    @Test fun vlcIsPresentAndNeverDisabledByTheEngineQuestionInTheFullBuild() {
        assertTrue(com.ambient.tv.ui.player.backend.VlcEngine.present)
        val mpv = com.ambient.tv.ui.player.backend.MpvBackendAvailability
        assertEquals("vlc", mpv.displayed("vlc"))
        assertEquals(listOf("media3", "vlc", "mpv"), mpv.offered(listOf("media3", "vlc", "mpv")) { it })
        assertEquals(com.ambient.tv.ui.player.backend.PlaybackBackend.VLC,
            com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve("vlc"))
    }

    @Test fun youTubeEngineIsPresentInTheFullBuild() {
        assertTrue(com.ambient.tv.youtube.YouTubeEngineModule.present)
        assertEquals(SystemModule.SMARTTUBE, engineOf(com.ambient.tv.ui.common.MediaSystem.YOUTUBE))
        assertEquals(SystemModule.SMARTTUBE, engineOf(com.ambient.tv.ui.common.MediaSystem.TRAILERS))
    }

    @Test fun telegramQuestionEqualsTheBuildFlagInTheFullBuild() {
        assertEquals(com.ambient.tv.BuildConfig.MONOGRAM_NATIVE, com.ambient.tv.data.telegram.TelegramEngine.available)
        assertEquals(SystemModule.MONOGRAM, engineOf(com.ambient.tv.ui.common.MediaSystem.TELEGRAM))
    }
}
