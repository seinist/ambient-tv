package com.ambient.tv.ui.games

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Speed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.player.OsdButton

/** Same transport order as the shared media, SmartTube and TVH OSDs, followed by game saves. */
@Composable
internal fun GamePlayerTransportControls(
    availability: GameOsdAvailability,
    canResume: Boolean,
    fastForward: Boolean,
    statesOpen: Boolean,
    onResume: () -> Unit,
    onExit: () -> Unit,
    onReset: () -> Unit,
    onFastForward: () -> Unit,
    onRewind: () -> Unit,
    onAccelerate: () -> Unit = {},
    onSave: () -> Unit,
    onLoad: () -> Unit,
    onStates: () -> Unit,
    resumeModifier: Modifier = Modifier,
    statesModifier: Modifier = Modifier,
) {
    PlayerIconButton(Icons.Filled.FastRewind,
        stringResource(R.string.game_rewind), onClick = onRewind,
        enabled = availability.seekBack, focusWhenDisabled = false, osd = OsdButton.GAME_REWIND)
    PlayerIconButton(Icons.Filled.PlayArrow, stringResource(R.string.game_continue),
        onResume, modifier = resumeModifier, primary = true, enabled = canResume)
    PlayerIconButton(Icons.Filled.RestartAlt, stringResource(R.string.game_reset),
        // Stays focusable while the reset itself runs: the confirm dialog hands focus back
        // here, and a skipped button would send it to the last enabled control (settings).
        onReset, enabled = availability.reset, focusWhenDisabled = true, osd = OsdButton.GAME_RESET)
    PlayerIconButton(Icons.Filled.Stop, stringResource(R.string.game_exit), onExit, osd = OsdButton.EXIT)
    PlayerIconButton(Icons.Filled.FastForward,
        stringResource(R.string.game_fast_forward), onFastForward,
        enabled = availability.fastForward, focusWhenDisabled = false,
        osd = OsdButton.GAME_FAST_FORWARD)
    PlayerIconButton(Icons.Filled.Speed, stringResource(R.string.game_accelerate), onAccelerate,
        selected = fastForward && availability.accelerate, enabled = availability.accelerate,
        focusWhenDisabled = false, osd = OsdButton.GAME_ACCELERATE)
    if (availability.stateAvailable) PlayerIconButton(Icons.Filled.Save, stringResource(R.string.game_save_state),
        onSave, enabled = availability.save, focusWhenDisabled = false, osd = OsdButton.GAME_SAVE)
    if (availability.stateAvailable) PlayerIconButton(Icons.Filled.SettingsBackupRestore,
        stringResource(R.string.game_quick_load), onLoad, enabled = availability.latestLoadableManual != null, focusWhenDisabled = false, osd = OsdButton.GAME_LOAD)
    if (availability.stateAvailable || availability.states.isNotEmpty()) PlayerIconButton(Icons.Filled.Bookmarks, stringResource(R.string.game_states),
        onStates, modifier = statesModifier, selected = statesOpen, enabled = availability.manageStates, osd = OsdButton.GAME_STATES)
}
