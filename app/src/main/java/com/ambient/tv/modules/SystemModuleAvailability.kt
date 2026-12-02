package com.ambient.tv.modules

import com.ambient.tv.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Installation and process availability are independent; installing never hot-enables an engine. */
internal enum class ModuleRuntimeState { MISSING, BUNDLED_UNVERIFIED, EXTERNAL_UNVERIFIED, ACTIVE_BUNDLED, ACTIVE_EXTERNAL, FAILED }

internal data class ModuleAvailability(
    val runtime: ModuleRuntimeState,
    val installedVersion: Long? = null,
    val restartRequired: Boolean = false,
    val incompatibleSelection: Boolean = false,
    val selectionError: Boolean = false,
) {
    val usable: Boolean get() = runtime == ModuleRuntimeState.ACTIVE_BUNDLED ||
        runtime == ModuleRuntimeState.ACTIVE_EXTERNAL
}

/**
 * UI-safe snapshot: no disk, JNI, networking or class loading from getters.
 * The bundled predicates are migration bridges, not evidence that an engine
 * initialized successfully. Existing engine probes remain authoritative.
 */
internal object SystemModuleAvailability {
    // Engines this build leaves out of the APK (Modular). Empty in the Full build. Declared first:
    // the registry below asks bundled() while this object initializes.
    private val externalIds: Set<String> = externalModuleIds(BuildConfig.EXTERNAL_MODULES)

    /** The build expects this engine as a download instead of embedding it. Never true in Full. */
    fun external(module: SystemModule): Boolean = module.id in externalIds

    fun bundled(module: SystemModule): Boolean = !external(module) && when (module) {
        SystemModule.LIBRETRODROID -> BuildConfig.LIBRETRODROID_BUNDLED
        SystemModule.VLC -> BuildConfig.VLC_BUNDLED
        SystemModule.SMARTTUBE -> BuildConfig.SMARTTUBE_BUNDLED
        SystemModule.MONOGRAM -> BuildConfig.MONOGRAM_NATIVE
        SystemModule.SPOTIFY -> BuildConfig.SPOTIFY_ENABLED
        SystemModule.PROJECTM, SystemModule.MPV, SystemModule.SVP, SystemModule.FFMPEG -> true
        SystemModule.SHADERS -> BuildConfig.SHADER_RUNTIME_BUNDLED
        SystemModule.MOONLIGHT -> BuildConfig.MOONLIGHT_MODULE_BUNDLED
    }

    /**
     * Whether the engine exists on this installation at all: embedded in the APK, or a
     * downloaded package is selected. This is the one question every screen asks before it
     * shows anything of an engine (sidebar, Home, settings, search, player options). Memory
     * only, safe from UI getters. In the Full build it equals the former build constant.
     */
    fun present(module: SystemModule): Boolean = bundled(module) || state(module).installedVersion != null

    private val registry = ModuleAvailabilityRegistry(::bundled)
    val states get() = registry.states
    fun state(module: SystemModule) = registry.state(module)
    fun observeSelection(module: SystemModule, version: Long?) = registry.observeSelection(module, version)
    fun selectionChanged(module: SystemModule, version: Long?) = registry.selectionChanged(module, version)
    fun reportSelectionFailure(module: SystemModule) = registry.reportSelectionFailure(module)
    fun reportIncompatibleSelection(module: SystemModule, version: Long) = registry.reportIncompatibleSelection(module, version)
    fun reportProbe(module: SystemModule, external: Boolean, success: Boolean) {
        val offered = state(module).usable
        registry.reportProbe(module, external, success)
        if (module in setOf(SystemModule.SPOTIFY, SystemModule.MONOGRAM, SystemModule.SMARTTUBE, SystemModule.LIBRETRODROID, SystemModule.MOONLIGHT) && offered != state(module).usable)
            com.ambient.tv.data.local.LoginStateSignal.changed()
    }
    /**
     * Result of loading the engine that is embedded in the APK. It only updates the state shown
     * in the module settings; whether the app offers the engine is decided as before, so nothing
     * else is notified.
     */
    fun reportBundledProbe(module: SystemModule, success: Boolean) = registry.reportProbe(module, external = false, success = success)

