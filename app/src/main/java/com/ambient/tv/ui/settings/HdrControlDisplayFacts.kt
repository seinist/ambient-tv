package com.ambient.tv.ui.settings

import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import java.util.function.Consumer

/** Display capabilities for controls, not evidence that the video or UI is physically HDR. */
internal data class HdrControlDisplayFacts(
    val displayHdr: Boolean = false,
    val wideColor: Boolean = false,
    val ratio: Float? = null,
    val peakNits: Float? = null,
    val hdr10Supported: Boolean = false,
)

@Suppress("DEPRECATION")
internal fun readHdrControlDisplayFacts(display: Display?): HdrControlDisplayFacts {
    if (display == null || !display.isValid) return HdrControlDisplayFacts()
    // Some vendor display implementations can fail between hotplug and the next callback.
    val caps = runCatching { display.hdrCapabilities }.getOrNull()
    val ratio = if (Build.VERSION.SDK_INT >= 34) runCatching {
        if (display.isHdrSdrRatioAvailable) display.hdrSdrRatio.takeIf { it.isFinite() && it >= 1f } else null
    }.getOrNull() else null
    return HdrControlDisplayFacts(
        displayHdr = runCatching { display.isHdr }.getOrDefault(false),
        wideColor = runCatching { display.isWideColorGamut }.getOrDefault(false),
        ratio = ratio,
        peakNits = caps?.desiredMaxLuminance,
        // HdrCapabilities reflects the enabled types rather than just the physical mode.
        hdr10Supported = caps?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_HDR10) == true,
    )
}

/** Main-thread, view-scoped observer. Detaching or stopping must release both listener types. */
internal class HdrControlDisplayObserver(
    private val view: View,
    private val publish: (HdrControlDisplayFacts) -> Unit,
    private val read: (Display?) -> HdrControlDisplayFacts = ::readHdrControlDisplayFacts,
) : AutoCloseable, View.OnAttachStateChangeListener, DisplayManager.DisplayListener {
    private val manager = view.context.getSystemService(DisplayManager::class.java)
    private var running = false
    private var observingDisplay = false
    private var ratioDisplay: Display? = null
    private var last: HdrControlDisplayFacts? = null
    private val ratioListener = Consumer<Display> { changed ->
        if (running && ratioDisplay?.displayId == changed.displayId) refresh()
    }

    fun start() {
        if (running) return
        running = true
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) observeAttached()
        else emit(read(null))
    }

    private fun observeAttached() {
        val displayManager = manager
        if (!observingDisplay && displayManager != null) {
            observingDisplay = runCatching {
                displayManager.registerDisplayListener(this, Handler(Looper.getMainLooper()))
            }.isSuccess
        }
        refresh()
    }

    private fun refresh(excludedDisplay: Int? = null) {
        if (!running || !view.isAttachedToWindow) return
        val display = view.display?.takeIf { it.isValid && it.displayId != excludedDisplay }
        if (Build.VERSION.SDK_INT >= 34) {
            val canObserve = display != null && runCatching { display.isHdrSdrRatioAvailable }.getOrDefault(false)
            if (!canObserve || ratioDisplay?.displayId != display?.displayId) {
                clearRatioListener()
                if (canObserve && display != null) {
                    if (runCatching {
                        display.registerHdrSdrRatioChangedListener(view.context.mainExecutor, ratioListener)
                    }.isSuccess) ratioDisplay = display
                }
            }
        }
        emit(read(display))
    }

    private fun emit(facts: HdrControlDisplayFacts) {
        if (last == facts) return
        last = facts
        publish(facts)
    }

    private fun clearRatioListener() {
        val old = ratioDisplay
        ratioDisplay = null
        if (Build.VERSION.SDK_INT >= 34 && old != null) {
            runCatching { old.unregisterHdrSdrRatioChangedListener(ratioListener) }
        }
    }

    private fun stopObserving() {
        clearRatioListener()
        if (observingDisplay) {
            observingDisplay = false
            runCatching { manager?.unregisterDisplayListener(this) }
        }
    }

    override fun onViewAttachedToWindow(v: View) {
        if (running) observeAttached()
    }

    override fun onViewDetachedFromWindow(v: View) {
        stopObserving()
        if (running) emit(read(null))
    }

    override fun onDisplayAdded(displayId: Int) { refresh() }
    override fun onDisplayChanged(displayId: Int) {
        if (view.display?.displayId == displayId || ratioDisplay?.displayId == displayId) refresh()
    }
    override fun onDisplayRemoved(displayId: Int) {
        refresh(excludedDisplay = displayId)
    }

    override fun close() {
        if (!running) return
        running = false
        view.removeOnAttachStateChangeListener(this)
        stopObserving()
        last = null
    }
}

@Composable
internal fun rememberHdrControlDisplayFacts(view: View): HdrControlDisplayFacts {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var facts by remember(view) { mutableStateOf(readHdrControlDisplayFacts(view.display)) }
    LaunchedEffect(view, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val observer = HdrControlDisplayObserver(view, { facts = it })
            try {
                observer.start()
                awaitCancellation()
            } finally { observer.close() }
        }
    }
    return facts
}
