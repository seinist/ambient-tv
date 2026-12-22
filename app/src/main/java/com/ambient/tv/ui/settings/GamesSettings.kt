package com.ambient.tv.ui.settings

import com.ambient.tv.ui.common.describesSection
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.ui.common.initialDialogFocus
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import com.ambient.tv.games.GameCore
import com.ambient.tv.games.GameCoreOption
import com.ambient.tv.games.GameDataImporter
import com.ambient.tv.games.RetroAchievementsClient
import com.ambient.tv.games.GameCoreChannel
import com.ambient.tv.games.GameCoreBuildbotConsentRequired
import com.ambient.tv.games.GameCoreSource
import com.ambient.tv.games.GameCoreStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.ambient.tv.games.GameBiosManager
import com.ambient.tv.games.GameBiosState
import com.ambient.tv.games.GameCoreManager
import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameSettings
import com.ambient.tv.games.GamePerformanceProfile
import com.ambient.tv.games.GameSystems
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.games.titleRes
import com.ambient.tv.ui.games.gameOperationError
import com.ambient.tv.ui.theme.LocalUiTokens
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface GamesSettingsEntryPoint {
    fun bios(): GameBiosManager
    fun cores(): GameCoreManager
    fun roms(): GameRomPreparer
    fun data(): GameDataImporter
    fun retroAchievements(): RetroAchievementsClient
    fun channel(): GameCoreChannel
    fun shaderPacks(): com.ambient.tv.games.GameShaderPackStore
    fun shaderChannel(): com.ambient.tv.games.GameShaderPackChannel
    fun library(): com.ambient.tv.games.library.GameLibraryRepository
    fun metadata(): com.ambient.tv.games.metadata.GameMetadataSettings
    fun contentInstaller(): com.ambient.tv.games.GameContentInstaller
    fun packageUpdates(): com.ambient.tv.games.GamePackageUpdates
}

internal fun GameCoreSource.titleRes(): Int = when (this) {
    GameCoreSource.AUTO -> R.string.games_core_source_auto
    GameCoreSource.AMBIENT -> R.string.games_core_source_ambient
    GameCoreSource.BUILDBOT -> R.string.games_core_source_buildbot
    GameCoreSource.OPTIMIZED -> R.string.games_core_source_optimized
    GameCoreSource.OPTIMIZED_A57 -> R.string.games_core_source_optimized_a57
    GameCoreSource.CITRA_ARM64_JIT -> R.string.games_core_source_citra_jit
    GameCoreSource.YABAUSE_ARM64_JIT -> R.string.games_core_source_yabause_jit
    else -> error("Expected a regular core source")
}

/** Removing a file or core always asks first, like save states and shader packs. */
@Composable
private fun GamesRemoveDialog(title: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    com.ambient.tv.ui.common.AppDialog(
        onDismiss = onDismiss,
        title = title,
        captureInitialFocus = false,
        footer = {
            TvActionButton(stringResource(R.string.saved_profiles_delete), onClick = onConfirm)
            TvActionButton(stringResource(R.string.files_cancel), onClick = onDismiss, modifier = Modifier.initialDialogFocus().dialogFooterStart())
        },
        content = null,
    )
}

@Composable
internal fun gamesEntryPoint(): GamesSettingsEntryPoint {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, GamesSettingsEntryPoint::class.java)
    }
}

private fun GamePerformanceProfile.titleRes(): Int = when (this) {
    GamePerformanceProfile.STANDARD -> R.string.game_performance_standard
    GamePerformanceProfile.REDUCED_BACKGROUND -> R.string.game_performance_reduced_background
    GamePerformanceProfile.LOW_OVERHEAD -> R.string.game_performance_low_overhead
}

private fun GamePerformanceProfile.hintRes(): Int = when (this) {
    GamePerformanceProfile.STANDARD -> R.string.game_performance_standard_hint
    GamePerformanceProfile.REDUCED_BACKGROUND -> R.string.game_performance_reduced_background_hint
    GamePerformanceProfile.LOW_OVERHEAD -> R.string.game_performance_low_overhead_hint
}

@Composable
internal fun GamesPlay(includeRumble: Boolean = true) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        com.ambient.tv.ui.common.SettingsPageIntro(stringResource(R.string.games_settings_explanation))
        val settings = GameSettings.state
        val profile = settings.performanceProfile
        SettingsSelect(
            label = stringResource(R.string.game_performance_profile),
            description = stringResource(profile.hintRes()),
            options = GamePerformanceProfile.entries.map { option ->
                SettingsSelectOption(
                    text = stringResource(option.titleRes()),
                    selected = option == profile,
                    onClick = { GameSettings.update { it.withPerformanceProfile(option) } },
                )
            },
        )
        com.ambient.tv.ui.games.GamesGlobalDisplaySettings()
        TvSettingRow(
            title = stringResource(R.string.game_settings_rewind),
            body = stringResource(if (profile.allowsRewind) R.string.game_settings_rewind_hint
                else R.string.game_performance_rewind_suspended),
            checked = settings.rewindForPlayback,
            enabled = profile.allowsRewind,
            onCheckedChange = { on -> GameSettings.update { it.withRewind(on) } },
        )
        TvSettingRow(
            title = stringResource(R.string.game_settings_low_latency_display),
            body = stringResource(R.string.game_settings_low_latency_display_hint),
            checked = settings.lowLatencyDisplay,
            onCheckedChange = { on -> GameSettings.update { it.withLowLatencyDisplay(on) } },
            level = com.ambient.tv.ui.common.SettingsLevel.ADVANCED,
        )
        if (includeRumble) TvSettingRow(
            title = stringResource(R.string.game_settings_rumble),
            body = stringResource(R.string.game_settings_rumble_hint),
            checked = GameSettings.state.rumble,
            onCheckedChange = { on -> GameSettings.update { it.withRumble(on) } },
        )
    }
}