    fun reportFailure(module: SystemModule) {
        val offered = state(module).usable
        registry.reportFailure(module)
        if (module in setOf(SystemModule.SPOTIFY, SystemModule.MONOGRAM, SystemModule.SMARTTUBE, SystemModule.LIBRETRODROID, SystemModule.MOONLIGHT) && offered != state(module).usable)
            com.ambient.tv.data.local.LoginStateSignal.changed()
    }

    /** Legacy providers retain their compile-time behavior until their loader is migrated. */
    val smartTubeOffered: Boolean get() = state(SystemModule.SMARTTUBE).usable
    val monogramOffered: Boolean get() = state(SystemModule.MONOGRAM).usable
    val spotifyOffered: Boolean get() = state(SystemModule.SPOTIFY).usable
}

internal class ModuleAvailabilityRegistry(private val bundled: (SystemModule) -> Boolean) {
    private val mutable = MutableStateFlow(SystemModule.entries.associateWith {
        ModuleAvailability(if (bundled(it)) ModuleRuntimeState.BUNDLED_UNVERIFIED else ModuleRuntimeState.MISSING)
    })
    val states: StateFlow<Map<SystemModule, ModuleAvailability>> = mutable.asStateFlow()

    fun state(module: SystemModule): ModuleAvailability = mutable.value.getValue(module)

    fun observeSelection(module: SystemModule, version: Long?) = change(module) { previous ->
        if (previous.restartRequired) previous.copy(installedVersion = version, selectionError = false)
        else if (previous.usable && previous.installedVersion != version) previous.copy(
            installedVersion = version,
            restartRequired = true,
            incompatibleSelection = false,
            selectionError = false,
        )
        else previous.copy(
            installedVersion = version,
            selectionError = false,
            runtime = when (previous.runtime) {
                ModuleRuntimeState.ACTIVE_BUNDLED, ModuleRuntimeState.ACTIVE_EXTERNAL, ModuleRuntimeState.FAILED -> previous.runtime
                else -> if (previous.incompatibleSelection && bundled(module)) ModuleRuntimeState.BUNDLED_UNVERIFIED
                    else if (version != null) ModuleRuntimeState.EXTERNAL_UNVERIFIED
                    else if (bundled(module)) ModuleRuntimeState.BUNDLED_UNVERIFIED else ModuleRuntimeState.MISSING
            },
        )
    }

    fun selectionChanged(module: SystemModule, version: Long?) = change(module) {
        it.copy(installedVersion = version, restartRequired = true, incompatibleSelection = false, selectionError = false)
    }

    fun reportIncompatibleSelection(module: SystemModule, version: Long) = change(module) {
        it.copy(installedVersion = version, incompatibleSelection = true,
            runtime = if (bundled(module)) ModuleRuntimeState.BUNDLED_UNVERIFIED else ModuleRuntimeState.FAILED)
    }

    fun reportProbe(module: SystemModule, external: Boolean, success: Boolean) = change(module) {
        it.copy(runtime = when {
            success && external -> ModuleRuntimeState.ACTIVE_EXTERNAL
            success -> ModuleRuntimeState.ACTIVE_BUNDLED
            it.runtime == ModuleRuntimeState.FAILED -> ModuleRuntimeState.FAILED
            !external && !bundled(module) && (it.installedVersion == null || it.restartRequired) -> ModuleRuntimeState.MISSING
            else -> ModuleRuntimeState.FAILED
        })
    }

    fun reportSelectionFailure(module: SystemModule) = change(module) { it.copy(selectionError = true) }

    fun reportFailure(module: SystemModule) = change(module) { it.copy(runtime = ModuleRuntimeState.FAILED) }

    private fun change(module: SystemModule, transform: (ModuleAvailability) -> ModuleAvailability) {
        mutable.update { current -> current + (module to transform(current.getValue(module))) }
    }
}

/** Parses BuildConfig.EXTERNAL_MODULES ("spotify,…"); unknown names fail the first use loudly. */
internal fun externalModuleIds(value: String): Set<String> =
    value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        .onEach { requireNotNull(SystemModule.fromId(it)) { "Unknown external module: $it" } }.toSet()
