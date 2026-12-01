package com.ambient.tv

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Start the guide worker once the provider is configured and browse work is idle.
 * Unconfigured installs wait for a settings event, not a process-lifetime timer.
 * The change flow must emit once after registering its listener; read the current
 * configuration on each event rather than trusting a possibly stale Boolean.
 */
internal suspend fun awaitStartupGuideAdmission(
    configurationChanges: Flow<Unit>,
    configured: () -> Boolean,
    idle: () -> Boolean,
    pause: (suspend (Long) -> Unit)? = null,
) {
    while (true) {
        if (!configured()) configurationChanges.first { configured() }
        // The provider may have been disabled while the coroutine was suspended.
        if (!configured()) continue
        if (idle() && configured()) return
        // Preserve the existing configured-provider idle admission cadence.
        if (configured()) {
            if (pause == null) delay(2_000L) else pause(2_000L)
        }
    }
}
