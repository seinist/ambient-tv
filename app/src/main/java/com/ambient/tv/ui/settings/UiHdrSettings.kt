package com.ambient.tv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.TvSettingRow
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.View
import java.util.function.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import com.ambient.tv.ui.display.LocalUiHdrState
import com.ambient.tv.ui.display.SdrToHdrPlayerKind
import com.ambient.tv.ui.display.SdrToHdrStatus
import com.ambient.tv.ui.display.SdrToHdrSwitchFacts
import com.ambient.tv.ui.display.hdrInterfaceChoiceVisible
import com.ambient.tv.ui.display.sdrToHdrSwitchEnabled
import com.ambient.tv.ui.display.sdrToHdrSwitchVisible
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.HdrDiagnosticDemand
import com.ambient.tv.ui.player.PlaybackHandle
import com.ambient.tv.ui.player.hdrDiagnosticDemand
import com.ambient.tv.ui.player.observeHdrDiagnosticDemand
import kotlinx.coroutines.awaitCancellation

// Preserve existing positional calls with (mode, onModeChanged).
@Composable
internal fun UiHdrSettings(mode: String, onModeChanged: (String) -> Unit) {
    UiHdrSettings(mode = mode, onModeChanged = onModeChanged, sdrToHdrEnabled = false)
}

