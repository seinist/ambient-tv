package com.ambient.tv.data.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import com.ambient.tv.R
import com.ambient.tv.notifications.AppNotice
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.NoticePhase
import timber.log.Timber

/**
 * When the drive the data lives on is removed while the app runs, its databases become
 * unreadable. There is no safe live recovery, so warn once and leave it to the user to plug the
 * drive back in; the next start falls back to internal storage if it stays gone.
 */
object StorageVolumeWatcher {
    fun register(context: Context) {
        if (AppStorage.activeLocation == AppStorage.INTERNAL) return
        val app = context.applicationContext ?: context
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        // Protected system broadcasts, so a non-exported receiver still receives them.
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                app, Receiver(), filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { Timber.tag("storage").w(it, "Could not watch the storage volume") }
    }

    private class Receiver : BroadcastReceiver() {
        @Volatile private var warned = false
        override fun onReceive(context: Context, intent: Intent) {
            val path = intent.data?.let(Uri::getPath) ?: intent.data?.schemeSpecificPart
            if (warned || !AppStorage.onVolume(path)) return
            warned = true
            Timber.tag("storage").w("Data drive removed (%s)", path)
            AppNotifications.post(AppNotice(
                key = "storage-drive-removed",
                message = R.string.storage_drive_removed,
                phase = NoticePhase.FAILED,
                kind = NoticeKind.SETTINGS,
                interruptPlayback = false,
            ))
        }
    }
}
