package com.ambient.tv.ui.player.backend

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Watch a native owner's progress independently of its blocked dispatcher.
 * A timeout NEVER interrupts a native call or runs a second cleanup against
 * it. Keep the owner and fail the release gate closed until process exit. */
internal class HdrNativeProgress(
    private val stage: String,
    private val timeoutMs: Long = 45_000L,
    private val gate: AudioOutputReleaseGate = nativeAudioReleases,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private companion object {
        val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task,"hdr-native-progress").apply { isDaemon=true }
        }.apply { removeOnCancelPolicy=true }
    }
    private val lease = gate.beginRelease()
    private val owners = mutableListOf<Any>()
    private var last = nanoTime()
    private var failure: NativeOutputReleaseUncertain? = null
    private var finished = false
    private val alarm = timer.scheduleWithFixedDelay({ checkDeadline() },1000L,1000L,TimeUnit.MILLISECONDS)

    @Synchronized fun track(owner: Any?) { if (owner != null) owners.add(owner) }
    @Synchronized internal fun checkDeadline() {
        if (!finished && failure == null && nanoTime()-last >= TimeUnit.MILLISECONDS.toNanos(timeoutMs))
            markFailed(TimeoutException("$stage native progress stalled"))
    }
    private fun markFailed(cause: Throwable): NativeOutputReleaseUncertain {
        failure?.let { return it }
        val error = if(cause is NativeOutputReleaseUncertain) cause else NativeOutputReleaseUncertain(cause)
        failure=error
        MpvRetainedOwners.retain(this)
        lease.completeExceptionally(error)
        return error
    }
    @Synchronized fun checkpoint() {
        checkDeadline()
        failure?.let { throw it }
        last=nanoTime()
    }
    /** Refresh before an ordered teardown even if the earlier call exceeded
     * its deadline but eventually returned. Never claim the timeout recovered. */
    @Synchronized fun cleanupStarted() { checkDeadline();last=nanoTime() }
    @Synchronized fun finish() {
        checkDeadline()
        finished=true
        alarm.cancel(false)
        failure?.let { throw it }
        lease.complete(Unit)
        owners.clear()
    }
    @Synchronized fun fail(cause: Throwable): Nothing {
        finished=true
        alarm.cancel(false)
        throw markFailed(cause)
    }
}
