package com.ambient.tv.ui.youtube

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.youtube.SmartTubeEngine
import com.ambient.tv.util.suspendResult
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface YouTubeLocalPreparationEntryPoint {
    fun engine(): SmartTubeEngine
}

/** Stable focus/successor only; cancellation follows focus, navigation and foreground lifecycle.
 * Only local process resources are prepared, not a video response or media bytes.
 */
@Composable
internal fun YouTubeLocalPreparation(
    videoId: String?,
    eligible: Boolean,
    isLive: Boolean = false,
) {
    if (!eligible || videoId.isNullOrBlank()) return
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    LaunchedEffect(owner, context, videoId, isLive) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(400L)
            suspendResult {
                EntryPointAccessors.fromApplication(context, YouTubeLocalPreparationEntryPoint::class.java)
                    .engine().prepareLocalPlaybackCandidate(videoId, isLive)
            }
        }
    }
}