/** RetroAchievements account (token only, in encrypted storage) and play options. */
@Composable
// Keep value-based password masking while the field uses the existing editing API.
@Suppress("DEPRECATION")
internal fun GamesRetroAchievements() {
    val client = gamesEntryPoint().retroAchievements()
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf(client.account) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val settings = GameSettings.state
    Column(Modifier.fillMaxWidth().describesSection(stringResource(R.string.games_ra_hint)), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsSubheader(stringResource(R.string.games_ra))
        com.ambient.tv.ui.common.SettingsSectionIntro(stringResource(R.string.games_ra_hint))
        val signedIn = account
        if (signedIn == null) {
            TvTextField(user, { user = it }, stringResource(R.string.games_ra_user))
            TvTextField(password, { password = it }, stringResource(R.string.games_ra_password),
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            error?.let { com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.ERROR, text = it) }
            SettingsActionRow {
                TvActionButton(
                    text = stringResource(R.string.games_ra_login),
                    loading = busy,
                    enabled = !busy && user.isNotBlank() && password.isNotBlank(),
                    onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            runCatching { client.login(user, password) }
                                .onSuccess { account = it; password = "" }
                                .onFailure { error = it.message }
                            busy = false
                        }
                    },
                )
            }
        } else {
            SettingsNavigationRow(
                title = stringResource(R.string.games_ra_signed_in, signedIn.user),
                summary = stringResource(R.string.games_ra_logout),
                onClick = {
                    client.logout()
                    account = null
                },
            )
            TvSettingRow(
                title = stringResource(R.string.games_ra_enabled),
                body = stringResource(R.string.games_ra_enabled_hint),
                checked = settings.achievements,
                onCheckedChange = { on -> GameSettings.update { it.withAchievements(on) } },
            )
            TvSettingRow(
                title = stringResource(R.string.games_ra_hardcore),
                body = stringResource(R.string.games_ra_hardcore_hint),
                checked = settings.hardcore,
                enabled = settings.achievements,
                onCheckedChange = { on -> GameSettings.update { it.withHardcore(on) } },
            )
        }
    }
}

@Composable
internal fun GamesBios(onOpenFiles: () -> Unit, selectedSystemId: String? = null) {
    val bios = gamesEntryPoint().bios()
    var version by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<com.ambient.tv.games.GameBios?>(null) }
    val systems = remember(version) { GameSystems.alphabetical.filter { it.bios.isNotEmpty() && (selectedSystemId == null || it.id == selectedSystemId) }.map { it to bios.status(it) } }
    removing?.let { file ->
        GamesRemoveDialog(
            title = stringResource(R.string.games_remove_confirm, file.file),
            onDismiss = { removing = null },
            onConfirm = {
                bios.remove(file)
                removing = null
                version++
            },
        )
    }
    Column(Modifier.fillMaxWidth().describesSection(stringResource(R.string.games_bios_hint)), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsSubheader(stringResource(R.string.games_bios))
        com.ambient.tv.ui.common.SettingsSectionIntro(stringResource(R.string.games_bios_hint))
        // Firmware comes from a folder: the file browser's "Take over game data" checks and copies it.
        SettingsNavigationRow(
            title = stringResource(R.string.games_bios_import),
            summary = stringResource(R.string.games_bios_import_hint),
            onClick = onOpenFiles,
        )
        systems.forEach { (system, statuses) ->
            SettingsGroup(title = system.name, collapsible = true) {
                statuses.forEach { status ->
                    val required = when {
                        status.bios.requiredFor == null -> stringResource(R.string.games_bios_optional)
                        status.bios.requiredFor.isEmpty() -> stringResource(R.string.games_bios_required)
                        else -> stringResource(R.string.games_bios_required_for, status.bios.requiredFor.joinToString(", ") { ".$it" })
                    }
                    val missing = status.state == GameBiosState.MISSING
                    SettingsNavigationRow(
                        title = status.bios.file,
                        summary = listOf(
                            status.bios.description,
                            required,
                            stringResource(status.state.titleRes()),
                            stringResource(if (missing) R.string.games_bios_import else R.string.games_bios_remove),
                        ).joinToString(" · "),
                        // A missing file leads to the import; a present one asks before it is removed.
                        onClick = { if (missing) onOpenFiles() else removing = status.bios },
                    )
                }
            }
        }
    }
}

