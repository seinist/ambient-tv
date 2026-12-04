package com.ambient.tv.ui.games

import com.ambient.tv.util.runBestEffort

/** Keep ancillary failures from skipping native destruction or releasing its reservation early. */
internal fun gameNativeTeardown(
    beforeDestroy: List<() -> Unit>,
    requestDestroy: ((Throwable?) -> Unit) -> Unit,
    afterDestroy: List<() -> Unit> = emptyList(),
    closeContent: () -> Unit,
    complete: (Throwable?) -> Unit,
    reportFailure: (Throwable) -> Unit,
) {
    // Logging must not interrupt the remaining cleanup, either.
    fun report(error: Throwable) { runBestEffort { reportFailure(error) } }
    fun attempt(step: () -> Unit) { runCatching(step).onFailure(::report) }
    val acknowledgement = GameNativeTeardownAck(complete)
    beforeDestroy.forEach(::attempt)
    val requestError = runCatching { requestDestroy(acknowledgement::nativeCompleted) }.exceptionOrNull()
    requestError?.let(::report)
    afterDestroy.forEach(::attempt)
    val closeError = runCatching(closeContent).exceptionOrNull()
    closeError?.let(::report)
    acknowledgement.cleanupFinished(requestError ?: closeError)
}

/** A synchronous/early native acknowledgement must not let the next preparation race content close.
 * A failed destroy request or content close is terminal; never publish a contradictory late success.
 */
private class GameNativeTeardownAck(private val complete: (Throwable?) -> Unit) {
    private var nativeReceived = false
    private var nativeError: Throwable? = null
    private var cleanupDone = false
    private var published = false

    @Synchronized
    fun nativeCompleted(error: Throwable?) {
        if (nativeReceived || published) return
        nativeReceived = true
        nativeError = error
        publishIfReady()
    }

    @Synchronized
    fun cleanupFinished(error: Throwable?) {
        if (cleanupDone) return
        cleanupDone = true
        if (error != null) {
            nativeReceived = true
            nativeError = error
        }
        publishIfReady()
    }

    private fun publishIfReady() {
        if (!nativeReceived || !cleanupDone || published) return
        published = true
        complete(nativeError)
    }
}
