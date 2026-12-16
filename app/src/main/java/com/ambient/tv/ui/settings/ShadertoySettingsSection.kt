package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.BuiltInKeys
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.shadertoy.SHADERTOY_INTERVALS
import com.ambient.tv.ui.common.shadertoy.ShadertoyEntryPoint
import com.ambient.tv.ui.common.shadertoy.ShadertoyRepository
import com.ambient.tv.ui.common.shadertoy.ShadertoyResolution
import com.ambient.tv.ui.common.shadertoy.ShadertoySettings
import com.ambient.tv.ui.common.shadertoy.shadertoyResolutionLabel
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings › Visualizer while Shadertoy is chosen: the same options as the player's panel, the
 * shaders package offer when the shipped collection is missing, and the Shadertoy.com API key.
 */
@Composable
internal fun ShadertoySettingsSection(
    installable: (com.ambient.tv.modules.SystemModule) -> Boolean,
    install: (com.ambient.tv.modules.SystemModule) -> Unit,
    projectmAvailable: Boolean,
) {
    val context = LocalContext.current
    val settings = remember { ShadertoySettings(context) }
    var showName by remember { mutableStateOf(settings.showPresetName) }
    var shuffle by remember { mutableStateOf(settings.shuffle) }
    var interval by remember { mutableIntStateOf(settings.intervalSeconds) }
    var resolution by remember { mutableStateOf(settings.resolutionKey) }
    var fps by remember { mutableIntStateOf(settings.fps) }
    var builtIns by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        builtIns = withContext(Dispatchers.IO) { ShadertoyRepository(context).builtIns().size }
    }
    val displayLines = LocalView.current.display?.mode?.let { minOf(it.physicalWidth, it.physicalHeight) } ?: 0

    SettingsGroup(subtitle = stringResource(R.string.settings_shadertoy_hint), explains = true) {
        if (builtIns == 0 && installable(com.ambient.tv.modules.SystemModule.SHADERTOY)) {
            com.ambient.tv.modules.SystemModuleInstallRow(
                com.ambient.tv.modules.SystemModule.SHADERTOY,
                stringResource(R.string.shadertoy_no_builtin_presets),
                install,
            )
        } else if (builtIns == 0) {
            Text(stringResource(R.string.shadertoy_no_builtin_presets), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TvSettingRow(
            title = stringResource(R.string.settings_projectm_show_preset_name),
            body = stringResource(R.string.settings_projectm_show_preset_name_hint),
            checked = showName,
            onCheckedChange = { showName = it; settings.showPresetName = it },
        )
        SettingsSelect(label = stringResource(R.string.settings_projectm_order), options = listOf(
            SettingsSelectOption(text = stringResource(R.string.settings_projectm_order_list), selected = !shuffle,
                onClick = { shuffle = false; settings.shuffle = false }),
            SettingsSelectOption(text = stringResource(R.string.settings_projectm_order_shuffle), selected = shuffle,
                onClick = { shuffle = true; settings.shuffle = true }),
        ))
        SettingsSelect(label = stringResource(R.string.settings_projectm_interval), options = SHADERTOY_INTERVALS.map { seconds ->
            SettingsSelectOption(
                text = stringResource(R.string.settings_projectm_seconds, seconds),
                selected = interval == seconds,
                onClick = { interval = seconds; settings.intervalSeconds = seconds },
            )
        })
        SettingsSubheader(stringResource(R.string.settings_section_general_quality_output))
        SettingsSelect(
            label = stringResource(R.string.settings_projectm_resolution),
            description = stringResource(R.string.shadertoy_resolution_hint),
            options = ShadertoyResolution.options(displayLines).map { key ->
                SettingsSelectOption(
                    text = shadertoyResolutionLabel(key),
                    selected = ShadertoyResolution.displayedKey(resolution, displayLines) == key,
                    onClick = { resolution = key; settings.resolutionKey = key },
                )
            },
        )
        SettingsSelect(
            label = stringResource(R.string.shadertoy_fps),
            description = stringResource(R.string.shadertoy_fps_hint),
            options = listOf(30, 60).map { value ->
                SettingsSelectOption(
                    text = stringResource(R.string.shadertoy_fps_value, value),
                    selected = fps == value,
                    onClick = { fps = value; settings.fps = value },
                )
            },
        )
        Text(
            stringResource(if (projectmAvailable) R.string.shadertoy_native_audio_hint else R.string.shadertoy_native_audio_missing),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    SettingsSubheader(stringResource(R.string.shadertoy_search))
    ShadertoyApiKeyGroup()
}

/** The user's own Shadertoy.com key; hidden when the build carries one. */
@Composable
@Suppress("DEPRECATION")
private fun ShadertoyApiKeyGroup() {
    val context = LocalContext.current
    val tokens = remember {
        EntryPointAccessors.fromApplication(context.applicationContext, ShadertoyEntryPoint::class.java).tokenStore()
    }
    var keySet by remember { mutableStateOf(!tokens.shadertoyApiKey.isNullOrBlank()) }
    // A stored key is never shown again; an empty field keeps it.
    var key by remember { mutableStateOf("") }
    SettingsGroup(subtitle = stringResource(R.string.shadertoy_api_key_hint), explains = true) {
        if (BuiltInKeys.shadertoyApiKey != null) {
            Text(stringResource(R.string.shadertoy_api_key_builtin), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@SettingsGroup
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TvTextField(
                key,
                { key = it.trim() },
                stringResource(if (keySet) R.string.shadertoy_api_key_set else R.string.shadertoy_api_key),
                Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(stringResource(R.string.files_save), {
                    if (key.isNotBlank()) tokens.shadertoyApiKey = key
                    key = ""
                    keySet = !tokens.shadertoyApiKey.isNullOrBlank()
                }, enabled = key.isNotBlank())
                if (keySet) TvActionButton(stringResource(R.string.shadertoy_api_key_remove), {
                    tokens.shadertoyApiKey = null
                    key = ""
                    keySet = false
                })
            }
        }
    }
}