/** Only metadata is checked on opening settings; archive downloads require a click. */
@Composable
internal fun GamesShaderPacks(onOpenFiles: () -> Unit) {
    val entry = gamesEntryPoint()
    val packs = entry.shaderPacks()
    val channel = entry.shaderChannel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    var pendingRemoval by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf<com.ambient.tv.games.GameShaderPackInstallation?>(null) }
    var remote by remember { mutableStateOf<com.ambient.tv.games.GameShaderPackChannel.ReleaseInfo?>(null) }
    var checkFailed by remember { mutableStateOf(false) }
    val packId = "ambient-extras"
    LaunchedEffect(revision) {
        loading = true
        remote = null
        checkFailed = false
        try {
            installed = withContext(Dispatchers.IO) { packs.installation(packId) }
            if (channel.available) remote = channel.checkLatest()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { checkFailed = true }
        finally { loading = false }
    }
    val local = installed
    val offer = remote
    val current = local != null && offer?.revision == local.content
    val canInstall = offer != null && !current &&
        (local == null || offer.version >= local.content.version)
    if (pendingRemoval) GamesRemoveDialog(
        title = stringResource(R.string.games_remove_confirm, local?.content?.title ?: packId),
        onDismiss = { pendingRemoval = false },
        onConfirm = {
            pendingRemoval = false
            loading = true
            status = null
            scope.launch {
                try {
                    if (withContext(Dispatchers.IO) { packs.remove(packId) }) {
                        installed = null
                        revision++
                        try {
                            entry.packageUpdates().check(force = true, includeCores = false)
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { }
                    } else {
                        status = context.getString(R.string.game_error_library)
                        loading = false
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    status = gameOperationError(context, error, R.string.game_error_library)
                    loading = false
                }
            }
        },
    )
    SettingsGroup(
        title = stringResource(R.string.games_shader_packs_title),
        subtitle = stringResource(R.string.games_shader_packs_hint), explains = true,
        collapsible = true,
    ) {
        SettingsActionRow {
            TvActionButton(
                text = stringResource(R.string.games_shader_packs_import),
                enabled = packs.available,
                onClick = onOpenFiles,
            )
        }
        if (!channel.available) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.WARNING, text = stringResource(R.string.games_shader_packs_unavailable))
        if (local != null) {
            SettingsHint(local.content.title)
            SettingsHint(stringResource(R.string.games_shader_packs_local_info,
                local.content.version, local.content.digest.take(12), local.content.presetCount,
                android.text.format.Formatter.formatFileSize(context, local.bytes),
                java.text.DateFormat.getDateInstance().format(java.util.Date(local.installedAt))))
        } else if (!loading) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.games_shader_packs_empty), com.ambient.tv.ui.common.StatusTone.INFO)
        if (offer != null) {
            SettingsHint(stringResource(R.string.games_shader_packs_remote_info, offer.version,
                offer.revision?.digest?.take(12) ?: "–",
                android.text.format.Formatter.formatFileSize(context, offer.bytes)))
            if (current) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.OK, text = stringResource(R.string.games_shader_packs_current))
            else if (offer.revision == null) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.WARNING, text = stringResource(R.string.games_shader_packs_legacy))
            else if (local != null && canInstall) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.INFO, text = stringResource(R.string.games_shader_packs_update_available))
            else if (local != null) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.WARNING, text = stringResource(R.string.games_shader_packs_no_downgrade))
        }
        if (checkFailed) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.ERROR, text = stringResource(if (local != null) R.string.games_shader_packs_check_failed
            else R.string.games_shader_packs_fetch_failed))
        SettingsActionRow {
            TvActionButton(
                text = stringResource(R.string.games_shader_packs_check),
                loading = loading,
                enabled = !loading && channel.available,
                onClick = { loading = true; status = null; revision++ },
            )
        }
        if (!current) SettingsActionRow {
            TvActionButton(
                text = stringResource(if (local == null) R.string.games_shader_packs_download
                    else R.string.games_shader_packs_update),
                enabled = !loading && canInstall,
                onClick = {
                    loading = true
                    status = null
                    scope.launch {
                        try {
                            val pack = channel.installLatest()
                            status = context.getString(R.string.games_shader_packs_installed, pack.title)
                            revision++
                            try {
                                entry.packageUpdates().check(force = true, includeCores = false)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) {
                            status = gameOperationError(context, error, R.string.games_shader_packs_failed)
                            loading = false
                        }
                    }
                },
            )
        }
        if (local != null) SettingsActionRow {
            TvActionButton(
                text = stringResource(R.string.games_shader_packs_remove),
                enabled = !loading,
                onClick = { pendingRemoval = true },
            )
        }
        status?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.INFO) }
    }
}

