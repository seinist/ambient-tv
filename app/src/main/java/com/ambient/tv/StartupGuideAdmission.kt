package com.ambient.tv

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest

/**
 * Start the guide worker once its provider is configured and browse work is idle.
 * The configuration flow emits after listener registration, closing the initial-read
 * race. A provider change cancels its pending idle wait; neither gate needs a timer.
 * The idle waiter observes the shared browse budget, including its quiet deadline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun awaitStartupGuideAdmission(
    configurationChanges: Flow<Unit>,
    configured: () -> Boolean,
    idle: () -> Boolean,
    awaitIdle: suspend () -> Unit,
) {
    configurationChanges.transformLatest {
        while (configured()) {
            awaitIdle()
            // The account or navigation state can change while admission is suspended.
            if (configured() && idle()) emit(Unit)
        }
    }.buffer(0).first { configured() && idle() }
}

/** Construct an optional process worker once, only after its registered configuration
 * flow reports a usable configuration. Its own observers handle later retirement. */
internal suspend fun startConfiguredProvider(
    configurationChanges: Flow<Unit>,
    configured: () -> Boolean,
    start: () -> Unit,
) {
    while (true) {
        configurationChanges.first { configured() }
        currentCoroutineContext().ensureActive()
        if (!configured()) continue
        start()
        return
    }
}
