package com.ambient.tv.diagnostics

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import com.ambient.tv.util.runBestEffort
import java.util.concurrent.Executors

/**
 * System conditions that explain stutter and process deaths: thermal throttling and memory
 * pressure. The shared thermal event can also be delivered to an independent admission
 * policy. Diagnostic output itself remains optional and does not control that policy.
 */
internal object SystemConditionLog {
    // Memory queries are binder calls: keep them off the caller's (often main) thread.
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SystemConditionLog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    @Volatile private var appContext: Context? = null
    // Accessed only by the existing diagnostic worker. Avoid repeated costly process
    // accounting in a burst of memory callbacks, without suppressing the warnings.
    private var lastPssSampleMs: Long? = null

    fun start(context: Context, onThermalStatus: (Int) -> Unit) {
        val app = context.applicationContext
        appContext = app
        if (Build.VERSION.SDK_INT < 29) return
        runBestEffort {
            val power = app.getSystemService(PowerManager::class.java) ?: return@runBestEffort
            // Android reports the current status on registration, then every change.
            power.addThermalStatusListener(worker) { status ->
                onThermalStatus(status)
                if (!DiagnosticLog.enabled) return@addThermalStatusListener
                val headroom = if (Build.VERSION.SDK_INT >= 30) runCatching { power.getThermalHeadroom(10) }.getOrNull() else null
                DiagnosticLog.log(if (status >= PowerManager.THERMAL_STATUS_SEVERE) DiagnosticLevel.WARN else DiagnosticLevel.INFO,
                    "system", thermalLogLine(status, headroom), deduplicate = false)
            }
        }
    }

    /** From Application.onTrimMemory. */
    fun trimMemory(level: Int) {
        if (!DiagnosticLog.enabled) return
        val app = appContext ?: return
        runBestEffort {
            worker.execute {
                runBestEffort {
                    val runtime = Runtime.getRuntime()
                    val info = ActivityManager.MemoryInfo()
                    app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                    // Only a detailed, event-triggered sample. PSS already includes shared
                    // proportional pages and graphics accounted by the OS; never add heap
                    // counters to it. Drivers may not report graphics separately.
                    val process = if (DiagnosticLog.verbose) {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (lastPssSampleMs?.let { now - it >= 5_000L } != false) {
                            lastPssSampleMs = now
                            runCatching { Debug.MemoryInfo().also(Debug::getMemoryInfo) }.getOrNull()
                        } else null
                    } else {
                        lastPssSampleMs = null
                        null
                    }
                    DiagnosticLog.log(if (level >= TRIM_RUNNING_CRITICAL &&
                        level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) DiagnosticLevel.WARN else DiagnosticLevel.INFO,
                        "system", memoryTrimLogLine(level,
                            javaUsedMb = (runtime.totalMemory() - runtime.freeMemory()) shr 20, javaMaxMb = runtime.maxMemory() shr 20,
                            nativeMb = Debug.getNativeHeapAllocatedSize() shr 20,
                            systemAvailMb = info.availMem shr 20, systemTotalMb = info.totalMem shr 20, systemLow = info.lowMemory,
                            processPssKiB = process?.totalPss?.toLong()?.takeIf { it > 0 },
                            graphicsEstimateKiB = process?.let {
                                if (Build.VERSION.SDK_INT >= 23) it.getMemoryStat("summary.graphics")?.toLongOrNull()?.takeIf { kib -> kib > 0 }
                                else null
                            }),
                        deduplicate = false)
                }
            }
        }
    }
}

internal fun thermalStatusName(status: Int): String = when (status) {
    0 -> "none"
    1 -> "light"
    2 -> "moderate"
    3 -> "severe"
    4 -> "critical"
    5 -> "emergency"
    6 -> "shutdown"
    else -> "status$status"
}

internal fun thermalLogLine(status: Int, headroom: Float?): String =
    "Thermal status=${thermalStatusName(status)}" +
        (headroom?.takeIf { it.isFinite() }?.let { " headroom_10s=" + String.format(java.util.Locale.ROOT, "%.2f", it) } ?: "")

internal fun trimLevelName(level: Int): String = when (level) {
    5 -> "running_moderate"
    10 -> "running_low"
    15 -> "running_critical"
    20 -> "ui_hidden"
    40 -> "background"
    60 -> "moderate"
    80 -> "complete"
    else -> "level$level"
}

internal fun memoryTrimLogLine(level: Int, javaUsedMb: Long, javaMaxMb: Long, nativeMb: Long,
                               systemAvailMb: Long, systemTotalMb: Long, systemLow: Boolean,
                               processPssKiB: Long? = null, graphicsEstimateKiB: Long? = null): String =
    "Memory trim level=${trimLevelName(level)} java=$javaUsedMb/$javaMaxMb MB native=$nativeMb MB" +
        " system_avail=$systemAvailMb/$systemTotalMb MB low=$systemLow" +
        (processPssKiB?.let { " process_pss_kib=$it" } ?: "") +
        (graphicsEstimateKiB?.let { " graphics_estimate_kib=$it" } ?: "")

internal fun exitReasonName(reason: Int): String = when (reason) {
    0 -> "unknown"
    1 -> "exit_self"
    2 -> "signaled"
    3 -> "low_memory"
    4 -> "crash"
    5 -> "crash_native"
    6 -> "anr"
    7 -> "initialization_failure"
    8 -> "permission_change"
    9 -> "excessive_resource_usage"
    10 -> "user_requested"
    11 -> "user_stopped"
    12 -> "dependency_died"
    13 -> "other"
    14 -> "freezer"
    15 -> "package_state_change"
    16 -> "package_updated"
    else -> "reason$reason"
}

/** One line per earlier process end, as ApplicationExitInfo reports it. */
internal fun processExitLogLine(timestampMs: Long, reason: Int, status: Int, importance: Int, pssKb: Long, rssKb: Long,
                                processName: String?, description: String?): String {
    val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(timestampMs))
    return "Earlier process end at $time reason=${exitReasonName(reason)} status=$status importance=$importance" +
        " pss=${pssKb shr 10} MB rss=${rssKb shr 10} MB process=${processName.orEmpty()}" +
        (description?.takeIf { it.isNotBlank() }?.let { " description=" + it.replace('\n', ' ').take(300) } ?: "")
}

// Android 14+ no longer delivers this level; older TVs still do, so the check stays.
@Suppress("DEPRECATION")
private const val TRIM_RUNNING_CRITICAL = ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