@Composable
internal fun GamesCores(onlyCoreId: String? = null, system: com.ambient.tv.games.GameSystem? = null) {
    val context = LocalContext.current
    val entry = gamesEntryPoint()
    val cores = entry.cores()
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    /** Downloads in progress: core id → progress (null while the size is unknown). */
    val downloads = remember { mutableStateMapOf<String, Float?>() }
    var failed by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<Pair<GameCore, GameCoreSource>?>(null) }
    var confirmBuildbot by remember { mutableStateOf<GameCore?>(null) }
    /** Core whose builds dialog is open, and the file its games currently start with. */
    var managing by remember { mutableStateOf<GameCore?>(null) }
    var managingActivePath by remember { mutableStateOf<String?>(null) }
    /** "Update all loaded cores": the core being checked, then the result line. */
    var updatingAll by remember { mutableStateOf(false) }
    var updateAllStatus by remember { mutableStateOf<String?>(null) }
    val dateFormat = remember(context) { android.text.format.DateFormat.getMediumDateFormat(context) }

    val packageUpdates = entry.packageUpdates()
    val pendingUpdates by packageUpdates.state.collectAsState()
    /** The update hint follows what was just loaded; the channel index is cached, so no extra traffic. */
    fun recheckUpdates() {
        scope.launch {
            try {
                packageUpdates.check(force = true, includeShaders = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }
    }

    fun updateAll() {
        failed = null
        updatingAll = true
        updateAllStatus = null
        scope.launch {
            try {
                val summary = cores.updateInstalled(
                    onCore = { core, index, total ->
                        downloads.clear()
                        updateAllStatus = context.getString(R.string.games_cores_update_all_progress, index, total, core.name)
                    },
                    onProgress = { core, value -> downloads[core.id] = value },
                )
                updateAllStatus = when {
                    summary.updated == 0 && summary.current == 0 && summary.failed.isEmpty() ->
                        context.getString(R.string.games_cores_update_all_none)
                    summary.failed.isEmpty() ->
                        context.getString(R.string.games_cores_update_all_done, summary.updated, summary.current)
                    else -> context.getString(
                        R.string.games_cores_update_all_failed, summary.updated, summary.current,
                        summary.failed.joinToString("; ") { (name, message) -> "$name: $message" },
                    )
                }
            } catch (cancelled: CancellationException) {
                updateAllStatus = null
                throw cancelled
            } finally {
                downloads.clear()
                updatingAll = false
                version++
                recheckUpdates()
            }
        }
    }

    fun download(core: GameCore, source: GameCoreSource) {
        failed = null
        downloads[core.id] = null
        scope.launch {
            try {
                val resolved = if (source == GameCoreSource.AUTO)
                    cores.resolveAutomaticSource(core, GameSettings.state.coreStrategy, preferInstalled = false)
                else source
                cores.download(core, resolved) { value -> downloads[core.id] = value }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GameCoreBuildbotConsentRequired) {
                confirmBuildbot = core
            } catch (error: Exception) {
                failed = context.getString(R.string.games_core_download_failed, core.name, error.message.orEmpty())
            } finally {
                downloads.remove(core.id)
                version++
                recheckUpdates()
            }
        }
    }
    confirmBuildbot?.let { core ->
        com.ambient.tv.ui.common.AppDialog(
            onDismiss = { confirmBuildbot = null },
            title = stringResource(R.string.game_buildbot_confirm_title),
            hint = stringResource(R.string.game_buildbot_confirm_body, core.name),
            captureInitialFocus = false,
            footer = {
                TvActionButton(stringResource(R.string.game_buildbot_confirm_action), onClick = {
                    confirmBuildbot = null
                    download(core, GameCoreSource.BUILDBOT)
                })
                TvActionButton(stringResource(R.string.back), onClick = { confirmBuildbot = null }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
            },
        )
    }
    removing?.let { (core, removeSource) ->
        GamesRemoveDialog(
            title = stringResource(R.string.games_remove_confirm, core.name),
            onDismiss = { removing = null },
            onConfirm = {
                cores.remove(core, removeSource)
                removing = null
                version++
            },
        )
    }
    /** Brings the listed loaded builds of [core] to the newest signed build; never switches the build. */
    fun updateCore(core: GameCore, sources: List<GameCoreSource>) {
        failed = null
        downloads[core.id] = null
        scope.launch {
            try {
                for (slot in sources) cores.download(core, slot) { value -> downloads[core.id] = value }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed = context.getString(R.string.games_core_download_failed, core.name, error.message.orEmpty())
            } finally {
                downloads.remove(core.id)
                version++
                recheckUpdates()
            }
        }
    }
    managing?.let { core ->
        GamesCoreBuildsDialog(
            core = core,
            version = version,
            activePath = managingActivePath,
            downloading = core.id in downloads || updatingAll,
            onDismiss = { managing = null },
            onLoad = { build -> managing = null; download(core, build) },
            onRollback = { build ->
                if (!cores.rollback(core, build)) failed = context.getString(R.string.games_core_rollback_failed, core.name)
                version++
                recheckUpdates()
            },
            onRemove = { build -> managing = null; removing = core to build },
        )
    }
    Column(Modifier.fillMaxWidth().describesSection(stringResource(R.string.games_cores_hint).takeIf { onlyCoreId == null }), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        // The build is chosen per system (and per game); here it is only displayed and maintained.
        val source = system?.let { GameSettings.state.systemCoreSource(it) } ?: GameCoreSource.AUTO
        if (onlyCoreId == null) {
            SettingsSubheader(stringResource(R.string.games_cores))
            com.ambient.tv.ui.common.SettingsSectionIntro(stringResource(R.string.games_cores_hint))
            val strategy = GameSettings.state.coreStrategy
            SettingsSelect(
                label = stringResource(R.string.games_core_strategy),
                description = stringResource(R.string.games_core_strategy_hint),
                options = GameCoreStrategy.entries.map { option ->
                    SettingsSelectOption(
                        text = stringResource(when (option) {
                            GameCoreStrategy.BALANCED -> R.string.games_core_strategy_balanced
                            GameCoreStrategy.COMPATIBILITY -> R.string.games_core_strategy_compatible
                            GameCoreStrategy.PERFORMANCE -> R.string.games_core_strategy_performance
                            GameCoreStrategy.ACCURACY -> R.string.games_core_strategy_accuracy
                        }),
                        selected = option == strategy,
                        onClick = { GameSettings.update { it.withCoreStrategy(option) } },
                    )
                },
            )
            // Only cores that are already loaded can be updated; without any the button is off.
            // Checked off the main thread: each slot lookup validates the installed binary.
            val anyLoaded by androidx.compose.runtime.produceState(initialValue = false, version) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    GameSystems.cores.any { cores.installedUpdatableSources(it).isNotEmpty() }
                }
            }
            SettingsActionRow {
                TvActionButton(
                    text = stringResource(R.string.games_cores_update_all),
                    loading = updatingAll,
                    enabled = anyLoaded && !updatingAll && downloads.isEmpty() && cores.abi != null,
                    onClick = { updateAll() },
                )
            }
            SettingsHint(updateAllStatus ?: stringResource(
                if (anyLoaded || updatingAll) R.string.games_cores_update_all_hint else R.string.games_cores_update_all_none,
            ))
            if (pendingUpdates.cores > 0 && !updatingAll)
                com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.INFO, text = stringResource(R.string.games_updates_cores, pendingUpdates.cores))
        }
        failed?.let { com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.ERROR, text = it) }
        // Every value below inspects installed core slots on disk (slot recovery, ELF checks,
        // metadata). On a list of ~60 cores that blocked the main thread for seconds (ANR on the
        // Shield), worst in the sort, whose comparator repeated the lookup per comparison.
        // Read once per change off the main thread; the previous result stays visible meanwhile.
        val coreRows by androidx.compose.runtime.produceState<GameCoreRows?>(null, version, source, onlyCoreId) {
            value = withContext(Dispatchers.IO) { readGameCoreRows(cores, source, onlyCoreId) }
        }
        // As before, the order is fixed per scope (not re-sorted after an install) so focus stays put.
        val rows = coreRows?.takeIf { it.source == source && it.onlyCoreId == onlyCoreId }
        val ordered = remember(source, onlyCoreId, rows != null) { rows?.ordered }
        if (rows == null) SettingsHint(stringResource(R.string.games_cores_loading))
        if (rows != null) ordered.orEmpty().forEach { core ->
            val row = rows.byId[core.id] ?: return@forEach
            key(core.id) {
                val systems = GameSystems.alphabetical.filter { system -> system.cores.any { it.id == core.id } }.joinToString(", ") { it.name }
                // The build a game of this scope starts with; null when none of the fitting builds is loaded.
                val activeSource = row.activeSource
                val info = row.info
                val loadedBuilds = row.loadedBuilds
                val signedSlots = row.signedSlots
                val buildbotLoaded = row.buildbotLoaded
                /** Per loaded signed build: newer build offered (true), current (false), unknown (null). Null map: checking. */
                val updateState by androidx.compose.runtime.produceState<Map<GameCoreSource, Boolean?>?>(null, version, core.id, signedSlots) {
                    // updateAvailable also reads the installed slot's metadata: keep it off Main.
                    value = withContext(Dispatchers.IO) { signedSlots.associateWith { slot ->
                        try {
                            cores.updateAvailable(core, slot)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    } }
                }
                val pending = updateState.orEmpty().filterValues { it == true }.keys.toList()
                val progress = downloads[core.id]
                val downloading = core.id in downloads
                SettingsGroup(
                    title = core.name,
                    subtitle = when {
                        downloading -> progress?.let { stringResource(R.string.game_progress, (it * 100).roundToInt()) }
                            ?: stringResource(R.string.game_core_loading, core.name)
                        info == null && loadedBuilds > 0 -> stringResource(R.string.games_core_wrong_source)
                        info == null -> stringResource(R.string.games_core_missing)
                        info.origin == GameCoreManager.SOURCE_UNKNOWN -> stringResource(R.string.games_core_from_unknown)
                        info.origin == GameCoreManager.SOURCE_BUILDBOT ->
                            stringResource(R.string.games_core_from_buildbot, dateFormat.format(java.util.Date(info.installedAt)))
                        info.origin.startsWith(GameCoreManager.SOURCE_EXPERIMENT_PREFIX) -> stringResource(
                            R.string.games_core_from_experiment,
                            info.origin.removePrefix(GameCoreManager.SOURCE_EXPERIMENT_PREFIX),
                            dateFormat.format(java.util.Date(info.installedAt)),
                        )
                        info.origin.startsWith(GameCoreManager.SOURCE_AMBIENT_PREFIX) -> stringResource(
                            R.string.games_core_from_ambient,
                            info.origin.removePrefix(GameCoreManager.SOURCE_AMBIENT_PREFIX),
                            dateFormat.format(java.util.Date(info.installedAt)),
                        )
                        else -> stringResource(R.string.games_core_from_file, info.origin, dateFormat.format(java.util.Date(info.installedAt)))
                    },
                    collapsible = onlyCoreId == null,
                ) {
                    SettingsHint(stringResource(R.string.games_core_summary, systems, core.license))
                    if (activeSource != null) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.INFO, text = stringResource(R.string.games_core_status_active,
                        coreBuildLabel(activeSource)))
                    val status = when {
                        signedSlots.isEmpty() && buildbotLoaded -> R.string.games_core_status_unversioned
                        signedSlots.isEmpty() -> null
                        updateState == null -> R.string.games_core_status_checking
                        pending.isNotEmpty() -> null
                        updateState.orEmpty().values.any { it == null } -> R.string.games_core_status_unknown
                        else -> R.string.games_core_status_current
                    }
                    if (pending.isNotEmpty()) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.INFO, text = stringResource(R.string.games_core_status_update,
                        pending.map { coreBuildLabel(it) }.joinToString(", ")))
                    else status?.let { com.ambient.tv.ui.common.StatusLine(stringResource(it), com.ambient.tv.ui.common.StatusTone.INFO) }
                    val abiFits = cores.abi?.let { core.supportedAbis.isEmpty() || it in core.supportedAbis } == true
                    if (activeSource == null) SettingsActionRow {
                        TvActionButton(
                            text = stringResource(R.string.game_core_load),
                            loading = downloading,
                            enabled = !downloading && !updatingAll && abiFits &&
                                (source == GameCoreSource.AUTO || source == GameCoreSource.BUILDBOT || entry.channel().available),
                            onClick = { download(core, source) },
                        )
                    } else if (pending.isNotEmpty() || downloading) SettingsActionRow {
                        TvActionButton(
                            text = stringResource(R.string.games_core_update_now),
                            loading = downloading,
                            enabled = !downloading && !updatingAll && abiFits,
                            onClick = { updateCore(core, pending) },
                        )
                    }
                    SettingsNavigationRow(
                        title = stringResource(R.string.games_core_manage_builds),
                        summary = stringResource(R.string.games_core_builds_loaded, loadedBuilds),
                        enabled = !downloading && !updatingAll && cores.abi != null,
                        onClick = {
                            managingActivePath = activeSource?.let { cores.file(core, it).path }
                            managing = core
                        },
                    )
                    if (info != null) GameCoreOptionsSettings(core, row.declaredOptions)
                }
            }
        }
    }
}

