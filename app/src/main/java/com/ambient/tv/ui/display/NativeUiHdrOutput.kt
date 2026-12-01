package com.ambient.tv.ui.display

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/** Actual producer transfer class; scRGB is not mislabeled as PQ or HLG. */
internal enum class NativeUiHdrTransfer { PQ, HLG, SCRGB }

/** An independent native presenter owns its own buffers and never accepts UI conversion requests. */
internal class NativeUiHdrLease(val output: () -> NativeUiHdrTransfer?)

@Composable
internal fun RegisterNativeUiHdrOutput(active: Boolean, output: () -> NativeUiHdrTransfer?) {
    val host = LocalUiHdrState.current
    val current = rememberUpdatedState(output)
    val lease = remember { NativeUiHdrLease { current.value() } }
    DisposableEffect(host, lease, active) {
        if (active) host?.attachNative(lease)
        onDispose { if (active) host?.detachNative(lease) }
    }
}
