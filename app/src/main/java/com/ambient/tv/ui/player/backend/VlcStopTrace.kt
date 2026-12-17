package com.ambient.tv.ui.player.backend

import android.content.Context
import com.ambient.tv.diagnostics.redactDiagnostic
import java.util.concurrent.TimeUnit

/**
 * Evidence for a VLC native stop that does not finish (MediaTek TVs). libVLC decides its log level
 * when an instance is created and libvlcjni has no Java log listener, so a hang cannot switch on
 * detailed logging for the stop that hangs. Instead a hang arms the next few VLC players of this
 * device: their instances log in full (libVLC's own Android logger, to logcat), and a further hang
 * copies libVLC's recent lines into its incident report, which survives without the optional log.
 * Without a hang nothing changes: release players keep libVLC's quiet default.
 */
internal object VlcStopTrace {
    /** Players created with full libVLC logging after a hang. */
    const val SESSIONS = 3
    /** libVLC lines copied into an incident report (the end of the stop and what led to it). */
    const val INCIDENT_LINES = 400
    private const val PREFERENCES = "vlc_diagnostics"
    private const val KEY_SESSIONS = "verbose_sessions"

    @Volatile private var appContext: Context? = null

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** Called for every new player: true while sessions armed by a hang remain (each call uses one). */
    @Synchronized
    fun takeVerboseSession(context: Context): Boolean {
        appContext = context.applicationContext
        val prefs = preferences(context)
        val left = prefs.getInt(KEY_SESSIONS, 0)
        if (left <= 0) return false
        prefs.edit().putInt(KEY_SESSIONS, left - 1).apply()
        timber.log.Timber.i("VLC diagnostics: full libVLC log for this player (%d more after it)", left - 1)
        return true
    }

    /** A native stop or release hung: the next [SESSIONS] players log in full. */
    @Synchronized
    fun armAfterHang() {
        val context = appContext ?: return
        preferences(context).edit().putInt(KEY_SESSIONS, SESSIONS).apply()
    }

    /** libVLC's recent lines from this app's logcat (an app reads only its own), credentials removed. */
    fun recentNativeLines(limit: Int = INCIDENT_LINES): String? = runCatching {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "6000").redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().useLines { sequence ->
            sequence.filter(::isLibVlcLine).toList().takeLast(limit)
        }
        process.waitFor(5, TimeUnit.SECONDS)
        lines.joinToString("\n") { redactDiagnostic(it) }.ifBlank { null }
    }.getOrNull()

    /** threadtime: "MM-DD HH:MM:SS.mmm PID TID L TAG: message"; libVLC logs under tags starting with "VLC". */
    internal fun isLibVlcLine(line: String): Boolean = LIBVLC_TAG.containsMatchIn(line)

    private val LIBVLC_TAG = Regex("""^\S+\s+\S+\s+\d+\s+\d+\s+[VDIWEF]\s+VLC[^:]*:""")
}
