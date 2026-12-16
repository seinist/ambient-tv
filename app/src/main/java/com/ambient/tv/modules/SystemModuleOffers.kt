package com.ambient.tv.modules

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.common.SettingsNavigationRow

/*
 * Where an engine is chosen (player, visualizer, motion interpolation, games), a missing engine
 * is offered for installation instead of being hidden. Its own settings stay hidden until it runs.
 */

/** Opens the install dialog of one system library; the dialog lives where this is remembered. */
@Composable
internal fun rememberSystemModuleInstaller(): (SystemModule) -> Unit {
    var pending by remember { mutableStateOf<SystemModule?>(null) }
    pending?.let { module -> SystemModuleDialog(only = module) { pending = null } }
    return remember { { module: SystemModule -> pending = module } }
}

/** The library's name as the UI shows it. */
@Composable
internal fun systemModuleName(module: SystemModule): String =
    module.displayName(stringResource(R.string.module_settings_shaders))

/** Choice label of an engine that is installed from here: "MPV – install" / "MPV – restart needed". */
@Composable
internal fun systemModuleOfferLabel(module: SystemModule, name: String = systemModuleName(module)): String =
    stringResource(if (SystemModuleRequirements.waitsForRestart(module)) R.string.module_option_restart
        else R.string.module_option_install, name)

/** A row that explains what the missing library is for and opens its install. */
@Composable
internal fun SystemModuleInstallRow(module: SystemModule, summary: String, install: (SystemModule) -> Unit) {
    SettingsNavigationRow(
        title = systemModuleOfferLabel(module),
        summary = summary,
        icon = if (SystemModuleRequirements.waitsForRestart(module)) Icons.Filled.RestartAlt else Icons.Filled.Download,
        onClick = { install(module) },
    )
}

/** What a library is doing in this process, as one short line. */
internal fun systemModuleStateLabel(module: SystemModule, status: ModuleAvailability): Int = when {
    // Installed in this process: that version starts with the next process, not now.
    SystemModuleRequirements.waitsForRestart(module) -> R.string.module_state_pending_restart
    else -> when (status.runtime) {
        ModuleRuntimeState.MISSING -> R.string.module_state_missing
        ModuleRuntimeState.BUNDLED_UNVERIFIED -> R.string.module_state_bundled
        ModuleRuntimeState.EXTERNAL_UNVERIFIED -> R.string.module_state_external
        ModuleRuntimeState.ACTIVE_BUNDLED -> R.string.module_state_active_bundled
        ModuleRuntimeState.ACTIVE_EXTERNAL -> R.string.module_state_active_external
        ModuleRuntimeState.FAILED -> R.string.module_state_failed
    }
}
