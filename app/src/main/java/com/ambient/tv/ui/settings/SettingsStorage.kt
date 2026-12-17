package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.R
import com.ambient.tv.data.local.AppStorage
import com.ambient.tv.data.local.RestartApp
import com.ambient.tv.data.local.StorageGroup

/**
 * Where the large, rebuildable data lives: internal storage or an external drive. The choice is
 * stored and applied at the next start ([AppStorage.init] moves the data before any database
 * opens), so the page confirms with a restart.
 */
internal fun LazyListScope.storageSettingsItems() {
    item(key = "storage:intro") {
        SettingsGroup(subtitle = null) {
            Text(
                stringResource(R.string.settings_storage_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    item(key = "storage:body") { StorageSettingsBody() }
}

@Composable
private fun StorageSettingsBody() {
    val context = LocalContext.current
    val locations = remember { AppStorage.locations(context) }
    val saved = remember { AppStorage.choice(context) }
    var location by remember { mutableStateOf(saved.location.takeIf { id -> locations.any { it.id == id } } ?: AppStorage.INTERNAL) }
    var groups by remember { mutableStateOf(saved.groups) }
    var adopt by remember { mutableStateOf(false) }
    fun bytes(n: Long) = android.text.format.Formatter.formatShortFileSize(context, n)

    val selectedLocation = locations.firstOrNull { it.id == location } ?: locations.first()
    val existingAt = remember(location) {
        locations.firstOrNull { it.id == location }?.takeUnless { it.internal }?.let { AppStorage.existingDataTime(context, it) }
    }
    val changed = location != AppStorage.activeLocation ||
        (if (location == AppStorage.INTERNAL) emptySet() else groups) != AppStorage.activeGroups

    SettingsGroup {
        // Drive: internal storage, or a mounted USB/SD volume with its free space.
        SettingsSelect(
            label = stringResource(R.string.settings_storage_location),
            description = if (locations.size <= 1) stringResource(R.string.settings_storage_no_drive) else null,
            options = locations.map { loc ->
                SettingsSelectOption(
                    text = if (loc.internal) stringResource(R.string.settings_storage_internal, bytes(loc.freeBytes))
                    else stringResource(R.string.settings_storage_drive, loc.label.ifBlank { stringResource(R.string.settings_storage_drive_generic) }, bytes(loc.freeBytes)),
                    selected = loc.id == location,
                    onClick = { location = loc.id; adopt = false },
                )
            },
        )

        if (!selectedLocation.internal) {
            // Which groups move. The game library carries the scraped metadata, so moving it means
            // games are not read in and scraped again.
            SettingsSelect(
                label = stringResource(R.string.settings_storage_groups),
                multiple = true,
                description = stringResource(R.string.settings_storage_groups_hint),
                options = StorageGroup.entries.map { group ->
                    SettingsSelectOption(
                        text = when (group) {
                            StorageGroup.CACHES -> stringResource(R.string.settings_storage_group_caches)
                            StorageGroup.GAMES -> stringResource(R.string.settings_storage_group_games)
                        },
                        selected = group in groups,
                        onClick = { groups = if (group in groups) groups - group else groups + group },
                    )
                },
            )
            if (!AppStorage.persistentFolders()) {
                Text(
                    stringResource(R.string.settings_storage_app_folder_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            existingAt?.let { stamp ->
                // Data from an earlier use is already on the drive: keep it, or overwrite with the
                // data that is here now.
                SettingsSelect(
                    label = stringResource(R.string.settings_storage_existing),
                    description = stringResource(R.string.settings_storage_existing_hint,
                        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(stamp))),
                    options = listOf(
                        SettingsSelectOption(
                            text = stringResource(R.string.settings_storage_existing_use),
                            selected = adopt,
                            onClick = { adopt = true },
                        ),
                        SettingsSelectOption(
                            text = stringResource(R.string.settings_storage_existing_replace),
                            selected = !adopt,
                            onClick = { adopt = false },
                        ),
                    ),
                )
            }
        }

        Text(
            stringResource(R.string.settings_storage_current,
                if (AppStorage.activeLocation == AppStorage.INTERNAL) stringResource(R.string.settings_storage_internal_short)
                else locations.firstOrNull { it.id == AppStorage.activeLocation }?.label?.ifBlank { stringResource(R.string.settings_storage_drive_generic) }
                    ?: stringResource(R.string.settings_storage_drive_generic),
                bytes(AppStorage.usedBytes(context))),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // My Media keeps its database (watch progress) and pictures internal; shown once a library exists.
        val myMedia by androidx.compose.runtime.produceState<Pair<Long, Long>?>(null) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val database = context.getDatabasePath(com.ambient.tv.data.mymedia.MyMediaDatabase.NAME)
                if (!database.isFile) null
                else database.length() to (java.io.File(context.filesDir, com.ambient.tv.data.mymedia.artwork.ArtworkStore.FOLDER).listFiles()?.sumOf { it.length() } ?: 0L)
            }
        }
        myMedia?.let { (library, pictures) ->
            Text(
                stringResource(R.string.my_media_storage_usage, bytes(library), bytes(pictures)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (AppStorage.externalMissing) Text(
            stringResource(R.string.settings_storage_missing),
            style = MaterialTheme.typography.bodyMedium,
            color = com.ambient.tv.notifications.NetworkProblemColor,
        )

        com.ambient.tv.ui.common.SettingsActionRow(Modifier) {
            val effectiveGroups = if (selectedLocation.internal) emptySet() else groups
            com.ambient.tv.ui.common.TvActionButton(
                text = stringResource(R.string.settings_storage_apply),
                enabled = changed && (selectedLocation.internal || effectiveGroups.isNotEmpty()),
                onClick = {
                    AppStorage.choose(context, AppStorage.Choice(
                        location = if (effectiveGroups.isEmpty()) AppStorage.INTERNAL else location,
                        groups = effectiveGroups,
                        adoptExisting = adopt && existingAt != null,
                    ))
                    RestartApp.now(context)
                },
            )
        }
        if (changed) Text(
            stringResource(R.string.settings_storage_restart_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
