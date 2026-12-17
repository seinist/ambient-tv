package com.ambient.tv.updates

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.compose.material3.CircularProgressIndicator
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.R
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.ui.common.RightPanelChoice
import com.ambient.tv.ui.common.RightPanelDivider
import com.ambient.tv.ui.common.RightPanelInfoRow
import com.ambient.tv.ui.common.TvSettingRow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** The network panel's Updates page talks to the app-wide center through this. */
@HiltViewModel
class PackageUpdatesViewModel @Inject constructor(center: PackageUpdateCenter) :
    ViewModel(), PackageUpdateControls by center

/** One line for the network panel's overview: how many updates wait, or that all is current. */
@Composable
internal fun packageUpdatesSummary(state: PackageUpdatesState): String = when {
    state.items.isNotEmpty() -> stringResource(R.string.updates_summary_count, state.items.size.toString())
    state.checking -> stringResource(R.string.updates_checking)
    else -> stringResource(R.string.updates_none)
}

/**
 * The Updates page inside the network panel: the automatic switch, a restart while a system
 * library waits for one, and one row per pending update (a row applies that update).
 */
@Composable
internal fun PackageUpdatesPage(state: PackageUpdatesState, controls: PackageUpdateControls) {
    // Opening the page recomputes the list (installed packs may have changed meanwhile).
    LaunchedEffect(Unit) { controls.refresh() }
    TvSettingRow(
        title = stringResource(R.string.updates_automatic),
        body = stringResource(R.string.updates_automatic_hint),
        checked = state.automatic,
        onCheckedChange = controls::setAutomatic,
    )
    RightPanelDivider()
    val modules by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
    if (modules.values.any { it.restartRequired }) {
        val context = LocalContext.current
        RightPanelChoice(
            text = stringResource(R.string.module_settings_restart_now),
            subtitle = stringResource(R.string.module_settings_restart),
            selected = false,
            icon = Icons.Filled.RestartAlt,
            onClick = { com.ambient.tv.data.local.RestartApp.now(context, "apply system library changes") },
        )
    }
    if (state.items.isEmpty()) {
        RightPanelInfoRow(stringResource(if (state.checking) R.string.updates_checking else R.string.updates_none))
        return
    }
    state.items.forEach { update ->
        val applying = update.key in state.applying
        RightPanelChoice(
            text = packageUpdateTitle(update),
            subtitle = when {
                applying -> stringResource(R.string.updates_applying)
                update.key in state.failed -> stringResource(R.string.updates_failed)
                else -> packageUpdateDetail(update)
            },
            selected = false,
            icon = packageUpdateIcon(update.kind),
            leading = if (applying) ({
                CircularProgressIndicator(Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary, strokeWidth = 2.dp)
            }) else null,
            enabled = !applying,
            onClick = { controls.apply(update) },
        )
    }
}

@Composable
private fun packageUpdateTitle(update: PackageUpdate): String = when (update.kind) {
    PackageUpdateKind.APP -> "Ambient TV"
    PackageUpdateKind.MODULE -> SystemModule.fromId(update.id)?.let { com.ambient.tv.modules.systemModuleName(it) } ?: update.id
    PackageUpdateKind.CORES -> stringResource(R.string.updates_cores)
    PackageUpdateKind.SHADERS -> stringResource(R.string.updates_shaders)
    PackageUpdateKind.LANGUAGE -> java.util.Locale.forLanguageTag(update.id).let { it.getDisplayName(it) }
        .replaceFirstChar { it.titlecase() }
}

@Composable
private fun packageUpdateDetail(update: PackageUpdate): String = when (update.kind) {
    PackageUpdateKind.CORES -> stringResource(R.string.updates_cores_detail, update.count.toString())
    PackageUpdateKind.SHADERS -> stringResource(R.string.updates_new_version)
    PackageUpdateKind.LANGUAGE -> stringResource(R.string.updates_language_detail)
    else -> {
        val from = update.from
        val to = update.to
        when {
            from != null && to != null -> stringResource(R.string.updates_version_change, from, to)
            to != null -> stringResource(R.string.updates_version_new, to)
            else -> stringResource(R.string.updates_new_version)
        }
    }
}

private fun packageUpdateIcon(kind: PackageUpdateKind) = when (kind) {
    PackageUpdateKind.APP -> Icons.Filled.SystemUpdate
    PackageUpdateKind.MODULE -> Icons.Filled.Extension
    PackageUpdateKind.CORES -> Icons.Filled.SportsEsports
    PackageUpdateKind.SHADERS -> Icons.Filled.Palette
    PackageUpdateKind.LANGUAGE -> Icons.Filled.Language
}
