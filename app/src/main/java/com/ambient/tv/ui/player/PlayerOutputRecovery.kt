package com.ambient.tv.ui.player

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.ambient.tv.ui.player.backend.nativeAudioReleases

/**
 * A player whose native teardown hung keeps its output quarantined until the process ends
 * (see AudioOutputReleaseGate). Every later engine start is then refused on purpose, so the
 * only real remedy is a fresh process: these helpers detect that state and restart the app.
 */
/** How long the notice stays before the app restarts by itself. */
internal const val STUCK_RESTART_DELAY_MS = 4_000L

/**
 * [PlayerOutputRecovery.outputStuck] for Compose. The state changes on a native deadline, not
 * through Compose state, so an open error screen polls it.
 */
@androidx.compose.runtime.Composable
internal fun rememberOutputStuck(): Boolean {
    val stuck = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(PlayerOutputRecovery.outputStuck) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            stuck.value = PlayerOutputRecovery.outputStuck
            kotlinx.coroutines.delay(500L)
        }
    }
    return stuck.value
}

object PlayerOutputRecovery {
    /** True once a native teardown could not be confirmed; playback stays blocked until restart. */
    val outputStuck: Boolean get() = nativeAudioReleases.hasUncertainOwnership()

    /**
     * Leaving the app does not end the process while the playback service holds it, so a stuck
     * output would survive "closing" the app. Once the whole app is in the background with a stuck
     * output, end the process: the next start is then a fresh one that can play again.
     */
    fun install() {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                if (!outputStuck) return
                timber.log.Timber.w("App left with a stuck player output; ending the process")
                Handler(Looper.getMainLooper()).postDelayed({
                    if (outputStuck && !androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
                            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) Runtime.getRuntime().exit(0)
                }, 1_000L)
            }
        })
    }

    private var restartScheduled = false

    /**
     * A hung native player cannot be ended inside the process; only ending the process frees
     * it for certain. Called where playback was refused because of it: the app says so and
     * restarts by itself after [STUCK_RESTART_DELAY_MS], unless the teardown returned meanwhile.
     */
    fun restartSoon(context: Context) {
        if (restartScheduled) return
        restartScheduled = true
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            restartScheduled = false
            if (outputStuck) restartApp(app)
        }, STUCK_RESTART_DELAY_MS)
    }

    /** Relaunches the app's start screen in a new task, then ends this process. */
    fun restartApp(context: Context) {
        val app = context.applicationContext
        val launch = app.packageManager.getLeanbackLaunchIntentForPackage(app.packageName)
            ?: app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return
        val component = launch.component ?: return
        timber.log.Timber.w("Restarting app to recover a stuck player output")
        app.startActivity(Intent.makeRestartActivityTask(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // Let the activity start reach the system before the process goes away; the system then
        // creates a fresh process for the new task.
        Handler(Looper.getMainLooper()).postDelayed({ Runtime.getRuntime().exit(0) }, 250L)
    }
}
