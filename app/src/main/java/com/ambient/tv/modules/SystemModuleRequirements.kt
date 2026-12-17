package com.ambient.tv.modules

import com.ambient.tv.BuildConfig
import com.ambient.tv.ui.common.MediaSystem

/**
 * Which optional engine a media system cannot run without. A system whose engine is missing
 * stays invisible everywhere except in "Add system", which offers to install the engine.
 */
internal object SystemModuleRequirements {
    /** Null for systems that every APK can run by itself. */
    fun moduleFor(system: MediaSystem): SystemModule? = when (system) {
        MediaSystem.ROMM -> SystemModule.LIBRETRODROID
        MediaSystem.TELEGRAM -> SystemModule.MONOGRAM
        MediaSystem.SPOTIFY -> SystemModule.SPOTIFY
        MediaSystem.YOUTUBE -> SystemModule.SMARTTUBE
        MediaSystem.MOONLIGHT -> if (BuildConfig.MOONLIGHT_EXPERIMENTAL && BuildConfig.MOONLIGHT_NATIVE)
            SystemModule.MOONLIGHT else null
        else -> null
    }

    /**
     * The engine is not usable in this process, but this APK can take it as a system library:
     * missing, failed, or installed and waiting for a restart. While the start probe still runs
     * (not yet verified) nothing is offered, so a bundled engine never flashes up as missing.
     */
    fun installable(module: SystemModule): Boolean {
        if (module !in SystemModuleHost.supported) return false
        val state = SystemModuleAvailability.state(module)
        if (state.usable) return false
        return state.runtime == ModuleRuntimeState.MISSING || state.runtime == ModuleRuntimeState.FAILED ||
            state.restartRequired
    }

    /** The system library to install before [system] can be set up, or null when none is needed. */
    fun missingFor(system: MediaSystem): SystemModule? = moduleFor(system)?.takeIf(::installable)

    /**
     * Installed or updated in this process; that version only starts with the next one. Also true
     * for an engine that runs its bundled or older copy until then.
     */
    fun waitsForRestart(module: SystemModule): Boolean =
        SystemModuleAvailability.state(module).let { it.restartRequired && it.installedVersion != null }

    /** The note on an "Add system" card whose engine is missing. */
    fun catalogNote(module: SystemModule): Int =
        if (waitsForRestart(module)) com.ambient.tv.R.string.module_state_pending_restart
        else com.ambient.tv.R.string.module_required_status
}

/** The library's name in the UI; only the shader presets have a translated name ([shadersLabel]). */
internal fun SystemModule.displayName(shadersLabel: String): String = when (this) {
    SystemModule.SHADERS -> shadersLabel
    SystemModule.PROJECTM -> "ProjectM"
    SystemModule.MPV -> "MPV"
    SystemModule.VLC -> "VLC"
    SystemModule.SPOTIFY -> "Spotify (Rusty)"
    SystemModule.MONOGRAM -> "Monogram"
    SystemModule.SMARTTUBE -> "SmartTube"
    SystemModule.LIBRETRODROID -> "LibretroDroid"
    SystemModule.MOONLIGHT -> "Moonlight"
    SystemModule.SVP -> "SVP"
    SystemModule.SHADERTOY -> "Shadertoy"
}
