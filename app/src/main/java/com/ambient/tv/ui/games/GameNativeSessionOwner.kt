package com.ambient.tv.ui.games

import androidx.compose.runtime.RememberObserver
import com.ambient.tv.games.GameCacheLease

/**
 * Both Compose disposal orders are valid: the Android View can detach first, or the remembered
 * owner can be forgotten first. They share one cleanup, invoked before the GL thread exits.
 * Detach is not necessarily disposal: the TV resolution host can retain and reattach the same
 * composition. That case requests a new session after attach, using its saved checkpoint.
 * An abandoned composition also releases its reservation, including before a View was created.
 */
internal class GameNativeSessionOwner(
    gate: GameNativeSessionGate = gameNativeSessions,
    cacheLease: GameCacheLease? = null,
) : RememberObserver {
    private val nativeCacheLease = cacheLease?.retain()
    val closed = gate.tryOpen().also { if (it == null) nativeCacheLease?.close() }

    /** Release the cache before publishing successful teardown to the next preparation. */
    @Synchronized
    fun complete(error: Throwable? = null) {
        val completion = closed ?: return
        if (completion.isDone) return
        if (error == null) {
            runCatching { nativeCacheLease?.close() }
                .onSuccess { completion.complete(Unit) }
                .onFailure { completion.completeExceptionally(it) }
        } else {
            // The core may still access its files. Keep them protected until process exit.
            completion.completeExceptionally(error)
        }
    }
    var cleanup: (() -> Unit)? = null
        set(value) {
            // A recomposition after detach cannot install a second native destroy action.
            if (!released || value == null) field = value
        }
    var onRetainedAttach: (() -> Unit)? = null
    private var released = false
    private var remembered = false
    private var recoveryRequested = false

    fun release() {
        if (released) return
        released = true
        val action = cleanup
        cleanup = null
        if (action == null) complete() else {
            try {
                action()
            } catch (error: Throwable) {
                complete(error)
                throw error
            }
        }
    }

    /** Explicit exits/restarts must not be mistaken for a temporary resolution-host detach. */
    fun releaseForExit() {
        recoveryRequested = true
        release()
    }

    /** Posted after View attach, so any disposal in the same Compose apply pass has finished. */
    fun viewAttached() {
        if (!remembered || !released || recoveryRequested) return
        val recover = onRetainedAttach ?: return
        recoveryRequested = true
        recover()
    }

    override fun onRemembered() { remembered = true }
    override fun onForgotten() = dispose()
    override fun onAbandoned() = dispose()

    private fun dispose() {
        remembered = false
        onRetainedAttach = null
        release()
    }
}
