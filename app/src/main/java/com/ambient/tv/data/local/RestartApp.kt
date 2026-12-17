package com.ambient.tv.data.local

import android.app.Activity
import android.content.Context
import android.content.Intent
import kotlin.system.exitProcess

/**
 * Relaunches the app in a new process: a storage change takes effect before any database opens,
 * installed system libraries load at process start. Closing the app is not enough for that while
 * background playback keeps the process alive.
 */
object RestartApp {
    fun now(context: Context, reason: String = "storage change") {
        timber.log.Timber.i("Restarting app: %s", reason)
        val app = context.applicationContext ?: context
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        if (intent != null) app.startActivity(intent)
        if (context is Activity) context.finishAffinity()
        // The next process starts clean and runs AppStorage.init before anything opens a database.
        Runtime.getRuntime().exit(0)
    }
}
