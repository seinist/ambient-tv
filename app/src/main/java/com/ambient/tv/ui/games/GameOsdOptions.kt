package com.ambient.tv.ui.games

import com.ambient.tv.games.GameStateEntry
import com.ambient.tv.games.GameStateKind
import com.ambient.tv.games.GameStateStore
import com.ambient.tv.ui.player.OsdButton
import com.ambient.tv.ui.player.OsdPlayer

/**
 * One in-memory snapshot governs the toolbar, its settings, state cards and execution guards.
 * Unsupported actions are omitted except transport speed controls, which remain disabled.
 * Rendering this policy performs no file access; only the core validates the state format.
 */
internal data class GameOsdAvailability(
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val recoveryRequired: Boolean = false,
    val stateAvailable: Boolean = false,
    val frameExact: Boolean = false,
    val hardcore: Boolean = false,
    val netplay: Boolean = false,
    val supportsCheats: Boolean = false,
    val supportsNetplay: Boolean = false,
    val supportsCoreOptions: Boolean = true,
    val directContent: Boolean = false,
    val achievements: Boolean = false,
    val discCount: Int = 0,
    val states: List<GameStateEntry> = emptyList(),
    val coreId: String = "",
    /** Includes the user's setting, the actual native buffer and core/session restrictions. */
    val rewindAvailable: Boolean = false,
    val rewindShownFrames: Long = 0L,
    val rewindHistoryFrames: Long = 0L,
    val previewPending: Boolean = false,
) {
    private val interactive get() = loaded && !busy

    // Saving does not restore or alter the running timeline; hardcore only prohibits loading.
    val save get() = interactive && !previewPending && stateAvailable && !recoveryRequired
    val load get() = interactive && !previewPending && stateAvailable && !hardcore && !netplay
    /** Existing files can still be renamed/deleted when the current core cannot load them. */
    val manageStates get() = !busy && !previewPending && states.isNotEmpty()
    val reset get() = interactive && !previewPending && !netplay
    val accelerate get() = loaded && !busy && !netplay && !recoveryRequired
    val fastForward get() = rewind && rewindHistoryFrames > 0L && rewindShownFrames > 0L
    val seekBack get() = rewind && rewindShownFrames < rewindHistoryFrames
    val coreOptions get() = interactive && !previewPending && supportsCoreOptions && !netplay && !recoveryRequired
    val cheats get() = interactive && !previewPending && supportsCheats && !hardcore && !netplay && !recoveryRequired
    /** An existing session must retain its disconnect controls if a capability changes. */
    val netplaySetup get() = interactive && !previewPending && (netplay ||
        (supportsNetplay && stateAvailable && frameExact && !directContent && !hardcore && !recoveryRequired))
    val discs get() = interactive && !previewPending && discCount > 1 && !netplay && !recoveryRequired
    val rewind get() = loaded && !busy && rewindAvailable && frameExact && !hardcore && !netplay && !recoveryRequired

    fun compatible(entry: GameStateEntry): Boolean = GameStateStore.compatible(entry, coreId)

    fun canLoad(entry: GameStateEntry): Boolean = load && compatible(entry)

    /** Explain disabled loads rather than leaving only the destructive action visible. */
    fun loadBlockedReason(entry: GameStateEntry): Int? = when {
        hardcore -> com.ambient.tv.R.string.game_message_hardcore_blocked
        netplay -> com.ambient.tv.R.string.game_message_netplay_blocked
        !loaded || busy || previewPending -> com.ambient.tv.R.string.game_state_working
        !stateAvailable -> com.ambient.tv.R.string.game_state_load_unsupported
        !compatible(entry) -> com.ambient.tv.R.string.game_message_load_other_core
        else -> null
    }

    /** Quickload never selects an incompatible newer file over a usable manual checkpoint. */
    val latestLoadableManual: GameStateEntry? = if (!load) null else states.asSequence()
        .filter { it.kind == GameStateKind.MANUAL && compatible(it) }
        .maxWithOrNull(compareBy<GameStateEntry> { it.createdAt }.thenBy { it.number })

    fun available(button: OsdButton): Boolean = when (button) {
        OsdButton.GAME_SAVE -> save
        OsdButton.GAME_LOAD -> latestLoadableManual != null
        OsdButton.GAME_STATES -> manageStates
        OsdButton.GAME_RESET -> reset
        OsdButton.GAME_FAST_FORWARD -> fastForward
        OsdButton.GAME_REWIND -> seekBack
        OsdButton.GAME_ACCELERATE -> accelerate
        OsdButton.GAME_CORE -> coreOptions
        OsdButton.GAME_ACHIEVEMENTS -> achievements
        OsdButton.GAME_CHEATS -> cheats
        OsdButton.GAME_NETPLAY -> netplaySetup
        OsdButton.GAME_DISC -> discs
        OsdButton.EXIT, OsdButton.GAME_PICTURE, OsdButton.GAME_CONTROLS, OsdButton.GAME_INFO, OsdButton.PERFORMANCE -> true
        else -> false
    }

    /** Keep Games settings independent of whichever video's action bar was composed last. */
    fun buttons(): List<OsdButton> = OsdPlayer.GAMES.buttons.filter { it == OsdButton.GAME_REWIND || it == OsdButton.GAME_FAST_FORWARD || it == OsdButton.GAME_ACCELERATE || it == OsdButton.GAME_RESET ||
            ((stateAvailable || states.isNotEmpty()) && it == OsdButton.GAME_STATES) ||
            (discCount > 1 && it == OsdButton.GAME_DISC) ||
            (stateAvailable && (it == OsdButton.GAME_SAVE || it == OsdButton.GAME_LOAD)) || available(it) ||
            (previewPending && it in setOf(OsdButton.GAME_CORE, OsdButton.GAME_CHEATS, OsdButton.GAME_NETPLAY) && copy(previewPending = false).available(it)) }
}
