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
