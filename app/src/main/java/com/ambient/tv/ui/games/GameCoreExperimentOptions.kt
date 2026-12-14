package com.ambient.tv.ui.games

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.ambient.tv.ui.common.dialogFooterStart
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.games.GameCore
import com.ambient.tv.games.GameCoreExperiment
import com.ambient.tv.games.GameCoreSource
import com.ambient.tv.games.GameRomPreparer
import com.ambient.tv.games.GameSettings
import com.ambient.tv.games.GameSystem
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.settings.gamesEntryPoint
import com.ambient.tv.ui.settings.titleRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val GameCoreSource.experimentTitle: Int get() = when (this) {
    GameCoreSource.OPTIMIZED -> R.string.games_core_source_optimized
    GameCoreSource.OPTIMIZED_A57 -> R.string.games_core_source_optimized_a57
    GameCoreSource.CITRA_ARM64_JIT -> R.string.games_core_source_citra_jit
    GameCoreSource.YABAUSE_ARM64_JIT -> R.string.games_core_source_yabause_jit
    GameCoreSource.HOTPATHS -> R.string.games_core_test_hotpaths
    GameCoreSource.O3 -> R.string.games_core_test_o3
    GameCoreSource.THINLTO -> R.string.games_core_test_thinlto
    GameCoreSource.O3_THINLTO -> R.string.games_core_test_o3_thinlto
    GameCoreSource.TUNE_A57 -> R.string.games_core_test_a57
    GameCoreSource.PICODRIVE_SH2 -> R.string.games_core_test_sh2
    GameCoreSource.SNES_THREADED -> R.string.games_core_test_threaded
    else -> error("Expected a test build")
}

private enum class BuildAvailability { CHECKING, INSTALLED, DOWNLOADABLE, UNKNOWN, UNAVAILABLE }

/** The library and RomM share the same selection and never fetch metadata just to render details. */
@Composable
internal fun GameCoreSelectionOptions(game: LibraryGame, onPlay: (LibraryGame, GameCoreExperiment) -> Unit) {
    val system = GameSystems.byId(game.systemId) ?: return
    val gameKey = GameRomPreparer.sha1(game.fileId)
    val settings = GameSettings.state
    CoreSelector(
        system = system,
        gameScope = true,
        currentCore = settings.gameCore(system, gameKey),
        currentSource = settings.gameCoreSource(system, gameKey),
        inherited = settings.ownGameCore(system, gameKey) == null && settings.ownGameCoreSource(gameKey) == null,
        onInherit = { GameSettings.update { it.withGameCoreSelection(system, gameKey, null, null) } },
        onAutomatic = { GameSettings.update { it.withGameCoreSelection(system, gameKey, null, GameCoreSource.AUTO) } },
        onGame = { core, source -> GameSettings.update { it.withGameCoreSelection(system, gameKey, core, source) } },
        onSystem = { core, source -> GameSettings.update {
            it.withSystemCoreSelection(system, core, source).withGameCoreSelection(system, gameKey, null, null)
        } },
        onOnce = { core, source -> onPlay(game, GameCoreExperiment(core.id, source)) },
    )
}

@Composable
internal fun SystemCoreSelectionOptions(system: GameSystem) {
    val settings = GameSettings.state
    CoreSelector(
        system = system,
        gameScope = false,
        currentCore = settings.systemCore(system),
        currentSource = settings.systemCoreSource(system),
        inherited = settings.ownSystemCore(system) == null && settings.ownSystemCoreSource(system) == null,
        onInherit = { GameSettings.update { it.withSystemCoreSelection(system, null, null) } },
        onAutomatic = { GameSettings.update { it.withSystemCoreSelection(system, null, GameCoreSource.AUTO) } },
        onGame = null,
        onSystem = { core, source -> GameSettings.update { it.withSystemCoreSelection(system, core, source) } },
        onOnce = null,
    )
}

