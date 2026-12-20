package com.ambient.tv.ui.settings

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.withFrameNanos

internal data class SettingsRowAnchor(val key: String, val item: String?)

/** A page-local registry. Rows register only while composed, not while hidden in history. */
internal class SettingsRowReturn {
    var activated: SettingsRowAnchor? = null
    private val requesters = mutableMapOf<String, FocusRequester>()
    fun register(key: String, requester: FocusRequester) { requesters[key] = requester }
    fun unregister(key: String, requester: FocusRequester) { if (requesters[key] === requester) requesters.remove(key) }
    fun takeActivation(): SettingsRowAnchor? = activated.also { activated = null }
    suspend fun restore(key: String?): Boolean {
        if (key == null) return false
        repeat(12) {
            withFrameNanos { }
            if (requesters[key]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true) return true
        }
        return false
    }
}
internal val LocalSettingsRowReturn = staticCompositionLocalOf<SettingsRowReturn?> { null }
internal val LocalSettingsItemKey = staticCompositionLocalOf<String?> { null }