/** Disk state of one core row in [GamesCores], read off the main thread. */
internal data class GameCoreRow(
    val activeSource: GameCoreSource?,
    val info: com.ambient.tv.games.GameCoreInfo?,
    val loadedBuilds: Int,
    val signedSlots: List<GameCoreSource>,
    val buildbotLoaded: Boolean,
    val declaredOptions: List<Pair<String, String>>,
    /** Sort key: no usable build for the chosen scope; such cores go last. */
    val missing: Boolean,
)

internal data class GameCoreRows(
    val source: GameCoreSource,
    val onlyCoreId: String?,
    val ordered: List<GameCore>,
    val byId: Map<String, GameCoreRow>,
)

/** Cores with a usable build first, then by name; the key is computed once per core, not per comparison. */
internal fun orderGameCores(cores: List<GameCore>, missing: (GameCore) -> Boolean): List<GameCore> {
    val keys = cores.associate { it.id to missing(it) }
    return cores.sortedWith(compareBy<GameCore>({ keys.getValue(it.id) }, { it.name.lowercase() }))
}

/** Blocking disk reads: call from Dispatchers.IO. */
internal fun readGameCoreRows(cores: GameCoreManager, source: GameCoreSource, onlyCoreId: String?): GameCoreRows {
    val list = GameSystems.cores.filter { onlyCoreId == null || it.id == onlyCoreId }
    val byId = list.associate { core ->
        val activeSource = cores.installedPreferredSource(core, source)
        val info = activeSource?.let { cores.info(core, it) }
        val updatable = cores.installedUpdatableSources(core)
        core.id to GameCoreRow(
            activeSource = activeSource,
            info = info,
            loadedBuilds = coreBuilds(cores, core).count { cores.info(core, it) != null },
            signedSlots = updatable.filter { it != GameCoreSource.BUILDBOT },
            buildbotLoaded = GameCoreSource.BUILDBOT in updatable,
            declaredOptions = if (info != null) cores.declaredOptions(core) else emptyList(),
            missing = (if (activeSource != null) info else cores.info(core, source)) == null,
        )
    }
    return GameCoreRows(source, onlyCoreId, orderGameCores(list) { byId.getValue(it.id).missing }, byId)
}

