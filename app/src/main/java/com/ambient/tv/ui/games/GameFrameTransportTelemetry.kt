package com.ambient.tv.ui.games

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class GameFrameTransportSnapshot(
    val vulkanBridgeCopies: Int? = null,
    val softwarePath: Int = 0,
    val directNativeSource: Boolean = false,
)

/** Latest observed transport, scoped to the currently owned playback session. */
internal object GameFrameTransportTelemetry {
    private val current = MutableStateFlow(GameFrameTransportSnapshot())
    val snapshot = current.asStateFlow()
    private var owner: Any? = null

    @Synchronized fun begin(token: Any) {
        owner = token
        current.value = GameFrameTransportSnapshot()
    }

    @Synchronized fun publish(token: Any, value: GameFrameTransportSnapshot) {
        if (owner === token) current.value = value
    }

    @Synchronized fun clear(token: Any) {
        if (owner === token) {
            owner = null
            current.value = GameFrameTransportSnapshot()
        }
    }
}
