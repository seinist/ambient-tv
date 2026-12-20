package com.ambient.tv.ui.player

/** The intended GPU target can be known before it is safe to resize the video surface. */
internal data class Media3SurfaceResolutionPolicy(
    val targetAtDisplayResolution: Boolean,
    /** A requested or retained GPU output owns sizing; the controller also checks the viewport. */
    val fixSurfaceSize: Boolean,
    val targetAtWindowResolution: Boolean = false,
    val targetAtVideoResolution: Boolean = false,
    val sourceSize: Pair<Int, Int>? = null,
    /** The running output may keep WINDOW while the menu still advertises a possible DISPLAY scaler. */
    val bufferTargetMode: VideoRenderTargetMode = when {
        targetAtDisplayResolution -> VideoRenderTargetMode.DISPLAY
        targetAtVideoResolution -> VideoRenderTargetMode.VIDEO
        targetAtWindowResolution -> VideoRenderTargetMode.WINDOW
        else -> VideoRenderTargetMode.UI
    },
) {
    /** Prospective target for scaler availability, including before the first GPU effect. */
    val targetMode: VideoRenderTargetMode get() = when {
        targetAtDisplayResolution -> VideoRenderTargetMode.DISPLAY
        targetAtVideoResolution -> VideoRenderTargetMode.VIDEO
        targetAtWindowResolution -> VideoRenderTargetMode.WINDOW
        else -> VideoRenderTargetMode.UI
    }

    fun fixesBuffer(uiScaled: Boolean): Boolean = fixSurfaceSize && bufferTargetMode.fixesBuffer(uiScaled)
}

/**
 * Resolve scaler availability independently from whether image processing is already enabled.
 * Otherwise a 1080p TV desktop can hide the scaler needed to reach its active 4K output.
 * A direct decoder stays unconstrained until a supported SDR effect path is requested. Media3
 * retains an initialized GPU sink when effects are removed, reduced or fail; that output must
 * still keep its video resolution independent of the UI without re-enabling any effects.
 */
internal fun media3SurfaceResolutionPolicy(
    resolutionKey: String,
    lowEndDevice: Boolean,
    gpuEffectsSupported: Boolean,
    sdrEffectsAllowed: Boolean,
    processingEnabled: Boolean,
    reducedEffects: Boolean,
    effectsFailed: Boolean,
    gpuPipelineInitialized: Boolean = false,
    explicitUpscaler: Boolean = false,
    sourceSize: Pair<Int, Int>? = null,
): Media3SurfaceResolutionPolicy {
    val targetAtDisplayResolution = gpuRenderAtPanelResolution(
        key = resolutionKey,
        gpuOutput = true,
        // Even a low-end device may deliberately choose a physical-panel upscaler.
        lowEndDevice = false,
        userImageProcessing = true,
    )
    val targetMode = gpuRenderTargetMode(resolutionKey, gpuOutput = true,
        atDisplayResolution = targetAtDisplayResolution, followsVideoSize = true)
    val effectsEligible = gpuEffectsSupported && sdrEffectsAllowed && processingEnabled &&
        !reducedEffects && !effectsFailed
    val gpuOutput = gpuPipelineInitialized || effectsEligible
    val resolvedBufferMode = gpuRenderTargetMode(
        resolutionKey = resolutionKey,
        gpuOutput = gpuOutput,
        atDisplayResolution = gpuRenderAtPanelResolution(
            key = resolutionKey,
            gpuOutput = gpuOutput,
            lowEndDevice = lowEndDevice && !(explicitUpscaler && effectsEligible),
            userImageProcessing = effectsEligible,
        ),
        followsVideoSize = true,
    )
    // An empty retained sink should not resample 4K into the Android TV UI's 1080p
    // window (or upscale 720p just to downscale it again). Let the display scale
    // from the native picture resolution. Explicit UI/Panel settings still win.
    val bufferTargetMode = if (gpuPipelineInitialized && !effectsEligible &&
        resolutionKey == com.ambient.tv.data.local.AppPreferences.GPU_RENDER_AUTO &&
        sourceSize != null) VideoRenderTargetMode.VIDEO else resolvedBufferMode
    return Media3SurfaceResolutionPolicy(
        targetAtDisplayResolution = targetAtDisplayResolution,
        fixSurfaceSize = gpuOutput && bufferTargetMode != VideoRenderTargetMode.UI,
        targetAtWindowResolution = targetMode == VideoRenderTargetMode.WINDOW,
        targetAtVideoResolution = targetMode == VideoRenderTargetMode.VIDEO,
        sourceSize = sourceSize,
        bufferTargetMode = bufferTargetMode,
    )
}
