package com.ambient.tv.ui.theme

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * One main-thread owned observation of Android's animator duration scale for every consumer.
 * A focused control used to register and remove its own ContentObserver, i.e. two binder calls
 * on every D-pad focus change. Consumers now share one registration; it is kept for a short
 * linger after its last user so that rapid navigation does not re-register, then removed.
 * While no observer is registered the value is never trusted: the next user re-reads it.
 */
internal class AnimatorDurationScaleSource(
    private val read: () -> Float,
    private val register: (onChange: () -> Unit) -> (() -> Unit),
    private val schedule: (delayMs: Long, block: () -> Unit) -> (() -> Unit),
    private val lingerMs: Long = LINGER_MS,
) {
    private val state = mutableFloatStateOf(1f)
    private var users = 0
    private var unregister: (() -> Unit)? = null
    private var cancelRelease: (() -> Unit)? = null

    val scale: FloatState get() = state

    /** Current while a user holds the source; a direct read otherwise. Never a stale value. */
    fun current(): Float = if (unregister != null) state.floatValue else sanitized()

    private fun sanitized(): Float = read().takeIf { it.isFinite() && it >= 0f } ?: 1f

    /** First composition must already see the real setting, before its effect acquires. */
    fun prime() {
        if (unregister == null) state.floatValue = sanitized()
    }

    fun acquire() {
        cancelRelease?.invoke()
        cancelRelease = null
        users++
        if (unregister == null) {
            unregister = register { state.floatValue = sanitized() }
            // Close the read/register race when the setting changed just before registration.
            state.floatValue = sanitized()
        }
    }

    fun release() {
        if (users == 0) return
        if (--users > 0) return
        cancelRelease = schedule(lingerMs) {
            cancelRelease = null
            if (users == 0) {
                unregister?.invoke()
                unregister = null
            }
        }
    }

    companion object {
        const val LINGER_MS = 5_000L
        private var sharedOwner: Context? = null
        private var shared: AnimatorDurationScaleSource? = null

        /** Main thread only. One source per Application (a new one per Robolectric test). */
        fun shared(context: Context): AnimatorDurationScaleSource {
            val application = context.applicationContext ?: context
            shared?.takeIf { sharedOwner === application }?.let { return it }
            return run {
                val resolver = application.contentResolver
                val handler = Handler(Looper.getMainLooper())
                AnimatorDurationScaleSource(
                    read = { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) },
                    register = { changed ->
                        val observer = object : ContentObserver(handler) {
                            override fun onChange(selfChange: Boolean) = changed()
                        }
                        resolver.registerContentObserver(
                            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
                        val remove: () -> Unit = { resolver.unregisterContentObserver(observer) }
                        remove
                    },
                    schedule = { delayMs, block ->
                        val task = Runnable(block)
                        handler.postDelayed(task, delayMs)
                        val cancel: () -> Unit = { handler.removeCallbacks(task) }
                        cancel
                    },
                ).also {
                    sharedOwner = application
                    shared = it
                }
            }
        }
    }
}

/** Sanitized animator duration scale (invalid values read as 1). Zero means animations are off. */
@Composable
internal fun rememberAnimatorDurationScale(): FloatState {
    val context = LocalContext.current
    val source = remember(context) { AnimatorDurationScaleSource.shared(context).also { it.prime() } }
    DisposableEffect(source) {
        source.acquire()
        onDispose { source.release() }
    }
    return source.scale
}
