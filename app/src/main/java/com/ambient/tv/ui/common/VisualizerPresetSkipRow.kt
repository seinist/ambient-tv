package com.ambient.tv.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R

/**
 * Previous/next preset of a visualizer (projectM, Shadertoy), in the order the rotation uses:
 * back through the shown presets and a new random one when shuffled, the list order otherwise.
 * [itemModifier] carries the panel's scrollbar focus wiring; [focusPrefix] keeps the focus
 * restorable across panel pages.
 */
@Composable
internal fun VisualizerPresetSkipRow(
    focusPrefix: String,
    enabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    itemModifier: @Composable () -> Modifier = { Modifier },
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TvChip(
            text = stringResource(R.string.visualizer_preset_previous),
            icon = Icons.Filled.SkipPrevious,
            enabled = enabled,
            onClick = onPrevious,
            modifier = itemModifier().playerPanelFocusKey("$focusPrefix:previous"),
        )
        TvChip(
            text = stringResource(R.string.visualizer_preset_next),
            icon = Icons.Filled.SkipNext,
            enabled = enabled,
            onClick = onNext,
            modifier = itemModifier().playerPanelFocusKey("$focusPrefix:next"),
        )
    }
}
