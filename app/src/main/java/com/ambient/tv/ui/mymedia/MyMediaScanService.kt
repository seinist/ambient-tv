package com.ambient.tv.ui.mymedia

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ambient.tv.R
import com.ambient.tv.data.mymedia.MyMediaWork
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps a manual "My Media" update alive outside the Activity, like the game library scan. */
@AndroidEntryPoint
class MyMediaScanService : Service() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.ambient.tv.ui.UiLocaleContext.wrapService(newBase))
    }

    @Inject lateinit var work: MyMediaWork
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.my_media_update_notification), NotificationManager.IMPORTANCE_LOW))
        try {
            val initial = notification(work.state.value)
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIFICATION, initial)
        } catch (error: SecurityException) {
            timber.log.Timber.w(error, "My Media foreground notification unavailable")
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (error: IllegalStateException) {
            timber.log.Timber.w(error, "My Media foreground notification restricted")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL) {
            work.cancel()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!observing) {
            observing = true
            scope.launch {
                // The run may still be queuing when the service starts.
                delay(1_000)
                work.state.collect { state ->
                    if (!state.running) {
                        stopSelf()
                    } else {
                        try { manager.notify(NOTIFICATION, notification(state)) }
                        catch (error: SecurityException) { timber.log.Timber.w(error, "My Media notification restricted") }
                    }
                    delay(500)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(state: MyMediaWork.State): Notification {
        val cancel = PendingIntent.getService(this, 1, Intent(this, MyMediaScanService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: packageManager.getLeanbackLaunchIntentForPackage(packageName)
        val content = launch?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.my_media_update_notification))
            .setContentText(myMediaProgressText(this, state))
            .setContentIntent(content)
            .setOnlyAlertOnce(true).setOngoing(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(state.total.coerceAtLeast(0), state.done.coerceIn(0, state.total.coerceAtLeast(0)), state.total <= 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.my_media_cancel), cancel)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "my_media_update"
        const val NOTIFICATION = 48330
        const val ACTION_CANCEL = "com.ambient.tv.mymedia.CANCEL_UPDATE"
    }
}

/** One line for the notification and Settings: what the update is doing right now. */
fun myMediaProgressText(context: android.content.Context, state: MyMediaWork.State): String = when (state.phase) {
    MyMediaWork.Phase.IDLE -> context.getString(R.string.my_media_progress_idle)
    MyMediaWork.Phase.SCANNING -> if (state.total > 0) context.getString(R.string.my_media_progress_scanning_count, state.folder.orEmpty(), state.done, state.total)
        else context.getString(R.string.my_media_progress_scanning, state.folder ?: state.library.orEmpty())
    MyMediaWork.Phase.SCRAPING -> context.getString(R.string.my_media_progress_scraping, state.done, state.total)
    MyMediaWork.Phase.CHECKING -> context.getString(R.string.my_media_progress_checking)
    MyMediaWork.Phase.ARTWORK -> context.getString(R.string.my_media_progress_artwork, state.done, state.total)
}
