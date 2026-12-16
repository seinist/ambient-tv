package com.ambient.tv.ui.games

import com.ambient.tv.games.GameSettingsState
import com.ambient.tv.games.GameSystem
import com.ambient.tv.games.GameShader
import com.ambient.tv.games.GameShaderPackMigration
import com.ambient.tv.games.RetroShaderConfig as ShaderConfig

/** A verified source (or a known missing source) is valid only for its exact selection. */
internal data class GameShaderPackResolution(
    val selection: String?,
    val config: ShaderConfig.Custom?,
    val manifestDigest: String? = null,
) {
    fun matches(request: String?): Boolean = selection == request
    fun configFor(request: String?): ShaderConfig.Custom? = config.takeIf { matches(request) }
}

/** Identity matters: a later click on the same preset supersedes the previous IO request. */
internal class GameShaderPackChoice(
    val selection: String,
    val forGame: Boolean,
    val previousSettings: GameSettingsState,
) {
    /** Unrelated preferences can change during verification. Only a newer
     * picture selection/scope (or an edit of the targeted shader key) wins.
     * GameSettings is owned by the main dispatcher, so validation and update
     * are serialized with other UI/settings writes. */
    fun stillApplies(current: GameSettingsState, system: GameSystem, gameKey: String): Boolean {
        val targetKey = if (forGame) "shader.game.$gameKey" else "shader.${system.id}"
        return current.gamePictureScope(gameKey) == forGame &&
            current.values[targetKey] == previousSettings.values[targetKey] &&
            current.packShader(system, gameKey) == previousSettings.packShader(system, gameKey) &&
            current.shader(system, gameKey) == previousSettings.shader(system, gameKey) &&
            current.shaderStrength(system, gameKey) == previousSettings.shaderStrength(system, gameKey) &&
            current.effect(system, gameKey) == previousSettings.effect(system, gameKey)
    }
}


/** Keep the stored effect for a later return to built-in filters, but do not
 * let an unapplied effect block a native-only pack. Migrated GLES chains
 * retain the effect behavior of their original built-in selection. */
internal object GameShaderPackPicturePolicy {
    fun effectiveEffect(selection: String?, stored: GameShader?, hdrInput: Boolean = false): GameShader? =
        stored.takeIf { !hdrInput && (selection == null || GameShaderPackMigration.legacyKey(selection) != null) }

    fun fallbackShader(selection: String?, builtIn: GameShader): GameShader =
        if (selection == null) builtIn else GameShader.PIXEL

    /** A sampled-only software source may need its own identity normalization
     * pass for history/feedback. Do not start a presenter with a transient
     * empty normalizer path while that independent IO request is in flight.
     * A completed failure is not pending: borrowed-source graphs can still run.
     */
    fun pending(
        selectionPending: Boolean,
        nativeRequested: Boolean,
        preparationDone: Boolean,
        normalizerRequested: Boolean = false,
        normalizerPreparationDone: Boolean = false,
    ): Boolean = selectionPending || (nativeRequested &&
        (!preparationDone || (normalizerRequested && !normalizerPreparationDone)))

    /** Always allow stopping a diagnostic, including while its replacement
     * shader is being loaded. Starting must wait for complete preparation.
     */
    fun diagnosticChangeReady(requested: Boolean, pending: Boolean): Boolean =
        !requested || !pending
}