@Composable
internal fun UiHdrSettings(
    mode: String,
    sdrToHdrEnabled: Boolean = false,
    onSdrToHdrChanged: (Boolean) -> Unit = {},
    sdrToHdrPeakNits: Int = 0,
    onSdrToHdrPeakNitsChanged: (Int) -> Unit = {},
    sdrToHdrReferenceWhiteNits: Int = 0,
    onSdrToHdrReferenceWhiteNitsChanged: (Int) -> Unit = {},
    onModeChanged: (String) -> Unit,
    showInterface: Boolean = true,
    showConversion: Boolean = true,
) {
    val state = LocalUiHdrState.current
    val facts = rememberHdrControlFacts(mode)
    val showChoice = showInterface && hdrInterfaceChoiceVisible(facts.sdk, facts.displayHdr, facts.wideColor)
    val showSwitch = showConversion && sdrToHdrSwitchVisible(facts)
    if (!showChoice && !showConversion) return
    // A standalone conversion switch already owns its label and explanation. Keep a
    // group label when presenting HDR interface choices or explaining an unavailable switch.
    val switchOwnsHeading = !showInterface && showSwitch
    SettingsGroup(
        title = if (switchOwnsHeading) null else stringResource(if (showInterface) R.string.settings_ui_hdr else R.string.settings_sdr_to_hdr),
        subtitle = if (switchOwnsHeading) null else stringResource(if (showInterface) R.string.settings_ui_hdr_hint else R.string.settings_sdr_to_hdr_hint),
    ) {
        if (showChoice) {
            SettingsSelect(options = listOf(
                SettingsSelectOption(stringResource(R.string.settings_ui_hdr_auto), mode == "auto", { onModeChanged("auto") }),
                SettingsSelectOption(stringResource(R.string.settings_ui_hdr_force), mode == "force", { onModeChanged("force") }),
                SettingsSelectOption(stringResource(R.string.settings_ui_hdr_sdr), mode == "sdr", { onModeChanged("sdr") }),
            ))
            Text(stringResource(when {
                state?.failed == true -> R.string.settings_ui_hdr_failed
                mode != "sdr" && state?.canvasHdrSupported == false -> R.string.settings_ui_hdr_embedded_sdr
                state != null && state.headroom > 1f -> R.string.settings_ui_hdr_requested
                else -> R.string.settings_ui_hdr_default
            }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showConversion) {
            com.ambient.tv.ui.display.sdrToHdrUnavailableReason(facts)?.let { reason ->
                Text(stringResource(sdrToHdrReasonTextRes(reason)), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (showSwitch) {
            TvSettingRow(
                title = stringResource(R.string.settings_sdr_to_hdr),
                body = stringResource(R.string.settings_sdr_to_hdr_hint),
                checked = sdrToHdrEnabled,
                onCheckedChange = onSdrToHdrChanged,
                enabled = sdrToHdrSwitchEnabled(facts),
            )
            if (sdrToHdrEnabled && sdrToHdrSwitchEnabled(facts)) {
                Text(stringResource(R.string.settings_sdr_to_hdr_nits), style = MaterialTheme.typography.bodyMedium)
                SettingsSelect(options = (listOf(0, 300, 400, 500, 600) + sdrToHdrPeakNits).distinct().sorted().map { nits ->
                    SettingsSelectOption(
                        if (nits == 0) stringResource(R.string.settings_ui_hdr_auto) else "$nits nits",
                        sdrToHdrPeakNits == nits,
                        { onSdrToHdrPeakNitsChanged(nits) },
                    )
                })
                Text(stringResource(R.string.settings_sdr_to_hdr_nits_hint), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.sdr_reference_white), style = MaterialTheme.typography.bodyMedium)
                val whiteKey = com.ambient.tv.ui.player.sdrReferenceWhiteChoiceKey(sdrToHdrReferenceWhiteNits)
                SettingsSelect(options = com.ambient.tv.ui.player.sdrReferenceWhiteChoices().map { (key, label) ->
                    SettingsSelectOption(label, whiteKey == key, {
                        onSdrToHdrReferenceWhiteNitsChanged(
                            com.ambient.tv.ui.player.sdrReferenceWhiteForChoice(key, sdrToHdrReferenceWhiteNits))
                    })
                })
                com.ambient.tv.ui.player.SdrReferenceWhiteCustomSlider(sdrToHdrReferenceWhiteNits, onSdrToHdrReferenceWhiteNitsChanged)
                Text(stringResource(R.string.sdr_reference_white_hint), style = MaterialTheme.typography.bodySmall)
            }
            Text(
                text = stringResource(sdrToHdrStatusTextRes(mode, sdrToHdrEnabled, state?.sdrToHdrStatus)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Only actual control inputs reach Compose; playback position is not a control input. */
@Composable
internal fun rememberHdrControlFacts(mode: String, inspectVideoPlayback: Boolean = true): SdrToHdrSwitchFacts {
    val view = LocalView.current
    val reduced = LocalPerformanceProfile.current.gateSdrToHdr
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val facts = key(view, lifecycle, inspectVideoPlayback) {
        val initial = remember {
            val displayFacts = hdrControlDisplayFacts(view, SdrToHdrSwitchFacts(
                sdk = Build.VERSION.SDK_INT, displayHdr = false, wideColor = false,
                mode = "auto", reducedEffects = false, ratio = null, peakNits = null,
            ))
            hdrControlPlaybackFacts(displayFacts,
                if (inspectVideoPlayback) BackgroundPlaybackSession.snapshot.value.hdrDiagnosticDemand() else null,
                BackgroundPlaybackSession::activeHandle)
        }
        val observed by produceState(initial) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val manager = view.context.getSystemService(DisplayManager::class.java)
                var listening = true
                // A detach callback can run before View clears its internal attach info.
                var attached = view.isAttachedToWindow
                var ratioDisplay: Display? = null
                val ratioListener = Consumer<Display> { changed ->
                    // Brightness-only events need neither renderer nor capability queries.
                    val current = ratioDisplay
                    if (listening && attached && current != null && changed.displayId == current.displayId &&
                        view.display?.displayId == current.displayId) {
                        value = value.copy(ratio = hdrControlDisplayRatio(current))
                    }
                }
                fun removeRatioListener() {
                    if (Build.VERSION.SDK_INT >= 34) {
                        ratioDisplay?.let { display ->
                            runCatching { display.unregisterHdrSdrRatioChangedListener(ratioListener) }
                        }
                    }
                    ratioDisplay = null
                }
                fun refreshDisplay() {
                    if (!listening) return
                    val display = view.display?.takeIf { it.isValid && attached }
                    if (Build.VERSION.SDK_INT >= 34) {
                        val target = display?.takeIf { it.isHdrSdrRatioAvailable }
                        if (ratioDisplay !== target) {
                            removeRatioListener()
                            if (target != null) {
                                // Availability can change between the check and registration.
                                if (runCatching {
                                    target.registerHdrSdrRatioChangedListener(view.context.mainExecutor, ratioListener)
                                }.isSuccess) ratioDisplay = target
                            }
                        }
                    }
                    value = hdrControlDisplayFacts(view, value, attached)
                }
                val displayListener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = refreshDisplay()
                    override fun onDisplayRemoved(displayId: Int) = refreshDisplay()
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == view.display?.displayId || displayId == ratioDisplay?.displayId)
                            refreshDisplay()
                    }
                }
                val attachListener = object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        attached = true
                        refreshDisplay()
                    }
                    override fun onViewDetachedFromWindow(v: View) {
                        attached = false
                        refreshDisplay()
                    }
                }
                var registered = false
                try {
                    manager?.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
                    registered = manager != null
                    view.addOnAttachStateChangeListener(attachListener)
                    refreshDisplay()
                    if (inspectVideoPlayback) {
                        // Shared demand projection: immediate handoff/stop, bounded active polling.
                        observeHdrDiagnosticDemand(BackgroundPlaybackSession.snapshot,
                            onInactive = {
                                value = hdrControlPlaybackFacts(value, null, BackgroundPlaybackSession::activeHandle)
                            },
                            onSample = { demand ->
                                if (BackgroundPlaybackSession.snapshot.value.hdrDiagnosticDemand() == demand) {
                                    value = hdrControlPlaybackFacts(value, demand, BackgroundPlaybackSession::activeHandle)
                                    // Active fallback for vendor displays which miss change callbacks.
                                    refreshDisplay()
                                }
                            })
                    } else {
                        // Display-only settings never subscribe to the playback clock.
                        awaitCancellation()
                    }
                } finally {
                    listening = false
                    removeRatioListener()
                    view.removeOnAttachStateChangeListener(attachListener)
                    if (registered) manager?.unregisterDisplayListener(displayListener)
                }
            }
        }
        observed
    }
    return facts.copy(mode = mode, reducedEffects = reduced)
}

private fun hdrControlDisplayFacts(
    view: View, facts: SdrToHdrSwitchFacts, attached: Boolean = view.isAttachedToWindow,
): SdrToHdrSwitchFacts {
    val display = view.display?.takeIf { it.isValid && attached }
    return facts.copy(
        displayHdr = display?.isHdr == true,
        wideColor = display?.isWideColorGamut == true,
        ratio = hdrControlDisplayRatio(display),
        peakNits = display?.hdrCapabilities?.desiredMaxLuminance,
        hdr10Supported = display != null && android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in
            com.ambient.tv.ui.player.HdrSupport.enabledHdrTypes(display),
    )
}

private fun hdrControlDisplayRatio(display: Display?): Float? =
    if (Build.VERSION.SDK_INT >= 34)
        runCatching { display?.takeIf { it.isValid && it.isHdrSdrRatioAvailable }?.hdrSdrRatio }.getOrNull()
    else null

/** Reset stale renderer facts together, and never query an absent/non-video owner. */
internal fun hdrControlPlaybackFacts(
    facts: SdrToHdrSwitchFacts,
    demand: HdrDiagnosticDemand?,
    activeHandle: () -> PlaybackHandle?,
): SdrToHdrSwitchFacts {
    val handle = if (demand != null) activeHandle() else null
    val path = handle?.sdrToHdrPath()
    return facts.copy(
        player = path?.kind ?: if (handle == null) SdrToHdrPlayerKind.NONE else SdrToHdrPlayerKind.MPV_UNSUPPORTED,
        frameWidth = path?.width ?: 0,
        frameHeight = path?.height ?: 0,
        frameRate = path?.fps ?: 0f,
        pathReason = path?.reason,
        pathBlocked = handle != null && (path == null || path.blocked),
    )
}

@StringRes
internal fun sdrToHdrStatusTextRes(mode: String, sdrToHdrEnabled: Boolean, status: SdrToHdrStatus?): Int {
    val effectiveStatus = if (mode == "auto" && sdrToHdrEnabled) {
        status ?: SdrToHdrStatus.UNAVAILABLE
    } else {
        SdrToHdrStatus.OFF
    }
    return when (effectiveStatus) {
        SdrToHdrStatus.OFF -> R.string.settings_sdr_to_hdr_off
        SdrToHdrStatus.UNAVAILABLE -> R.string.settings_sdr_to_hdr_unavailable
        SdrToHdrStatus.WAITING -> R.string.settings_sdr_to_hdr_waiting
        SdrToHdrStatus.ACTIVE -> R.string.settings_sdr_to_hdr_active
        SdrToHdrStatus.FAILED -> R.string.settings_sdr_to_hdr_failed
    }
}

@StringRes
internal fun sdrToHdrReasonTextRes(reason: com.ambient.tv.ui.display.SdrToHdrUnavailableReason): Int = when (reason) {
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.SOURCE_NOT_SDR -> R.string.sdr_hdr_reason_source
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.NOT_READY -> R.string.sdr_hdr_reason_waiting
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.FILTER_CONFLICT -> R.string.sdr_hdr_reason_filters
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.SWAPCHAIN_NO_HDR10 -> R.string.sdr_hdr_reason_swapchain
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.OUTPUT_FAILED -> R.string.settings_sdr_to_hdr_failed
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.ANDROID_VERSION -> R.string.sdr_hdr_reason_android
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.DISPLAY_HDR10 -> R.string.sdr_hdr_reason_display
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.WIDE_COLOR -> R.string.sdr_hdr_reason_wide_color
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.REDUCED_EFFECTS -> R.string.sdr_hdr_reason_reduced
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.PATH_BLOCKED -> R.string.sdr_hdr_reason_path
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.DISPLAY_BRIGHTNESS_UNKNOWN -> R.string.sdr_hdr_reason_brightness
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.PLAYER_OUTPUT -> R.string.sdr_hdr_reason_output
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.FRAME_BUDGET -> R.string.sdr_hdr_reason_budget
    com.ambient.tv.ui.display.SdrToHdrUnavailableReason.AUTOMATIC_MODE -> R.string.sdr_hdr_reason_auto
}
