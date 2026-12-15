package com.ambient.tv.util

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Ends this process and opens the start screen in a fresh one. Closing the app is not a
 * restart: background playback keeps the process alive, and with it everything that is only
 * read at process start (installed system libraries, a stuck native player output).
 */
object AppRestart {
    fun restart(context: Context, reason: String) {
        val app = context.applicationContext
        val launch = app.packageManager.getLeanbackLaunchIntentForPackage(app.packageName)
            ?: app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return
        val component = launch.component ?: return
        timber.log.Timber.w("Restarting app: %s", reason)
        app.startActivity(Intent.makeRestartActivityTask(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // Let the activity start reach the system before the process goes away; the system then
        // creates a fresh process for the new task.
        Handler(Looper.getMainLooper()).postDelayed({ Runtime.getRuntime().exit(0) }, 250L)
    }
}
