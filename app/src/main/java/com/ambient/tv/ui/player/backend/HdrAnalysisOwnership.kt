package com.ambient.tv.ui.player.backend

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Register before dispatch, so a handoff snapshot also covers native
 * owners that have not yet been created. Completion includes all children
 * and non-cancellable finally blocks, even when cancelled before entry. */
internal fun CoroutineScope.launchHdrAnalysis(
    gate: AudioOutputReleaseGate = nativeAudioReleases,
    block: suspend CoroutineScope.() -> Unit,
): Job {
    val lease = gate.beginRelease()
    val job = try { launch {
        try { block() }
        catch (failure: NativeOutputReleaseUncertain) {
            // Terminal ownership failure is reported through the gate and
            // renderer status, not as an uncaught SupervisorJob exception.
            lease.completeExceptionally(failure)
            timber.log.Timber.e(failure, "HDR analysis ownership quarantined")
        }
    } }
    catch (failure: Throwable) {
        lease.completeExceptionally(NativeOutputReleaseUncertain(failure))
        throw failure
    }
    job.invokeOnCompletion { failure ->
        if (failure is NativeOutputReleaseUncertain || gate.hasUncertainOwnership())
            lease.completeExceptionally(NativeOutputReleaseUncertain(failure ?: IllegalStateException("HDR child retirement uncertain")))
        else lease.complete(Unit)
    }
    return job
}
