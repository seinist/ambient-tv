package com.ambient.tv.ui.common.projectm

import com.ambient.tv.ui.common.playerOverlaySurface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Preset changes own the timeout; opening the player controls must not restart it. */
@Composable
internal fun ProjectMPresetNameOverlay(
    preset: ProjectMPreset?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) = VisualizerPresetNameOverlay(preset?.assetPath, preset?.displayName, enabled, modifier)

/** The name of a newly started visualizer preset, briefly; [key] identifies the preset. */
@Composable
internal fun VisualizerPresetNameOverlay(
    key: String?,
    name: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled || key == null || name == null) return

    var visible by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        visible = true
        delay(2_000)
        visible = false
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(180)),
    ) {
        Row(
            modifier = Modifier.widthIn(max = 480.dp)
                .playerOverlaySurface(opacity = 0.87f)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.GraphicEq,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                name,
                color = Color.White.copy(alpha = 0.95f),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}
