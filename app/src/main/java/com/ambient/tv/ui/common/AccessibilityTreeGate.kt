package com.ambient.tv.ui.common

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import timber.log.Timber

/** One enabled accessibility service, as far as the semantics decision needs it. */
internal class EnabledAccessibilityService(val id: String, val isTool: Boolean, val feedbackType: Int)

/**
 * Whether the app's Compose semantics tree must stay published. Compose keeps that tree current
 * (geometry sort, visibility and bounds checks, change events) as soon as any accessibility
 * service is on, and on a slow TV that is a third of the late frames while navigating. Services
 * that are not assistive technology (a launcher's, Projectivy's, listening only for window and
 * focus changes) do not read it. It stays on for screen readers, braille, touch exploration and
 * every service that declares itself an accessibility tool (TalkBack, Switch Access, Voice
 * Access), and when no service runs at all (Compose then does no accessibility work anyway and
 * UI tests keep their tree).
 */
internal fun semanticsTreeWanted(
    accessibilityEnabled: Boolean,
    touchExploration: Boolean,
    services: List<EnabledAccessibilityService>,
): Boolean {
    if (!accessibilityEnabled || touchExploration || services.isEmpty()) return true
    val assistiveFeedback = AccessibilityServiceInfo.FEEDBACK_SPOKEN or AccessibilityServiceInfo.FEEDBACK_BRAILLE or
        AccessibilityServiceInfo.FEEDBACK_AUDIBLE
    return services.any { it.isTool || it.feedbackType and assistiveFeedback != 0 }
}

private fun AccessibilityManager.semanticsTreeWanted(): Boolean {
    val services = getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).map {
        EnabledAccessibilityService(
            id = it.id.orEmpty(),
            isTool = Build.VERSION.SDK_INT >= 31 && it.isAccessibilityTool,
            feedbackType = it.feedbackType,
        )
    }
    val wanted = semanticsTreeWanted(isEnabled, isTouchExplorationEnabled, services)
    // Several listeners fire for one change; log the decision only when it flips.
    if (wanted != lastLoggedTreeWanted) {
        lastLoggedTreeWanted = wanted
        Timber.i("Accessibility tree %s; services: %s", if (wanted) "published" else "withheld",
            services.joinToString { "${it.id} tool=${it.isTool} feedback=${it.feedbackType}" }.ifEmpty { "none" })
    }
    return wanted
}

@Volatile private var lastLoggedTreeWanted: Boolean? = null

/**
 * Root modifier for the app's content: withholds the semantics tree while only
 * non-assistive accessibility services run (see [semanticsTreeWanted]), and follows
 * services being switched on or off.
 */
@Composable
internal fun rememberAccessibilityTreeModifier(): Modifier {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var wanted by remember(manager) { mutableStateOf(manager?.semanticsTreeWanted() ?: true) }
    DisposableEffect(manager) {
        if (manager == null) return@DisposableEffect onDispose { }
        val update = { wanted = manager.semanticsTreeWanted() }
        val state = AccessibilityManager.AccessibilityStateChangeListener { update() }
        val touch = AccessibilityManager.TouchExplorationStateChangeListener { update() }
        manager.addAccessibilityStateChangeListener(state)
        manager.addTouchExplorationStateChangeListener(touch)
        val services = if (Build.VERSION.SDK_INT >= 33) {
            AccessibilityManager.AccessibilityServicesStateChangeListener { update() }
                .also { manager.addAccessibilityServicesStateChangeListener(context.mainExecutor, it) }
        } else null
        update()
        onDispose {
            manager.removeAccessibilityStateChangeListener(state)
            manager.removeTouchExplorationStateChangeListener(touch)
            if (Build.VERSION.SDK_INT >= 33 && services != null) manager.removeAccessibilityServicesStateChangeListener(services)
        }
    }
    return if (wanted) Modifier else Modifier.clearAndSetSemantics { }
}
