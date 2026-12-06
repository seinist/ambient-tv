package com.ambient.tv.ui.player

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester

/** Lives above channel/renderer replacement, while button registrations live with the OSD. */
internal class PlayerControlFocus {
    private data class Control(val requester: FocusRequester, val owner: Any)
    private val controls = mutableStateMapOf<String, Control>()
    internal var lastKey: String? by mutableStateOf(null)
        private set
    private var lastButtonKey: String? by mutableStateOf(null)
    private var focusedOwner: Any? by mutableStateOf(null)

    val hasFocus: Boolean get() = focusedOwner != null && controls[lastKey]?.owner === focusedOwner
    /** Observable so the action bar can slide away while the seek bar is focused. */
    var seekFocused: Boolean by mutableStateOf(false)
        private set
    fun target(fallback: FocusRequester): FocusRequester = controls[lastKey]?.requester ?: fallback
    internal fun isRegistered(requester: FocusRequester): Boolean =
        controls.values.any { it.requester === requester }

    fun buttonTarget(fallback: FocusRequester): FocusRequester =
        controls[lastButtonKey]?.requester ?: controls["play-pause"]?.requester ?: fallback
    /** [key] was the last action-bar button the viewer used (not the seek bar or compact row). */
    fun isLastButton(key: String): Boolean = lastButtonKey == key
    fun playbackFallback(): FocusRequester? = controls["play-pause"]?.requester ?: controls.values.firstOrNull()?.requester
    fun seekTarget(): FocusRequester? = controls["seek-bar"]?.requester
    fun compactTarget(): FocusRequester? = seekTarget() ?: controls["compact-info"]?.requester
    val compactFocused: Boolean get() = hasFocus && lastKey in COMPACT_CONTROLS
    fun isFocused(target: FocusRequester?): Boolean = controls[lastKey]?.let {
        it.requester === target && it.owner === focusedOwner
    } == true

    /** A fresh opening enters compact controls; expanding still returns to the last used button. */
    fun resetForNextOpen() {
        lastKey = null
        focusedOwner = null
        seekFocused = false
    }

    fun register(key: String, requester: FocusRequester, owner: Any) {
        controls[key] = Control(requester, owner)
    }

    fun unregister(key: String, owner: Any) {
        if (controls[key]?.owner === owner) controls.remove(key)
        if (focusedOwner === owner) {
            focusedOwner = null
            seekFocused = false
        }
    }

    fun focused(key: String, owner: Any, focused: Boolean) {
        if (focused) {
            lastKey = key
            if (key !in COMPACT_CONTROLS) lastButtonKey = key
            focusedOwner = owner
            seekFocused = key == "seek-bar"
        } else if (focusedOwner === owner) {
            focusedOwner = null
            seekFocused = false
        }
    }

    private companion object {
        val COMPACT_CONTROLS = setOf("seek-bar", "compact-info")
    }
}

internal val LocalPlayerControlFocus = compositionLocalOf<PlayerControlFocus?> { null }
