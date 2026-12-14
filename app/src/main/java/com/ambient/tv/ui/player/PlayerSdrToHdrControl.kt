package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import com.ambient.tv.ui.common.describesSetting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.display.sdrToHdrPlaybackControlVisible
import com.ambient.tv.ui.settings.rememberHdrControlFacts

/** Shared by every video panel host and backed by the global conversion preference. */
@Composable
internal fun PlayerSdrToHdrControl() {
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val selection by produceState(
        initialValue = preferences.sdrToHdrEnabled to preferences.sdrToHdrPeakNits,
        key1 = preferences,
    ) {
        preferences.changes().collect {
            value = preferences.sdrToHdrEnabled to preferences.sdrToHdrPeakNits
        }
    }
    val facts = rememberHdrControlFacts(preferences.uiHdrModeKey)
    if (!sdrToHdrPlaybackControlVisible(facts)) return
    val options = listOf("off" to stringResource(R.string.player_off)) +
        (listOf(0, 300, 400, 500, 600) + selection.second).distinct().sorted().map { nits ->
            nits.toString() to if (nits == 0) stringResource(R.string.settings_ui_hdr_auto) else "$nits nits"
        }
    val selected = if (selection.first) selection.second.toString() else "off"
    val referenceWhite by produceState(initialValue = preferences.sdrToHdrReferenceWhiteNits, key1 = preferences) {
        preferences.changes().collect { value = preferences.sdrToHdrReferenceWhiteNits }
    }
    PlayerDropUpSelector(
        label = stringResource(R.string.settings_sdr_to_hdr),
        value = options.first { it.first == selected }.second,
        options = options,
        selectedKey = selected,
        onSelected = { key ->
            if (key == "off") {
                preferences.sdrToHdrEnabled = false
            } else {
                preferences.sdrToHdrPeakNits = key.toInt()
                preferences.sdrToHdrEnabled = true
            }
        }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_settings_sdr_to_hdr)))
    if (!selection.first) return
    // SDR white inside the HDR signal; applied live (mpv hdr-reference-white / GL shader uniform).
    val whiteKey = sdrReferenceWhiteChoiceKey(referenceWhite)
    val whiteChoices = sdrReferenceWhiteChoices()
    PlayerDropUpSelector(
        label = stringResource(R.string.sdr_reference_white),
        value = whiteChoices.first { it.first == whiteKey }.second +
            if (whiteKey == SDR_REFERENCE_WHITE_CUSTOM) " · $referenceWhite nits" else "",
        options = whiteChoices,
        selectedKey = whiteKey,
        onSelected = { key -> preferences.sdrToHdrReferenceWhiteNits = sdrReferenceWhiteForChoice(key, referenceWhite) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_sdr_reference_white)))
    SdrReferenceWhiteCustomSlider(referenceWhite) { preferences.sdrToHdrReferenceWhiteNits = it }
}