/** Every build of [core] the builds dialog lists: the offered ones, then other loaded ones (archived, imported). */
private fun coreBuilds(cores: GameCoreManager, core: GameCore): List<GameCoreSource> {
    val abi = cores.abi ?: return emptyList()
    val offered = (GameCoreSource.publicVariants + GameCoreSource.BUILDBOT).filter { it.supportsCore(core, abi) }
    val offeredPaths = offered.filter { cores.info(core, it) != null }.map { cores.file(core, it).path }.toSet()
    val extra = (GameCoreSource.storageSources.filter { it !in GameCoreSource.regular } + GameCoreSource.AUTO)
        .filter { cores.info(core, it) != null && cores.file(core, it).path !in offeredPaths }
        .distinctBy { cores.file(core, it).path }
    return offered + extra
}

@Composable
private fun coreBuildLabel(build: GameCoreSource): String = when {
    build == GameCoreSource.AUTO -> stringResource(R.string.games_core_local_import_slot)
    build in GameCoreSource.regular -> stringResource(build.titleRes())
    else -> stringResource(R.string.games_core_archived_variant, build.experimentalProfile.orEmpty())
}

/** All builds of one core with their state; a selected build offers load/update, restore and remove. */
@Composable
internal fun GamesCoreBuildsDialog(
    core: GameCore,
    version: Int,
    activePath: String?,
    downloading: Boolean,
    onDismiss: () -> Unit,
    onLoad: (GameCoreSource) -> Unit,
    onRollback: (GameCoreSource) -> Unit,
    onRemove: (GameCoreSource) -> Unit,
) {
    val context = LocalContext.current
    val entry = gamesEntryPoint()
    val cores = entry.cores()
    var selected by remember(core.id) { mutableStateOf<GameCoreSource?>(null) }
    val builds = remember(version, core.id) { coreBuilds(cores, core) }
    val loaded = remember(version, core.id) { builds.filter { cores.info(core, it) != null }.toSet() }
    /** Loaded signed builds: newer build offered (true), current (false), unknown (null). */
    val updates by androidx.compose.runtime.produceState<Map<GameCoreSource, Boolean?>>(emptyMap(), version, core.id) {
        value = withContext(Dispatchers.IO) { loaded.filter { it in GameCoreSource.publicVariants }.associateWith { build ->
            try {
                cores.updateAvailable(core, build)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } }
    }
    @Composable
    fun state(build: GameCoreSource): String = when {
        build !in loaded -> stringResource(R.string.games_core_missing)
        build == GameCoreSource.BUILDBOT -> stringResource(R.string.games_core_status_unversioned)
        build !in GameCoreSource.publicVariants -> stringResource(R.string.games_core_build_loaded)
        build !in updates -> stringResource(R.string.games_core_status_checking)
        updates[build] == true -> stringResource(R.string.games_core_build_update)
        updates[build] == false -> stringResource(R.string.games_core_status_current)
        else -> stringResource(R.string.games_core_status_unknown)
    }
    fun buildTone(build: GameCoreSource): com.ambient.tv.ui.common.StatusTone = when {
        build !in loaded -> com.ambient.tv.ui.common.StatusTone.INFO
        updates[build] == true -> com.ambient.tv.ui.common.StatusTone.WARNING
        updates[build] == false -> com.ambient.tv.ui.common.StatusTone.OK
        build in GameCoreSource.publicVariants && build in updates -> com.ambient.tv.ui.common.StatusTone.WARNING
        else -> com.ambient.tv.ui.common.StatusTone.INFO
    }
    val current = selected
    com.ambient.tv.ui.common.AppDialog(
        title = if (current == null) core.name else core.name + " · " + coreBuildLabel(current),
        onDismiss = { if (selected != null) selected = null else onDismiss() },
        // A list of builds with its explanation below: room for more than one and a half rows.
        maxHeightFraction = com.ambient.tv.ui.common.StepDialogHeightFraction,
        footer = {
            TvActionButton(stringResource(R.string.back), onClick = { if (selected != null) selected = null else onDismiss() }, modifier = Modifier.dialogFooterStart())
        },
    ) {
        if (current == null) {
            // TV: the explanation shows with the focused build; phones keep it once on top.
            val hosted = com.ambient.tv.ui.common.settingDescriptionHosted()
            val buildsHint = stringResource(R.string.games_core_builds_hint).takeIf { hosted }
            if (!hosted) SettingsHint(stringResource(R.string.games_core_builds_hint))
            builds.forEach { build ->
                val size = if (build in loaded)
                    android.text.format.Formatter.formatShortFileSize(context, cores.file(core, build).length()) else null
                // State as a coloured mark beside the name (current, update, loaded, missing), details below.
                val tone = buildTone(build)
                com.ambient.tv.ui.common.RightPanelChoice(
                    text = coreBuildLabel(build),
                    subtitle = listOfNotNull(
                        stringResource(R.string.games_core_build_in_use).takeIf { build in loaded && cores.file(core, build).path == activePath },
                        state(build),
                        size,
                    ).joinToString(" · "),
                    selected = false,
                    enabled = !downloading,
                    description = buildsHint,
                    leading = {
                        androidx.compose.foundation.layout.Box(Modifier.size(10.dp).background(
                            com.ambient.tv.ui.common.AppStatusColors.of(tone), androidx.compose.foundation.shape.CircleShape))
                    },
                    onClick = { selected = build },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            // The build's state as a status line: update, current, missing or unknown.
            com.ambient.tv.ui.common.StatusLine(state(current), buildTone(current))
            val signedOffered = current in GameCoreSource.publicVariants
            val canFetch = current == GameCoreSource.BUILDBOT || (signedOffered && entry.channel().available)
            val canRollback = remember(version, current) { cores.canRollback(core, current) }
            // The actions of the chosen build side by side (TV) or stacked (phone), the main one first.
            val actions: @Composable (Modifier) -> Unit = { itemModifier ->
                when {
                    current !in loaded && canFetch -> TvActionButton(stringResource(R.string.game_core_load),
                        onClick = { selected = null; onLoad(current) }, enabled = !downloading, prominent = true, modifier = itemModifier)
                    current == GameCoreSource.BUILDBOT || (signedOffered && updates[current] == true) -> TvActionButton(
                        stringResource(if (current == GameCoreSource.BUILDBOT) R.string.games_core_update else R.string.games_core_update_now),
                        onClick = { selected = null; onLoad(current) }, enabled = !downloading, prominent = true, modifier = itemModifier)
                }
                if (canRollback) TvActionButton(stringResource(R.string.games_core_rollback),
                    onClick = { selected = null; onRollback(current) }, enabled = !downloading, modifier = itemModifier)
                if (current in loaded) TvActionButton(stringResource(R.string.game_core_remove),
                    onClick = { selected = null; onRemove(current) }, enabled = !downloading, modifier = itemModifier)
            }
            if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
                androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { actions(Modifier.fillMaxWidth()) }
            } else {
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions(Modifier) }
            }
        }
    }
}

/**
 * The options a core declared the last time it ran, for all its games. Each option opens the shared
 * select; games with their own values (set in the game's panel) keep them.
 */
@Composable
private fun GameCoreOptionsSettings(core: GameCore, declared: List<Pair<String, String>>) {
    val settings = GameSettings.state
    if (declared.isEmpty()) {
        com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.INFO, text = stringResource(R.string.games_core_options_unknown))
        return
    }
    val stored = settings.coreOptions(core)
    // Renderer keys follow the game's graphics choice at every start, so they are not offered here.
    val rendererKeys = core.vulkanOptions.keys + core.glOptions.keys
    val options = declared.filter { (key, _) -> key !in rendererKeys }
        .mapNotNull { (key, description) -> GameCoreOption.parse(key, description, stored[key], core.defaultOptions[key]) }.filter { it.visible }
    SettingsHint(stringResource(R.string.games_core_options_hint))
    options.groupBy { it.category }.forEach { (category, items) ->
        val rows: @Composable () -> Unit = {
            items.forEach { option ->
                val own = option.key in stored
                SettingsSelect(
                    label = option.title,
                    description = listOfNotNull(
                        stringResource(R.string.games_core_option_default, option.label).takeIf { !own },
                        option.info.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { null },
                    options = option.values.map { value ->
                        SettingsSelectOption(
                            text = value.label,
                            selected = value.value == option.value,
                            onClick = {
                                GameSettings.update {
                                    it.withCoreOption(core, option.key, value.value.takeIf { chosen -> chosen != option.default })
                                }
                            },
                        )
                    },
                )
            }
        }
        if (category != null) SettingsGroup(title = category.title, subtitle = category.info.ifBlank { null }, collapsible = true) { rows() }
        else rows()
    }
    if (stored.isNotEmpty()) SettingsNavigationRow(
        title = stringResource(R.string.game_core_options_reset),
        summary = stringResource(R.string.game_core_options_reset_hint),
        onClick = { GameSettings.update { it.withoutCoreOptions(core) } },
    )
}

/** Further files cores read from the system folder (copied from a folder in the file browser). */
@Composable
internal fun GamesSystemFiles() {
    val context = LocalContext.current
    val importer = gamesEntryPoint().data()
    var version by remember { mutableIntStateOf(0) }
    var removing by remember { mutableStateOf<com.ambient.tv.games.GameSystemFile?>(null) }
    val files = remember(version) { importer.systemFiles() }
    removing?.let { file ->
        GamesRemoveDialog(
            title = stringResource(R.string.games_remove_confirm, file.path),
            onDismiss = { removing = null },
            onConfirm = {
                importer.removeSystemFile(file)
                removing = null
                version++
            },
        )
    }
    Column(Modifier.fillMaxWidth().describesSection(stringResource(R.string.games_system_files_hint)), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsSubheader(stringResource(R.string.games_system_files))
        com.ambient.tv.ui.common.SettingsSectionIntro(stringResource(R.string.games_system_files_hint))
        if (files.isEmpty()) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.games_system_files_none), com.ambient.tv.ui.common.StatusTone.INFO)
        else SettingsGroup(
            title = stringResource(R.string.games_system_files_count, files.size),
            subtitle = android.text.format.Formatter.formatShortFileSize(context, files.sumOf { it.size }),
            collapsible = true,
        ) {
            files.forEach { file ->
                SettingsNavigationRow(
                    title = file.path,
                    summary = stringResource(R.string.games_system_file_remove, android.text.format.Formatter.formatShortFileSize(context, file.size)),
                    onClick = { removing = file },
                )
            }
        }
    }
}

