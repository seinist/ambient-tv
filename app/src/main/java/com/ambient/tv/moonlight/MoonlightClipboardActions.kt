package com.ambient.tv.moonlight

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Main-thread panel action owner. Revoke before cancelling so stale completion cannot update UI. */
internal class MoonlightClipboardActions {
    private val consent = MoonlightClipboardConsent()
    private var job: Job? = null

    fun start(scope: CoroutineScope, finished: () -> Unit, action: suspend (() -> Boolean) -> Unit) {
        revoke()
        val request = consent.request(true)
        val worker = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action { consent.isCurrent(request) }
            } finally {
                if (consent.isCurrent(request)) {
                    job = null
                    finished()
                }
            }
        }
        job = worker
        if (!worker.start() && consent.isCurrent(request)) {
            job = null
            finished()
        }
    }

    fun revoke() {
        consent.request(false)
        val old = job
        job = null
        old?.cancel()
    }
}
