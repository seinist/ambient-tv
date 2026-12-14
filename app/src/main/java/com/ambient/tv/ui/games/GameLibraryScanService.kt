package com.ambient.tv.ui.games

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
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.notifications.AppNotice
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.NoticePhase
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Keeps an explicit user scan alive outside the Activity. Durable requests are owned by Work. */
@AndroidEntryPoint
class GameLibraryScanService : Service() {
    // Notification texts in a downloaded UI language (language pack); unchanged otherwise.
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.ambient.tv.ui.UiLocaleContext.wrapService(newBase))
    }

    @Inject lateinit var work: GameLibraryWork
    @Inject lateinit var preferences: AppPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private val manager get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.game_library_scan_notification), NotificationManager.IMPORTANCE_LOW))
        val initial = notification(work.progress.value)
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTIFICATION, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIFICATION, initial)
        } catch (error: SecurityException) {
            timber.log.Timber.w(error, "ROM scan foreground notification unavailable")
            stopSelf(startId)
            return START_NOT_STICKY
        } catch (error: IllegalStateException) {
            timber.log.Timber.w(error, "ROM scan foreground notification restricted")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL) work.cancelAll() else work.resumePending()
        if (!observing) {
            observing = true
            scope.launch {
                work.progress.collect { state ->
                    if (!state.scanning && state.queuedScans == 0) {
                        AppNotifications.dismiss(NOTICE)
                        stopSelf()
                    } else {
                        try { manager.notify(NOTIFICATION, notification(state)) }
                        catch (error: SecurityException) { timber.log.Timber.w(error, "ROM scan notification restricted") }
                        if (preferences.gameMetadataOptions.showScanProgress) AppNotifications.post(AppNotice(
                            key = NOTICE, message = R.string.game_library_global_progress,
                            args = listOf(gameLibraryProgressMessage(this@GameLibraryScanService, state)),
                            phase = NoticePhase.WORKING, kind = NoticeKind.LIBRARY, interruptPlayback = false))
                        else AppNotifications.dismiss(NOTICE)
                    }
                    // StateFlow retains the latest count without flooding the notification host.
                    delay(500)
                }
            }
        }
        return START_STICKY
    }

    private fun notification(state: GameLibraryUiState): Notification {
        val cancel = PendingIntent.getService(this, 1, Intent(this, GameLibraryScanService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val launch = packageManager.getLaunchIntentForPackage(packageName)
            ?: packageManager.getLeanbackLaunchIntentForPackage(packageName)
        val content = launch?.let { PendingIntent.getActivity(this, 2, it,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.game_library_scan_notification))
            .setContentText(gameLibraryProgressMessage(this, state))
            .setContentIntent(content)
            .setOnlyAlertOnce(true).setOngoing(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(state.scanDiscovered.coerceAtLeast(0),
                state.scanProcessed.coerceIn(0, state.scanDiscovered.coerceAtLeast(0)), state.scanDiscovered <= 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.game_library_scan_cancel), cancel)
            .build()
    }

    // Android 15+ bounds data-sync foreground time. The durable queue stays intact.
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        AppNotifications.dismiss(NOTICE)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "game_library_scan"
        private const val NOTIFICATION = 48320
        private const val NOTICE = "games:scan"
        private const val ACTION_CANCEL = "com.ambient.tv.games.CANCEL_SCAN"
    }
}
