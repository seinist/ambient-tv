package com.ambient.tv.ui.player

import androidx.compose.runtime.compositionLocalOf

/** Dedicated engines can compile independently of the statistics host. The host supplies
 * a per-card selection when available; the previous engine's detail levels remain valid. */
internal val LocalStatisticsEngineMetricFilter = compositionLocalOf<(String) -> Boolean> { { true } }
internal val LocalStatisticsEngineIssuesOnly = compositionLocalOf { false }