@Composable
internal fun GamesCache() {
    val context = LocalContext.current
    val roms = gamesEntryPoint().roms()
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var bytes by remember { mutableStateOf<Long?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(version) {
        try { bytes = withContext(Dispatchers.IO) { roms.cacheBytes() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { bytes = null; error = true }
    }
    if (confirm) GamesRemoveDialog(
        title = stringResource(R.string.games_cache_clear),
        onDismiss = { confirm = false },
        onConfirm = {
            confirm = false
            clearing = true
            error = false
            scope.launch {
                try {
                    bytes = withContext(Dispatchers.IO) {
                        roms.clearCache()
                        roms.cacheBytes()
                    }
                    error = (bytes ?: 0L) > 0L
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = true }
                finally { clearing = false; version++ }
            }
        },
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsSubheader(stringResource(R.string.games_cache))
        val current = bytes
        SettingsHint(if (current == null) stringResource(R.string.player_loading)
            else stringResource(R.string.games_cache_hint, android.text.format.Formatter.formatShortFileSize(context, current)))
        if (error) com.ambient.tv.ui.common.StatusLine(tone = com.ambient.tv.ui.common.StatusTone.ERROR, text = stringResource(R.string.game_error_library))
        if ((current ?: 0L) > 0L) SettingsActionRow {
            TvActionButton(stringResource(R.string.games_cache_clear), enabled = !clearing, loading = clearing,
                onClick = { confirm = true })
        }
    }
}
