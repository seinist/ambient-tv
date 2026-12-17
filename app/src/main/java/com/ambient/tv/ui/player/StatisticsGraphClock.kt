package com.ambient.tv.ui.player

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope

/** Process-wide timestamp read only by graph draw callbacks, never composition per frame. */
private class StatisticsGraphClock(minIntervalMs: Long) {
    val time = mutableLongStateOf(SystemClock.elapsedRealtime())
    val ticker = StatisticsFrameTicker(
        CoroutineScope(AndroidUiDispatcher.Main),
        SystemClock::elapsedRealtime,
        { withFrameNanos { } },
        { time.longValue = it },
        minIntervalMs,
    )
}

/** 30 updates a second; reduced devices 10, enough for a graph that moves a few px per second. */
private val fullGraphClock by lazy { StatisticsGraphClock(STATISTICS_GRAPH_FRAME_MS) }
private val reducedGraphClock by lazy { StatisticsGraphClock(STATISTICS_GRAPH_REDUCED_FRAME_MS) }
internal const val STATISTICS_GRAPH_FRAME_MS = 33L
internal const val STATISTICS_GRAPH_REDUCED_FRAME_MS = 100L

@Composable
internal fun rememberStatisticsGraphFrameTime(eligible: Boolean, reduced: Boolean = false): LongState {
    val frozen = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    if (!eligible) return frozen
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    if (!state.isAtLeast(Lifecycle.State.RESUMED)) return frozen
    val clock = if (reduced) reducedGraphClock else fullGraphClock
    DisposableEffect(clock) {
        val lease = clock.ticker.acquire()
        onDispose {
            frozen.longValue = clock.time.longValue
            lease.close()
        }
    }
    return clock.time
}
