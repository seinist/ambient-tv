package com.ambient.tv.ui.player

import android.os.SystemClock
import androidx.compose.runtime.*
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope

/** Process-wide timestamp read only by graph draw callbacks, never composition per frame. */
private object StatisticsGraphClock {
    val time = mutableLongStateOf(SystemClock.elapsedRealtime())
    val ticker = StatisticsFrameTicker(
        CoroutineScope(AndroidUiDispatcher.Main),
        SystemClock::elapsedRealtime,
        { withFrameNanos { Unit } },
        { time.longValue = it },
    )
}

@Composable
internal fun rememberStatisticsGraphFrameTime(eligible: Boolean): LongState {
    val frozen = remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    if (!eligible) return frozen
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    if (!state.isAtLeast(Lifecycle.State.RESUMED)) return frozen
    val clock = StatisticsGraphClock
    DisposableEffect(clock) {
        val lease = clock.ticker.acquire()
        onDispose {
            frozen.longValue = clock.time.longValue
            lease.close()
        }
    }
    return clock.time
}
