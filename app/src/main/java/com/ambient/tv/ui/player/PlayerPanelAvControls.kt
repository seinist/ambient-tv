@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.common.PlayerDropUpSelector

@Composable
private fun PanelDeinterlaceRows(
    backend: String,
    mode: String,
    filter: String,
    failed: Boolean,
    onMode: (String) -> Unit,
    onFilter: (String) -> Unit,
) {
    val options = listOf(
        "off" to stringResource(R.string.player_off),
        "auto" to stringResource(R.string.tvh_deinterlace_auto),
        "on" to stringResource(R.string.player_on),
    )
    PlayerDropUpSelector(
        label = stringResource(R.string.tvh_deinterlace_state),
        value = options.firstOrNull { it.first == mode }?.second ?: mode,
        options = options,
        selectedKey = mode,
        onSelected = onMode,
    )
    if (mode != "off") {
        DeinterlaceMethodChoice(backend = backend, key = filter, onSelected = onFilter, showHints = false)
    }
    if (failed) ImageHint(stringResource(R.string.deint_failure))
}

/** Unknown codecs keep the toggle; known non-passthrough codecs (AAC, MP3, …) hide it. */
internal fun bitstreamToggleApplies(sourceCodec: String?): Boolean =
    sourceCodec == null || normalizeSourceCodec(sourceCodec) != null

/**
 * Output for the bitstream toggle. Off is PCM. On restores the output that Off replaced when it
 * still permits bitstream (for example "source", "auto" or "force"), otherwise uses "auto".
 */
internal fun bitstreamToggleOutput(on: Boolean, current: String, previous: String?, permits: (String) -> Boolean): String {
    if (!on) return "pcm"
    if (current != "pcm" && permits(current)) return current
    if (previous != null && previous != "pcm" && permits(previous)) return previous
    return "auto"
}
