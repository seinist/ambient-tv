package com.ambient.tv.moonlight

import android.view.Surface
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Production/default builds have no native Moonlight, so playback always fails closed. */
@Singleton
class MoonlightStreamEngine @Inject constructor() {
    private val mutable = MutableStateFlow(MoonlightStreamStatus(
        phase = MoonlightStreamPhase.FAILED, error = "Native Moonlight streaming is not included"))
    val status: StateFlow<MoonlightStreamStatus> = mutable.asStateFlow()
    private val mutableRumble = MutableSharedFlow<MoonlightRumble>()
    val rumbleEvents = mutableRumble.asSharedFlow()
    val localMotionRevision: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()

    fun start(owner: Any, hostId: String, appId: Int, surface: Surface, profile: MoonlightStreamProfile,
              displayRefreshHz: Float? = null, displayHdr10: Boolean? = null,
              resumeOnly: Boolean = false, excludedVideoFormats: Int = 0,
              safeDecoder: Boolean = false): Boolean = false
    private val ownerBusy = MutableStateFlow(false)
    fun isBusy(): Boolean = false
    suspend fun awaitIdle(timeoutMs: Long): Boolean = awaitMoonlightOwnerIdle(ownerBusy, timeoutMs)
    fun generation(owner: Any): Long? = null
    fun stop(owner: Any, generation: Long? = null) = Unit
    fun owns(owner: Any): Boolean = false
    fun sendKeyboard(owner: Any, virtualKey: Short, pressed: Boolean, modifiers: Byte) = Unit
    fun sendMousePosition(owner: Any, x: Int, y: Int, width: Int, height: Int) = Unit
    fun sendMouseButton(owner: Any, pressed: Boolean, button: Int = 1, source: Int = 0) = Unit
    fun sendMouseScroll(owner: Any, clicks: Int) = Unit
    fun sendTouchEvent(owner: Any, type: Byte, pointerId: Int, x: Float, y: Float,
        pressure: Float = 1f, source: Int = 0): Int = -5501
    fun sendMotion(owner: Any, port: Int, type: Byte, x: Float, y: Float, z: Float) = Unit
    fun setLocalMotionEnabled(owner: Any, enabled: Boolean) = Unit
    fun localMotionRate(owner: Any, port: Int, type: Byte, assignment: Long, generation: Long): Int = 0
    fun sendLocalMotion(owner: Any, port: Int, type: Byte, x: Float, y: Float, z: Float, assignment: Long, generation: Long) = Unit
    fun sendMouseMove(owner: Any, dx: Int, dy: Int) = Unit
    fun sendText(owner: Any, text: String) = Unit
    fun setClipboardReception(owner: Any, generation: Long, enabled: Boolean) = Unit
    suspend fun sendClipboard(owner: Any, generation: Long, text: String): Boolean = false
    suspend fun takeClipboard(owner: Any, generation: Long): String? = null
    fun sendGamepad(owner: Any,
        port: Short, mask: Short, buttons: Int, lt: Byte, rt: Byte,
        lx: Short, ly: Short, rx: Short, ry: Short,
        capabilities: MoonlightPadCapabilities = MoonlightPadCapabilities(),
    ) = Unit
    fun activeSize(owner: Any): Pair<Int, Int>? = null
}
