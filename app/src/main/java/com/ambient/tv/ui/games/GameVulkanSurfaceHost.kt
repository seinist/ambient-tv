package com.ambient.tv.ui.games

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ambient.tv.ui.player.backend.SURFACE_DETACH_WAIT_MS
import com.ambient.tv.util.runBestEffort
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A separate real Android Vulkan WSI Surface, initially only 1x1 in the UI.
 *
 * The GLSurfaceView keeps ownership of emulation, touch, input and the GLES
 * fallback. Vulkan can be shown fullscreen ONLY after the tiny diagnostic has
 * actually presented SDR frames and the user explicitly requests fullscreen.
 * The media-overlay layer stays below the window's Compose OSD, never on top
 * of the entire window. Its Z order is chosen before window attachment.
 *
 * All native Vulkan calls are serialized through RetroViewPort.queueEvent.
 */
internal class GameVulkanSurfaceHost(
    context: Context,
    private val retro: RetroViewPort,
    private val outputTransfer: GameVulkanTransferMode,
    private val vulkanCore: Boolean,
    private val onFormats: (GameVulkanSurfaceFormats) -> Unit,
    private val onNativeStatus: (GameVulkanSdrStatus) -> Unit,
    private val onFullscreenLost: () -> Unit,
    private val onDiagnosticLost: () -> Unit,
) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var activeSurface: Surface? = null
    @Volatile private var generation = 0L
    // Surface callbacks, unlike settings updates, invalidate actual native window ownership.
    @Volatile private var surfaceRevision = 0L
    // Unlike a resize, destruction/recreation invalidates all format
    // measurements, even if Android recycles the Surface wrapper object.
    @Volatile private var windowRevision = 0L
    // A re-enabled diagnostic must attach even if a previous detach never ran.
    @Volatile private var diagnosticRevision = 0L
    @Volatile private var probeSerial = 0L
    @Volatile private var windowRetirementRevision = 0L
    private val surfaceWork = GameVulkanSurfaceWork<GameHdrDisplayCapabilities>()
    private val fullscreenRequests = GameVulkanFullscreenRequests()
    private val fullscreenGateFailures = GameVulkanGateFailureBarrier()
    @Volatile private var disposed = false
    // A rejected retirement may retain a live native window.
    @Volatile private var nativeAttached = false
    @Volatile private var nativeSdrDiagnostic = false
    // UI thread: a disabled diagnostic may still have queued/in-flight
    // GL attachment work. Keep destruction's retirement obligation for
    // the lifetime of this host, not just while the toggle is enabled.
    private var nativeDiagnosticEverEnabled = false
    @Volatile private var nativeIntegerScaling = false
    @Volatile private var nativeIntegerScalingAuto = false
    @Volatile private var nativeShaderPreset = ""
    @Volatile private var softwareNormalizerPreset = ""
    // A previous preset's presenting status is not evidence for the next one.
    @Volatile private var presetRevision = 0L
    private val presentationEvidence = GameVulkanPresentationEvidence()

    private fun evidenceKey(): GameVulkanPresentationEvidence.Key? =
        if (disposed || !nativeSdrDiagnostic || activeSurface?.isValid != true ||
            !surfaceMatchesMode) null
        else GameVulkanPresentationEvidence.Key(generation, surfaceRevision, presetRevision)

    fun readNativeStatus(): GameVulkanSdrStatus {
        if (!disposed && nativeSdrDiagnostic && !surfaceMatchesMode)
            return GameVulkanSdrStatus(1)
        if (fullscreenGateFailures.blocked() && evidenceKey() != null)
            return GameVulkanSdrStatus(9)
        val status = presentationEvidence.read(::evidenceKey) {
            RetroCoreRuntime.core.getNativeSdrVulkanStatus()
        }
        // A queue rejection on the UI thread or a driver exception on
        // the GL thread may arrive while native status is being read.
        return if (fullscreenGateFailures.blocked() && evidenceKey() != null)
            GameVulkanSdrStatus(9) else status
    }

    private fun confirmed(status: GameVulkanSdrStatus): Boolean =
        !fullscreenGateFailures.blocked() &&
            GameVulkanTransferGate.frameConfirmed(outputTransfer, status) &&
            (nativeShaderPreset.isEmpty() || status.shaderPresenting) &&
            presentationEvidence.isAccepted(evidenceKey())
    // Never treat a manual PQ/HLG selection as core source evidence.
    @Volatile private var confirmedCoreTransfer: GameVulkanTransferMode? = null

    @Volatile private var canProbe = false
    @Volatile private var displayHdr = GameHdrDisplayCapabilities()
    @Volatile private var fullscreenRequested = false
    @Volatile private var fullscreenVisible = false
    @Volatile private var fullscreenSurfaceReady = false
    @Volatile private var surfaceMatchesMode = false
    private val surfaceWatchdog = GameVulkanSurfaceWatchdog()
    private var watchdogTimeout: Runnable? = null
    private var lastStatus = GameVulkanSdrStatus()
    private var lastObservedHdrKey: GameVulkanPresentationEvidence.Key? = null

    private val probeSurface = SurfaceView(context).apply {
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        // Above RetroViewPort's Surface, but below the Activity/Compose window.
        // setZOrderOnTop(true) would hide OSD, so never use it here.
        setZOrderMediaOverlay(true)
        holder.setFixedSize(16, 16)
    }

    init {
        // The regular view hierarchy keeps touch with the fullscreen RetroViewPort.
        addView(probeSurface, LayoutParams(1, 1, Gravity.BOTTOM or Gravity.END))
        addView(retro.surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        probeSurface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (disposed) return
                windowRevision++
                windowRetirementRevision++
                surfaceRevision++
                generation++
                fullscreenSurfaceReady = false
                surfaceMatchesMode = false
                setNativeFullscreenGate(false)
                activeSurface = holder.surface
                refreshSurfaceWatchdog()
                onNativeStatus(readNativeStatus())
                tryProbe()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (disposed) return
                // Resize revokes the old presentation before another frame may
                // skip GLES. The tiny capability probe never qualifies.
                if (activeSurface !== holder.surface) {
                    windowRevision++
                    windowRetirementRevision++
                }
                surfaceRevision++
                generation++
                surfaceMatchesMode = GameVulkanSurfaceWatchdog.matchesMode(fullscreenVisible, width, height)
                fullscreenSurfaceReady = fullscreenVisible && surfaceMatchesMode
                setNativeFullscreenGate(false)
                activeSurface = holder.surface
                refreshSurfaceWatchdog()
                onNativeStatus(readNativeStatus())
                tryProbe()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (disposed) return
                windowRevision++
                windowRetirementRevision++
                surfaceRevision++
                generation++
                fullscreenSurfaceReady = false
                surfaceMatchesMode = false
                setNativeFullscreenGate(false)
                activeSurface = null
                refreshSurfaceWatchdog()
                awaitNativeDetach()
                onFormats(GameVulkanSurfaceFormats())
                onNativeStatus(GameVulkanSdrStatus())
                // A view resize itself can destroy/recreate Surface. Only an
                // explicit native failure or a watchdog timeout demotes fullscreen.
            }
        })
    }

    fun coreReady() {
        canProbe = true
        tryProbe()
    }

    /**
     * The surface that currently shows the game, as Compose state: handheld ambient fill must
     * follow a switch to native Vulkan WSI, where GLES may skip drawing its own surface.
     */
    private var presentation by mutableStateOf<SurfaceView>(retro.surface)

    /** Sample the actual presentation for handheld ambient fill, including native Vulkan WSI. */
    fun presentationSurface(): SurfaceView = presentation

    /**
     * UI eligibility uses the confirmed full-size surface only. A 16px diagnostic,
     * a requested swapchain or a stale result from a previous preset is not output.
     * Reuse the game's existing status sample rather than issue a second JNI query.
     */
    fun confirmedUiHdrTransfer(): GameVulkanTransferMode? =
        outputTransfer.takeIf {
            !disposed && isAttachedToWindow && isShown && fullscreenRequested &&
                fullscreenVisible && fullscreenSurfaceReady && presentation === probeSurface &&
                activeSurface?.isValid == true && confirmedCoreTransfer == outputTransfer &&
                outputTransfer != GameVulkanTransferMode.SDR &&
                isCurrentGameHdrObservation(lastObservedHdrKey, evidenceKey()) && confirmed(lastStatus)
        }

    fun updateDisplayHdr(info: GameHdrDisplayCapabilities) {
        if (disposed || displayHdr == info) return
        displayHdr = info
        val hdrStillSupported = when (outputTransfer) {
            GameVulkanTransferMode.SDR -> true
            GameVulkanTransferMode.PQ_BT2020 -> info.hdr10
            GameVulkanTransferMode.HLG_BT2020 -> info.hlg
            GameVulkanTransferMode.SCRGB_LINEAR -> info.hdr10 || info.hlg
        }
        if (!hdrStillSupported && nativeSdrDiagnostic) {
            setNativeSdrDiagnostic(false)
            onFullscreenLost()
            onDiagnosticLost()
        }
        tryProbe() // Re-query capabilities from the current Android display mode.
    }

    /** A known bundled Slang preset, or empty for the fast raw-Pixel output. */
    fun updateShaderPreset(path: String?, normalizer: String? = null) {
        val selected = path.orEmpty()
        val normalization = normalizer.orEmpty()
        if (disposed || (nativeShaderPreset == selected && softwareNormalizerPreset == normalization)) return
        presetRevision++
        generation++
        nativeShaderPreset = selected
        softwareNormalizerPreset = normalization
        // Revoke both a visible surface and a previously armed promotion.
        // A new preset requires fresh proof and an explicit fullscreen choice.
        val wasRequested = fullscreenRequested || fullscreenVisible
        fullscreenRequested = false
        demoteToProbe()
        if (wasRequested) onFullscreenLost()
        lastStatus = GameVulkanSdrStatus(1)
        onNativeStatus(lastStatus)
        if (canProbe) {
            // The GL thread is the sole owner of Vulkan devices, swapchains and
            // librashader history. tryProbe serializes setPreset before setSurface.
            tryProbe()
        }
    }

    /** Invalid/changed source evidence tears down an active experimental HDR surface. */
    /** Follow the ordinary picture setting without recreating the Vulkan window. */
    fun updateIntegerScaling(mode: com.ambient.tv.games.GameIntegerScaling) {
        val auto = mode == com.ambient.tv.games.GameIntegerScaling.AUTO
        if (disposed || (nativeIntegerScaling == mode.enabled && nativeIntegerScalingAuto == auto)) return
        nativeIntegerScaling = mode.enabled
        nativeIntegerScalingAuto = auto
        if (canProbe) runBestEffort {
            retro.queueEvent {
                if (!disposed) {
                    RetroCoreRuntime.core.setNativeVulkanIntegerScalingAuto(nativeIntegerScalingAuto)
                    RetroCoreRuntime.core.setNativeVulkanIntegerScaling(nativeIntegerScaling)
                }
            }
        }
    }

    fun updateSourceContract(transfer: GameVulkanTransferMode?) {
        if (disposed || confirmedCoreTransfer == transfer) return
        val transition = GameVulkanTransferGate.sourceTransition(
            nativeSdrDiagnostic, outputTransfer, vulkanCore, confirmedCoreTransfer, transfer,
        )
        // Revoke the old generation before publishing the new source code.
        // A queued GL event must not reuse the previous presentation proof.
        if (transition == GameVulkanTransferGate.SourceTransition.RESET_PRESENTATION ||
            transition == GameVulkanTransferGate.SourceTransition.DISABLE_DIAGNOSTIC) generation++
        confirmedCoreTransfer = transfer
        when (transition) {
            GameVulkanTransferGate.SourceTransition.NONE -> Unit
            GameVulkanTransferGate.SourceTransition.DISABLE_DIAGNOSTIC -> {
                setNativeSdrDiagnostic(false)
                onDiagnosticLost()
            }
            GameVulkanTransferGate.SourceTransition.REPROBE -> tryProbe()
            GameVulkanTransferGate.SourceTransition.RESET_PRESENTATION -> {
                val wasRequested = fullscreenRequested || fullscreenVisible
                fullscreenRequested = false
                // Retire on the GL thread before the next probe attaches.
                // Keep the request pending if the native detach is rejected.
                windowRetirementRevision++
                demoteToProbe()
                if (wasRequested) onFullscreenLost()
                lastStatus = GameVulkanSdrStatus(1)
                onNativeStatus(lastStatus)
                tryProbe()
            }
        }
    }

    fun setNativeSdrDiagnostic(enabled: Boolean) {
        if (nativeSdrDiagnostic == enabled || disposed) return
        if (enabled && outputTransfer != GameVulkanTransferMode.SDR &&
            confirmedCoreTransfer != outputTransfer) {
            onDiagnosticLost()
            return
        }
        // Invalidate any queued GL probe/attachment from the previous mode
        // before exposing a newly enabled diagnostic.
        generation++
        diagnosticRevision++
        if (enabled) nativeDiagnosticEverEnabled = true
        nativeSdrDiagnostic = enabled
        if (!enabled) {
            windowRetirementRevision++
            setFullscreenRequested(false)
            detachNativeSdrSurface()
            onNativeStatus(GameVulkanSdrStatus())
        } else {
            tryProbe()
        }
    }

    /** Must be requested on the UI thread; never auto-promote based on display HDR support. */
    fun setFullscreenRequested(enabled: Boolean) {
        if (disposed) return
        if (!enabled) {
            fullscreenRequested = false
            demoteToProbe()
            return
        }
        if (!nativeSdrDiagnostic || !canProbe) return
        fullscreenRequested = true
        val status = readNativeStatus()
        if (confirmed(status)) {
            lastStatus = status
            promoteToFullscreen()
        }
    }

    fun observeNativeStatus(@Suppress("UNUSED_PARAMETER") observed: GameVulkanSdrStatus) {
        // Any delayed observation (including OFF/fallback) belongs to its old
        // generation. Read current acknowledged evidence for every phase.
        val observedKey = evidenceKey()
        val status = readNativeStatus()
        val frameConfirmed = confirmed(status)
        lastObservedHdrKey = observedKey.takeIf { frameConfirmed && it == evidenceKey() }
        val lostPresentation = surfaceWatchdog.observeConfirmation(frameConfirmed)
        lastStatus = status
        if (fullscreenVisible && (GameVulkanFullscreenPolicy.mustFallback(status) ||
                (status.phase == GameVulkanSdrStatus.Phase.PRESENTING && !confirmed(status)))) {
            fullscreenRequested = false
            demoteToProbe()
            onFullscreenLost()
        } else if (fullscreenVisible) {
            // A stalled acquire or a native context reset can revoke presentation
            // without any Android Surface callback. Start one bounded recovery
            // window, not a new timeout on every unsuccessful status poll.
            if (lostPresentation) refreshSurfaceWatchdog()
            presentation = if (frameConfirmed && fullscreenSurfaceReady) probeSurface else retro.surface
        } else if (fullscreenRequested && frameConfirmed) {
            promoteToFullscreen()
        }
        setNativeFullscreenGate(GameVulkanFullscreenPolicy.canSkipGles(
            fullscreenRequested, fullscreenVisible, fullscreenSurfaceReady && confirmed(lastStatus), lastStatus, outputTransfer,
        ), statusPoll = true)
    }

    private fun promoteToFullscreen() {
        if (fullscreenVisible || disposed || !nativeSdrDiagnostic ||
            !confirmed(lastStatus)) return
        if (!setNativeFullscreenGate(false)) return
        fullscreenSurfaceReady = false
        surfaceMatchesMode = false
        generation++
        fullscreenVisible = true
        presentation = retro.surface // ambient fill follows confirmed output, not layout intent
        refreshSurfaceWatchdog()
        // Trigger a real Surface resize and Vulkan swapchain recreation.
        // Compose overlays remain visible; RetroViewPort still receives input.
        probeSurface.holder.setSizeFromLayout()
        probeSurface.layoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        lastStatus = GameVulkanSdrStatus(1)
        // Do not carry a "PRESENTING" badge from the old 16px swapchain into
        // the newly resized fullscreen surface before its first native frame.
        onNativeStatus(lastStatus)
    }

    private fun clearSurfaceWatchdogTimeout() {
        watchdogTimeout?.let { main.removeCallbacks(it) }
        watchdogTimeout = null
    }

    private fun refreshSurfaceWatchdog() {
        clearSurfaceWatchdogTimeout()
        val attempt = surfaceWatchdog.advance()
        if (!fullscreenVisible || disposed) return
        val timeout = Runnable {
            watchdogTimeout = null
            if (surfaceWatchdog.timeoutExpired(attempt, !disposed && fullscreenVisible,
                    fullscreenSurfaceReady && confirmed(readNativeStatus()))) {
                fullscreenRequested = false
                demoteToProbe()
                onFullscreenLost()
            }
        }
        watchdogTimeout = timeout
        main.postDelayed(timeout, 5000L)
    }

    private fun demoteToProbe() {
        clearSurfaceWatchdogTimeout()
        setNativeFullscreenGate(false)
        fullscreenSurfaceReady = false
        if (!fullscreenVisible) return
        surfaceMatchesMode = false
        fullscreenVisible = false
        presentation = retro.surface
        generation++
        surfaceWatchdog.advance()
        probeSurface.holder.setFixedSize(16, 16)
        probeSurface.layoutParams = LayoutParams(1, 1, Gravity.BOTTOM or Gravity.END)
    }

    /** Only the GL thread may retire the actual native window. */
    private fun retireNativeAttachment(): Boolean {
        presentationEvidence.revokeAccepted()
        // A rejected detach cannot prove absence of ownership, even if
        // the prior bookkeeping was false.
        nativeAttached = true
        val retired = surfaceWork.retireAttachment(
            disableFullscreen = { RetroCoreRuntime.core.setNativeVulkanFullscreenActive(false) },
            detach = { RetroCoreRuntime.core.setNativeSdrVulkanSurface(null) },
        )
        nativeAttached = !retired
        if (!retired) Timber.w("Native Vulkan window retirement was rejected")
        return retired
    }

    private fun detachNativeSdrSurface(): CountDownLatch? {
        if (!canProbe) return null
        val done = CountDownLatch(1)
        return runCatching { retro.queueEvent {
            try {
                retireNativeAttachment()
            } finally {
                done.countDown()
            }
        } }.map { done }.getOrNull()
    }

    private fun awaitNativeDetach() {
        if (!canProbe) return
        if (!nativeDiagnosticEverEnabled && !nativeAttached) return
        val done = detachNativeSdrSurface()
        val retired = done != null && runCatching {
            done.await(SURFACE_DETACH_WAIT_MS, TimeUnit.MILLISECONDS)
        }.getOrDefault(false) && !nativeAttached
        if (!retired) Timber.w("Native Vulkan WSI retirement not confirmed after %d ms",
            SURFACE_DETACH_WAIT_MS)
    }

    private fun setNativeFullscreenGate(enabled: Boolean, statusPoll: Boolean = false): Boolean {
        if (!canProbe) return false
        val admission = fullscreenGateFailures.admit(enabled)
        val ticket = fullscreenRequests.request(generation, admission.enable, statusPoll) ?: return true
        return runCatching { retro.queueEvent {
            if (!fullscreenRequests.begin(ticket)) return@queueEvent
            // The native backend additionally checks success of the exact frame
            // being rendered. A delayed UI status never suppresses a failed frame.
            val applied = presentationEvidence.applyFullscreenGate(
                current = ::evidenceKey,
                apply = {
                    RetroCoreRuntime.core.setNativeVulkanFullscreenActive(
                        ticket.enable && !disposed && ticket.generation == generation && nativeSdrDiagnostic &&
                            fullscreenRequested && fullscreenVisible && fullscreenSurfaceReady &&
                            confirmed(readNativeStatus()),
                    )
                },
                retire = ::retireNativeAttachment,
            )
            if (applied) {
                fullscreenGateFailures.completed(admission)
            } else {
                fullscreenGateFailures.failed()
                Timber.w("Native Vulkan fullscreen gate failed; presentation proof revoked")
                main.post {
                    if (!disposed) onNativeStatus(readNativeStatus())
                }
            }
        } }.onFailure {
            fullscreenRequests.enqueueFailed(ticket)
            if (!ticket.enable) {
                fullscreenGateFailures.failed()
                Timber.w(it, "Native Vulkan fullscreen disable could not be queued")
            }
        }.isSuccess
    }

    private fun tryProbe() {
        if (!canProbe || disposed) return
        val surface = activeSurface?.takeIf { it.isValid } ?: return
        val token = generation
        val revision = surfaceRevision
        val window = windowRevision
        val diagnostic = diagnosticRevision
        val retirement = windowRetirementRevision
        val serial = ++probeSerial
        val caps = displayHdr
        val shaderRevision = presetRevision
        val shaderPath = nativeShaderPreset
        val normalizerPath = softwareNormalizerPreset
        val key = GameVulkanPresentationEvidence.Key(token, revision, shaderRevision)
        fun current() = !disposed && serial == probeSerial && token == generation &&
            revision == surfaceRevision && window == windowRevision && activeSurface === surface && surface.isValid
        runCatching {
            retro.queueEvent {
                // Coalesce superseded probes while preserving the GL FIFO lifecycle boundary.
                // A real SurfaceChanged is a new revision even if Android reuses its object.
                if (!current()) return@queueEvent
                // A failed native detach may still own the old WSI
                // surface. Do not query or attach it as the new source.
                if (!surfaceWork.retireForSourceRevision(
                        retirement, nativeAttached, ::retireNativeAttachment)) {
                    // Even a superseded metadata poll may have attempted
                    // native retirement for this same generation. Revoke
                    // its positive proof immediately, not only when latest.
                    presentationEvidence.finishAttempt(key, evidenceKey(), current(), false)
                    main.post {
                        if (current()) {
                            onFormats(GameVulkanSurfaceFormats())
                            onNativeStatus(readNativeStatus())
                        }
                    }
                    return@queueEvent
                }
                if (!current()) return@queueEvent
                var bits = surfaceWork.cachedFormats(revision, caps, window) ?: runCatching {
                    val eotfs = if (caps.hdr10 || caps.hlg || caps.hdr10Plus || caps.dolbyVision) {
                        1 or (if (caps.hdr10) 2 else 0) or (if (caps.hlg) 4 else 0)
                    } else 0
                    RetroCoreRuntime.core.setHdrDisplayInfo(
                        caps.peakNits ?: 0f,
                        caps.averageNits ?: 0f,
                        caps.minimumNits ?: 0f,
                        eotfs,
                    )
                    surfaceWork.rememberFormats(revision, caps,
                        RetroCoreRuntime.core.probeVulkanSurfaceFormats(surface), window)
                }.getOrDefault(0)
                if (nativeSdrDiagnostic && surfaceMatchesMode && current()) {
                    val accepted = runCatching {
                        val attach = surfaceWork.needsAttachment(revision, diagnostic, window) ||
                            RetroCoreRuntime.core.getNativeSdrVulkanStatus() and 1 == 0
                        if (attach) {
                            presentationEvidence.revokeAccepted()
                            RetroCoreRuntime.core.setNativeVulkanFullscreenActive(false)
                        }
                        // The setters retain native compatibility/retirement checks. A
                        // shader, scaling or metadata change is not itself a new window.
                        GameVulkanTransferGate.probeCoreSourceTransfer(vulkanCore, confirmedCoreTransfer)
                            ?.let(RetroCoreRuntime.core::setNativeVulkanCoreSourceTransfer)
                        RetroCoreRuntime.core.setNativeVulkanIntegerScalingAuto(nativeIntegerScalingAuto)
                        RetroCoreRuntime.core.setNativeVulkanIntegerScaling(nativeIntegerScaling)
                        RetroCoreRuntime.core.setNativeVulkanOutputTransfer(outputTransfer.nativeCode)
                        if (!RetroCoreRuntime.core.setSoftwareVulkanNormalizerPreset(normalizerPath) ||
                            !RetroCoreRuntime.core.setNativeVulkanShaderPreset(shaderPath) || !current()) {
                            false
                        } else if (attach) {
                            // A failed replacement can retain the old window.
                            nativeAttached = true
                            val attached = RetroCoreRuntime.core.setNativeSdrVulkanSurface(surface)
                            if (attached) surfaceWork.attached(revision, diagnostic, window)
                            else surfaceWork.detached()
                            attached
                        } else {
                            true
                        }
                    }.getOrDefault(false)
                    val latest = current()
                    if (presentationEvidence.finishAttempt(key, evidenceKey(), latest, accepted)) {
                        // JNI may have changed native ownership even when a newer
                        // Surface or probe superseded this operation during the call.
                        // Retire before the next queued GL operation can attach.
                        // A rejected retirement must not publish capabilities
                        // from the window that may still be owned natively.
                        if (!retireNativeAttachment()) bits = 0
                    }
                }
                main.post {
                    if (current()) {
                        onFormats(GameVulkanSurfaceFormats(bits))
                        onNativeStatus(readNativeStatus())
                    }
                }
            }
        }.onFailure {
            if (current() && evidenceKey() == key) presentationEvidence.record(key, false)
            onFormats(GameVulkanSurfaceFormats())
            onNativeStatus(readNativeStatus())
        }
    }

    fun dispose() {
        if (disposed) return
        fullscreenRequested = false
        demoteToProbe()
        disposed = true
        activeSurface = null
        generation++
        surfaceWatchdog.advance()
        awaitNativeDetach()
    }
}
