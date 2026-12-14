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
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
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
    val types = com.ambient.tv.ui.display.enabledHdrTypesForDisplay(display, caps)
    return HdrControlDisplayFacts(
        displayHdr = types.isNotEmpty() && runCatching { display.isHdr }.getOrDefault(false),
        wideColor = runCatching { display.isWideColorGamut }.getOrDefault(false),
        ratio = readHdrControlRatio(display),
        peakNits = caps?.desiredMaxLuminance,
        hdr10Supported = Display.HdrCapabilities.HDR_TYPE_HDR10 in types,
    )
}

internal fun readHdrControlRatio(display: Display?): Float? =
    if (Build.VERSION.SDK_INT >= 34) runCatching {
        display?.takeIf { it.isValid && it.isHdrSdrRatioAvailable }
            ?.hdrSdrRatio?.takeIf { it.isFinite() && it >= 1f }
    }.getOrNull() else null

/** Main-thread, view-scoped observer. Detaching or stopping must release both listener types. */
internal class HdrControlDisplayObserver(
    private val view: View,
    private val publish: (HdrControlDisplayFacts) -> Unit,
    private val readRatio: (Display?) -> Float? = ::readHdrControlRatio,
    private val read: (Display?) -> HdrControlDisplayFacts = ::readHdrControlDisplayFacts,
) : AutoCloseable, View.OnAttachStateChangeListener, DisplayManager.DisplayListener {
    private val manager = view.context.getSystemService(DisplayManager::class.java)
    private var running = false
    private var attached = false
    private var removedDisplayId: Int? = null
    private var observingDisplay = false
    private var ratioDisplay: Display? = null
    private var last: HdrControlDisplayFacts? = null
    // Raw invalidation also reaches owners which care about display/mode identity,
    // even if the projected settings facts remain identical.
    var onInvalidated: (() -> Unit)? = null
    private val ratioListener = Consumer<Display> { changed ->
        val current = ratioDisplay
        if (running && attached && current != null && current.isValid &&
            changed.displayId == current.displayId && view.display?.displayId == current.displayId) {
            // A brightness-only callback must not re-read HDR capabilities.
            last?.let { emit(it.copy(ratio = readRatio(current))) }
            onInvalidated?.invoke()
        }
    }

    fun start() {
        if (running) return
        running = true
        view.addOnAttachStateChangeListener(this)
        attached = view.isAttachedToWindow
        if (attached) observeAttached()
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

    fun currentDisplay(): Display? = if (running && attached)
        view.display?.takeIf { it.isValid && it.displayId != removedDisplayId } else null

    fun refresh() {
        if (!running || !attached) return
        val display = currentDisplay()
        if (Build.VERSION.SDK_INT >= 34) {
            val canObserve = display != null && runCatching { display.isHdrSdrRatioAvailable }.getOrDefault(false)
            if (!canObserve || ratioDisplay?.displayId != display.displayId) {
                clearRatioListener()
                if (canObserve) {
                    if (runCatching {
                        display.registerHdrSdrRatioChangedListener(view.context.mainExecutor, ratioListener)
                    }.isSuccess) ratioDisplay = display
                }
            }
        }
        emit(read(display))
        onInvalidated?.invoke()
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
            runBestEffort { old.unregisterHdrSdrRatioChangedListener(ratioListener) }
        }
    }

    private fun stopObserving() {
        clearRatioListener()
        if (observingDisplay) {
            observingDisplay = false
            runBestEffort { manager?.unregisterDisplayListener(this) }
        }
    }

    override fun onViewAttachedToWindow(v: View) {
        attached = true
        removedDisplayId = null
        if (running) observeAttached()
    }

    override fun onViewDetachedFromWindow(v: View) {
        attached = false
        stopObserving()
        if (running) {
            emit(read(null))
            onInvalidated?.invoke()
        }
    }

    override fun onDisplayAdded(displayId: Int) {
        if (removedDisplayId == displayId) removedDisplayId = null
        refresh()
    }
    override fun onDisplayChanged(displayId: Int) {
        if (view.display?.displayId == displayId || ratioDisplay?.displayId == displayId) refresh()
    }
    override fun onDisplayRemoved(displayId: Int) {
        if (view.display?.displayId == displayId || ratioDisplay?.displayId == displayId) {
            removedDisplayId = displayId
            refresh()
        }
    }

    override fun close() {
        if (!running) return
        running = false
        attached = false
        removedDisplayId = null
        view.removeOnAttachStateChangeListener(this)
        stopObserving()
        last = null
    }
}

@Composable
internal fun rememberHdrControlDisplayFacts(view: View, refreshRequests: Flow<Unit>? = null): HdrControlDisplayFacts {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var facts by remember(view) { mutableStateOf(readHdrControlDisplayFacts(view.display.takeIf { view.isAttachedToWindow })) }
    LaunchedEffect(view, lifecycle, refreshRequests) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val observer = HdrControlDisplayObserver(view, { facts = it })
            try {
                observer.start()
                // Only an active video owner requests the bounded vendor-callback fallback.
                if (refreshRequests != null) launch { refreshRequests.collect { observer.refresh() } }
                awaitCancellation()
            } finally { observer.close() }
        }
    }
    return facts
}
