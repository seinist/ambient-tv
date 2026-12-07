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
