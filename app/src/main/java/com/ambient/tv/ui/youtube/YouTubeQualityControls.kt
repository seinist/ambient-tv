package com.ambient.tv.ui.youtube

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.LowPriority
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerPanelEntry
import com.ambient.tv.ui.common.RightPanelSectionTitle
import com.ambient.tv.youtube.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal data class YouTubeQualityField(
    val label: String,
    val selected: String,
    val options: List<Pair<String, String>>,
    /** Leading mark in the player panel, beside its entry rows. */
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val update: (YouTubeVideoPreset, String) -> YouTubeVideoPreset,
)

/** One set of choices for the system settings and all three player panels. */
@Composable
internal fun youtubeQualityFields(profile: YouTubeVideoPreset): List<YouTubeQualityField> {
    val auto = stringResource(R.string.player_automatic)
    val resolution = YOUTUBE_QUALITY_HEIGHTS.map { it.toString() to if (it == 0) auto else "${it}p" }
    val rates = YOUTUBE_QUALITY_RATES.map { rate ->
        (youtubeFpsValue(rate) ?: "0") to (youtubeFpsLabel(rate) ?: auto)
    }
    val families = listOf("auto" to auto, "avc" to "H.264", "vp9" to "VP9", "av1" to "AV1")
    val ranges = listOf("auto" to auto, "hdr" to stringResource(R.string.youtube_quality_prefer_hdr),
        "sdr" to stringResource(R.string.youtube_quality_prefer_sdr))
    val priorities = listOf("resolution" to stringResource(R.string.youtube_quality_priority_resolution),
        "fps" to stringResource(R.string.youtube_quality_priority_fps))
    return listOf(
        YouTubeQualityField(stringResource(R.string.youtube_quality_resolution), profile.height.toString(), resolution, icon = Icons.Filled.HighQuality) { p, key ->
            p.copy(height = key.toInt())
        },
        YouTubeQualityField(stringResource(R.string.youtube_quality_frame_rate), youtubeFpsValue(profile.frameRate) ?: "0", rates, icon = Icons.Filled.SlowMotionVideo) { p, key ->
            p.withRate(key.toDouble())
        },
        YouTubeQualityField(stringResource(R.string.youtube_quality_codec), profile.family, families, icon = Icons.Filled.Memory) { p, key ->
            p.copy(family = key)
        },
        YouTubeQualityField(stringResource(R.string.youtube_quality_dynamic_range), profile.dynamicRange, ranges, icon = Icons.Filled.HdrOn) { p, key ->
            p.copy(dynamicRange = key)
        },
        YouTubeQualityField(stringResource(R.string.youtube_quality_priority), if (profile.preferFps) "fps" else "resolution", priorities, icon = Icons.Filled.LowPriority) { p, key ->
            p.copy(preferFps = key == "fps")
        },
    )
}

@Composable
internal fun YouTubeDesiredQualityControls(preferences: AppPreferences) {
    val key by remember(preferences) {
        preferences.changes().map { preferences.youtubeVideoPreset }.distinctUntilChanged()
    }.collectAsState(initial = preferences.youtubeVideoPreset)
    val profile = youtubeDesiredQuality(key)
    RightPanelSectionTitle(stringResource(R.string.youtube_quality_future_videos))
    youtubeQualityFields(profile).forEachIndexed { index, field ->
        PlayerDropUpSelector(
            icon = field.icon,
            label = field.label,
            value = field.options.firstOrNull { it.first == field.selected }?.second ?: stringResource(R.string.player_automatic),
            options = field.options,
            selectedKey = field.selected,
            selectorKey = "youtube-quality-profile:$index",
            onSelected = { selected ->
                preferences.youtubeVideoPreset = field.update(youtubeDesiredQuality(preferences.youtubeVideoPreset), selected).preferenceKey()
            },
        )
    }
    PlayerPanelEntry(
        icon = Icons.Filled.Refresh,
        title = stringResource(R.string.youtube_quality_reset),
        value = stringResource(R.string.player_automatic),
        onClick = { preferences.youtubeVideoPreset = YOUTUBE_PRESET_AUTO },
    )
}
