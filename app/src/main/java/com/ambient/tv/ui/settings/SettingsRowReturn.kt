package com.ambient.tv.ui.settings

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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

/** Buttons which open a nested Settings destination participate in the same return registry. */
@androidx.compose.runtime.Composable
internal fun SettingsReturnActionButton(
    key: String, text: String, onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    prominent: Boolean = false,
) {
    val state = LocalSettingsRowReturn.current
    val item = LocalSettingsItemKey.current
    val requester = androidx.compose.runtime.remember(state, key) { FocusRequester() }
    androidx.compose.runtime.DisposableEffect(state, key, requester) {
        state?.register(key, requester)
        onDispose { state?.unregister(key, requester) }
    }
    com.ambient.tv.ui.common.TvActionButton(
        text = text, icon = icon, prominent = prominent,
        modifier = if (state != null && !com.ambient.tv.ui.mobile.LocalHandheldUi.current)
            androidx.compose.ui.Modifier.focusRequester(requester) else androidx.compose.ui.Modifier,
        onClick = {
            val anchor = SettingsRowAnchor(key, item)
            state?.activated = anchor
            try { onClick() } finally { state?.let { if (it.activated == anchor) it.activated = null } }
        },
    )
}
