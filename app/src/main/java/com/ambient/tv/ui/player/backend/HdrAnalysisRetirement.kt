package com.ambient.tv.ui.player.backend

/** A completed release proves retirement even if stop threw an ordinary
 * exception. A timed-out/interrupted stop may still own the codec:
 * do not start a second native operation against it. */
internal fun retireHdrAnalysisCodec(
    stop: (() -> Unit)?,
    release: () -> Unit,
    onStopFailure: (Exception) -> Unit = {},
) {
    try { stop?.invoke() }
    catch (failure: java.util.concurrent.TimeoutException) { throw failure }
    catch (failure: InterruptedException) { throw failure }
    catch (failure: Exception) { onStopFailure(failure) }
    release()
}