@Composable
private fun CoreSelector(
    system: GameSystem,
    gameScope: Boolean,
    currentCore: GameCore,
    currentSource: GameCoreSource,
    inherited: Boolean,
    onInherit: () -> Unit,
    onAutomatic: () -> Unit,
    onGame: ((GameCore, GameCoreSource) -> Unit)?,
    onSystem: (GameCore, GameCoreSource) -> Unit,
    onOnce: ((GameCore, GameCoreSource) -> Unit)?,
) {
    var open by remember(system.id) { mutableStateOf(false) }
    var selectedCore by remember(system.id) { mutableStateOf<GameCore?>(null) }
    var selectedSource by remember(system.id) { mutableStateOf<GameCoreSource?>(null) }
    val sourceLabel = stringResource(currentSource.titleRes())
    val summary = if (currentSource == GameCoreSource.AUTO) sourceLabel + " · " + currentCore.name
        else currentCore.name + " · " + sourceLabel
    SettingsNavigationRow(
        title = stringResource(R.string.games_core_selector),
        // Systems only inherit the automatic choice now; for them inheriting reads as "Automatic".
        summary = if (inherited && gameScope) stringResource(R.string.games_core_source_inherit, summary) else summary,
        onClick = {
            selectedCore = null
            selectedSource = null
            open = true
        },
    )
    if (!open) return

    val entry = gamesEntryPoint()
    val abi = entry.cores().abi
    val core = selectedCore
    val source = selectedSource
    fun back() {
        when {
            selectedSource != null -> selectedSource = null
            selectedCore != null -> selectedCore = null
            else -> open = false
        }
    }
    fun close() { open = false; selectedCore = null; selectedSource = null }
    AppDialog(
        title = when {
            core == null -> stringResource(R.string.games_core_selector)
            source == null -> core.name
            else -> core.name + " · " + stringResource(source.titleRes())
        },
        onDismiss = ::back,
        footer = { TvActionButton(stringResource(R.string.back), onClick = ::back, modifier = Modifier.dialogFooterStart()) },
    ) {
        when {
            core == null -> {
                if (gameScope) SettingsNavigationRow(
                    title = stringResource(R.string.game_info_core_system_default),
                    summary = if (inherited) stringResource(R.string.games_core_selected) else null,
                    onClick = { onInherit(); close() },
                )
                SettingsNavigationRow(
                    title = stringResource(R.string.games_core_source_auto),
                    summary = listOfNotNull(
                        // A system without own choice plays automatically.
                        stringResource(R.string.games_core_selected).takeIf { !gameScope && inherited },
                        stringResource(R.string.games_core_source_auto_hint),
                    ).joinToString(" · "),
                    onClick = { onAutomatic(); close() },
                )
                SettingsHint(system.name)
                system.cores.forEach { candidate ->
                    SettingsNavigationRow(
                        title = candidate.name,
                        summary = listOfNotNull(
                            stringResource(R.string.games_core_selected).takeIf { candidate.id == currentCore.id },
                            stringResource(R.string.game_info_core_needs_bios).takeIf { candidate.needsBios },
                            candidate.license.takeIf { !candidate.freeLicense },
                        ).joinToString(" · ").takeIf { it.isNotBlank() },
                        enabled = abi != null && GameCoreSource.AUTO.supportsCore(candidate, abi),
                        onClick = { selectedCore = candidate },
                    )
                }
            }
            source == null && abi != null -> {
                val variants = GameCoreSource.regular.filter { it.supportsCore(core, abi) }
                val status by produceState<Map<GameCoreSource, BuildAvailability>>(emptyMap(), core.id, abi) {
                    for (variant in variants) {
                        val availability = try {
                            when {
                                variant == GameCoreSource.AUTO -> BuildAvailability.DOWNLOADABLE
                                withContext(Dispatchers.IO) { entry.cores().installed(core, variant) != null } -> BuildAvailability.INSTALLED
                                variant == GameCoreSource.BUILDBOT -> BuildAvailability.UNKNOWN
                                !entry.channel().available -> BuildAvailability.UNAVAILABLE
                                entry.channel().build(core, abi, variant) != null -> BuildAvailability.DOWNLOADABLE
                                else -> BuildAvailability.UNAVAILABLE
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            BuildAvailability.UNKNOWN
                        }
                        value = value + (variant to availability)
                    }
                }
                variants.forEach { variant ->
                    if (variant == GameCoreSource.AMBIENT)
                        SettingsHint(stringResource(R.string.games_core_public_profiles))
                    if (variant == GameCoreSource.BUILDBOT)
                        SettingsHint(stringResource(R.string.games_core_external_source))
                    val availability = status[variant] ?: BuildAvailability.CHECKING
                    // A known missing preferred build may use a lower signed
                    // variant. An unknown/error result is never treated as absence.
                    val fallback = if (availability == BuildAvailability.UNAVAILABLE && variant in GameCoreSource.publicExperiments)
                        variant.preferredSources(core, abi).drop(1)
                            .takeWhile { status[it] != BuildAvailability.UNKNOWN && status[it] != null }
                            .firstOrNull { status[it] == BuildAvailability.INSTALLED || status[it] == BuildAvailability.DOWNLOADABLE }
                        else null
                    val availabilityLabel = when (availability) {
                        BuildAvailability.CHECKING -> R.string.player_loading
                        BuildAvailability.INSTALLED -> R.string.games_settings_ready
                        BuildAvailability.DOWNLOADABLE -> R.string.games_core_available
                        BuildAvailability.UNKNOWN -> R.string.games_core_availability_unknown
                        BuildAvailability.UNAVAILABLE -> R.string.games_core_variant_unavailable
                    }
                    val details = when {
                        variant == GameCoreSource.AUTO -> stringResource(R.string.games_core_source_auto_hint)
                        fallback != null -> stringResource(R.string.games_core_profile_fallback, stringResource(fallback.titleRes()))
                        else -> stringResource(availabilityLabel)
                    }
                    SettingsNavigationRow(
                        title = stringResource(variant.titleRes()),
                        summary = listOfNotNull(
                            stringResource(R.string.games_core_selected).takeIf { core.id == currentCore.id && variant == currentSource },
                            details,
                        ).joinToString(" · "),
                        enabled = (availability != BuildAvailability.UNAVAILABLE || fallback != null) &&
                            availability != BuildAvailability.CHECKING,
                        onClick = {
                            if (gameScope) selectedSource = variant
                            else { onSystem(core, variant); close() }
                        },
                    )
                }
            }
            source != null -> {
                SettingsHint(stringResource(R.string.games_core_selection_save_hint))
                onOnce?.let { play ->
                    SettingsNavigationRow(
                        title = stringResource(R.string.games_core_play_once),
                        onClick = { close(); play(core, source) },
                    )
                }
                onGame?.let { save ->
                    SettingsNavigationRow(
                        title = stringResource(R.string.games_core_apply_game),
                        onClick = { save(core, source); close() },
                    )
                }
                SettingsNavigationRow(
                    title = stringResource(R.string.games_core_apply_system),
                    onClick = { onSystem(core, source); close() },
                )
            }
        }
    }
}
