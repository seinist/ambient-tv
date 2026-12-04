package com.ambient.tv.ui.games

import com.ambient.tv.diagnostics.DiagnosticLevel
import com.ambient.tv.diagnostics.DiagnosticLog
import com.swordfish.libretrodroid.LibretroDroid
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Copies the frontend's warnings and the core's log lines into the diagnostics file while a
 * game runs. Some vendor builds (e.g. OnePlus) never hand an app its own native logcat lines,
 * so without this an exported log shows nothing from the core or the Vulkan/GL frontend.
 *
 * Only active while diagnostics are on; the native side then keeps at most 256 lines between
 * two drains. Per session at most [MAX_LINES] lines are written so a chatty core cannot push
 * everything else out of the rotating log.
 */
internal object GameNativeLogRelay {
    private const val MAX_LINES = 800
    private const val POLL_MS = 1_000L

    @Volatile private var latestSession: Any? = null

    /** Called before the core is created, so its start-up messages are kept as well. */
    fun prepare(session: Any) {
        latestSession = session
        val _ = runCatching { LibretroDroid.setDiagnosticLogCapture(DiagnosticLog.enabled) }
    }

    suspend fun run(session: Any, coreId: String) {
        if (!DiagnosticLog.enabled) return
        var written = 0
        try {
            while (coroutineContext.isActive) {
                delay(POLL_MS)
                written = drain(coreId, written)
            }
        } finally {
            // A following game may already have started capturing: leave its queue alone.
            if (latestSession === session) {
                drain(coreId, written)
                val _ = runCatching { LibretroDroid.setDiagnosticLogCapture(false) }
            }
        }
    }

    private fun drain(coreId: String, alreadyWritten: Int): Int {
        val lines = runCatching { LibretroDroid.drainDiagnosticLog() }.getOrNull() ?: return alreadyWritten
        var written = alreadyWritten
        for (raw in lines) {
            val entry = parseGameNativeLogLine(raw) ?: continue
            if (written == MAX_LINES) {
                DiagnosticLog.warn("games", "Further native log lines of core=$coreId are not recorded (limit $MAX_LINES)")
            }
            written++
            if (written > MAX_LINES) continue
            DiagnosticLog.log(entry.priority, entry.tag, entry.message)
        }
        return written
    }
}

internal data class GameNativeLogEntry(val priority: Int, val tag: String, val message: String)

/** "P|tag|text" from the native queue; tags become short diagnostics tags. */
internal fun parseGameNativeLogLine(raw: String): GameNativeLogEntry? {
    val first = raw.indexOf('|')
    val second = if (first < 0) -1 else raw.indexOf('|', first + 1)
    if (first != 1 || second < 0) return null
    val priority = when (raw[0]) {
        'E' -> DiagnosticLevel.ERROR
        'W' -> DiagnosticLevel.WARN
        'I' -> DiagnosticLevel.INFO
        else -> return null
    }
    val tag = when (val nativeTag = raw.substring(first + 1, second)) {
        "Libretro Core" -> "game-core"
        "libretrodroid" -> "game-frontend"
        else -> nativeTag.ifBlank { "game-frontend" }
    }
    val message = raw.substring(second + 1).trim()
    return if (message.isEmpty()) null else GameNativeLogEntry(priority, tag, message)
}
