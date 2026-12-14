package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.player.startForegroundServiceSafely
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Stop-crash fixes: VLC post-release guards, MPV surface detach ordering, service start guard. */
class StopCrashGuardsTest {
    private fun source(path: String) = File("src/main/java/com/ambient/tv/$path").readText()

    // 1 VLC ---------------------------------------------------------------------------------

    @Test fun uiNeverCallsTheNativeVlcPlayerDirectly() {
        listOf("ui/player/VlcPlayerContent.kt", "ui/tvheadend/VlcTvheadendPlaybackSurface.kt",
            "ui/youtube/YouTubePlayerScreen.kt", "ui/player/backend/VlcPlaybackView.kt").forEach { path ->
            assertFalse("$path calls controller.player directly", Regex("""controller\.player\.""").containsMatchIn(source(path)))
        }
        // Explicit transport goes through the session, which calls the guarded playback handle.
        assertTrue(source("ui/player/VlcPlayerContent.kt").contains("override fun play() { BackgroundPlaybackSession.userPlay() }"))
    }

    @Test fun publicVlcMethodsTouchingNativeStateAreGuardedAfterRelease() {
        val vlc = source("ui/player/backend/VlcPlaybackView.kt")
        fun body(signature: String): String {
            val start = vlc.indexOf(signature)
            assertTrue("missing $signature", start >= 0)
            return vlc.substring(start, (start + 400).coerceAtMost(vlc.length))
        }
        listOf("fun seekBy(", "fun selectVideoTrack(", "fun selectAudioTrack(", "fun selectSubtitleTrack(",
            "fun cycleAudioTrack(", "fun cycleSubtitleTrack(", "fun preferredAudioTrack(",
            "override fun restoreAfterRendererSwitch(", "private fun mediaTrackLanguages(",
            "private fun refreshSelectedAudioCodec(").forEach {
            assertTrue("$it lacks a released guard", body(it).contains("if (released") || body(it).contains("if (nativeCommandsBlocked()) return") ||
                (it == "private fun refreshSelectedAudioCodec(" && body(it).contains("if (nativeCommandsBlocked() || pendingAudioTrackId != null || audioSelectionIntent.deferred != null) return")))
        }
        assertTrue(body("fun currentVideoTrackId(").contains("if (nativeCommandsBlocked()) -1"))
        assertTrue(body("fun isPlayingNow(").contains("!nativeCommandsBlocked()"))
        assertTrue(vlc.contains("VlcPlaybackSnapshot(isPlaying = controller.isPlayingNow()"))
        // The player remains privately settable and construction must use
        // the failure-safe factory, including the initial player.
        assertTrue(Regex("""var player = createPlayerWithNewLibrary\(libVlc\)\s+private set""").containsMatchIn(vlc))
        val factory = vlc.substringAfter("private fun createPlayerWithNewLibrary(")
            .substringBefore("var player =")
        assertTrue(factory.contains("MediaPlayer(library)"))
        assertTrue(factory.contains("VlcNativeRetirement.releaseUnopenedLibrary(library)"))
        assertTrue(factory.contains("throw failure"))
    }

    @Test fun vlcFallbackGuardsCoverAllNativeOwnershipTransitions() {
        val vlc = source("ui/player/backend/VlcPlaybackView.kt")
        val guard = vlc.substringAfter("private fun nativeCommandsBlocked(): Boolean =").substringBefore("private val previousAudioRelease")
        listOf("released", "restartStopFailed", "VlcNativeRetirement.isQuarantined", "vulkanFallbackPosted",
            "restartStop != null", "rebuildRetirement != null", "dvRetirementPending",
            "nativeAudioReleases.hasUncertainOwnership()").forEach {
            assertTrue("missing ownership guard: $it", guard.contains(it))
        }
        val playing = vlc.substringAfter("MediaPlayer.Event.Playing -> {").substringBefore("private fun fourCc")
        val codec = playing.indexOf("if (pendingAudioTrackId == null) refreshSelectedAudioCodec()")
        val recheck = playing.indexOf("if (nativeCommandsBlocked() || player !== eventPlayer)", codec)
        // Restore the intended track before discovering the codec; otherwise the default
        // track can provoke an incorrect restart. Recheck ownership after codec discovery.
        val restore = playing.indexOf("val restore = pendingImageTrackSelection")
        val selection = playing.indexOf("wantedAudio?.let { requestAudioTrackSelection(it) }", restore)
        val apply = playing.indexOf("applyAudioLiveOptions()", recheck)
        val applyRecheck = playing.indexOf("if (nativeCommandsBlocked() || player !== eventPlayer)", apply)
        assertTrue(restore >= 0 && selection > restore && codec > selection && recheck > codec)
        assertTrue(playing.contains("if (pendingAudioTrackId == null) refreshSelectedAudioCodec()"))
        assertTrue(apply > recheck && applyRecheck > apply)
        val attach = vlc.substringAfter("fun attach(view: SurfaceView) {").substringBefore("private fun consumePendingAttachView")
        assertTrue(attach.contains("if (attachedView === view) {"))
        assertTrue(attach.indexOf("pendingAttachView = null") < attach.indexOf("pendingAttachView = view"))
        assertTrue(attach.contains("if (vulkanFallbackPosted || restartStop != null || dvRetirementPending) return"))
    }

    @Test fun vlcSessionDetachKeepsTheVideoTrackForTheFollowingStop() {
        val vlc = source("ui/player/backend/VlcPlaybackView.kt")
        val detach = vlc.substringAfter("override fun detachVideoOutput()").substringBefore("\n    }")
        assertTrue(detach.contains("detach(it, releasing = true)"))
        assertTrue(!detach.contains("setVideoTrackEnabled"))
    }

    @Test fun vlcAudioIntentSurvivesAllOutputReplacements() {
        val vlc = source("ui/player/backend/VlcPlaybackView.kt")
        val capture = vlc.substringAfter("internal fun captureOutputRestartState()").substringBefore("var audioVisualizationEnabled")
        assertTrue(capture.contains("audioSelectionIntent.restorable(pendingAudioTrackId, selection?.first)"))
        assertTrue(capture.contains("target.restoredOutputAudioSelection = intendedAudio != null"))
        assertTrue(capture.contains("target.trackAccess.restoreIds(trackIds)"))
        val select = vlc.substringAfter("fun selectAudioTrack(id: Int)").substringBefore("fun selectSubtitleTrack")
        assertTrue(select.contains("audioSelectionIntent.defer(id)"))
        assertTrue(select.contains("openingOrRestarting || !nativeMediaOpened"))
        val detach = vlc.substringAfter("fun detach(view: SurfaceView)").substringBefore("override fun detachVideoOutput")
        assertTrue(detach.contains("rememberTrackSelection()"))
        val configure = vlc.substringAfter("private fun configurePlayer()").substringBefore("appliedAudioDevice = null")
        assertTrue(configure.indexOf("audioSelectionIntent.remember") in 0 until configure.indexOf("cancelAudioTrackCheck()"))
        val restart = vlc.substringAfter("private fun restartAfterStop(").substringBefore("private fun prepare(")
        assertTrue(restart.indexOf("rememberTrackSelection()") in 0 until restart.indexOf("restartStop = stop"))
        assertTrue(vlc.contains("if (nativeMediaOpened) rememberTrackSelection()\n        player.media = media"))
        val options = vlc.substringAfter("private fun applyAudioLiveOptions()").substringBefore("fun attach(")
        assertTrue(options.contains("nativeMediaOpened && (pendingAudioTrackId != null || audioSelectionIntent.deferred != null)"))
        val request = vlc.substringAfter("private fun requestAudioTrackSelection(").substringBefore("fun selectAudioTrack(")
        val confirm = request.indexOf("audioSelectionIntent.acknowledge")
        val discover = request.indexOf("refreshSelectedAudioCodec(selected)", confirm)
        val recheck = request.indexOf("!nativeCommandsBlocked() && player === selectedPlayer && !openingOrRestarting", discover)
        val apply = request.indexOf("applyAudioLiveOptions()", recheck)
        assertTrue(confirm >= 0 && discover > confirm && recheck > discover && apply > recheck)
    }

    @Test fun vlcTransportAndDiagnosticsRespectTheCompleteNativeOwnershipGate() {
        val vlc = source("ui/player/backend/VlcPlaybackView.kt")
        fun section(start: String, end: String): String {
            val begin = vlc.indexOf(start)
            val finish = vlc.indexOf(end, begin + 1)
            assertTrue("missing section: $start", begin >= 0 && finish > begin)
            return vlc.substring(begin, finish)
        }
        assertTrue(section("private fun confirmedPlaybackTimeMs()", "private var pendingTimeshiftKeepMs").contains("if (nativeCommandsBlocked())"))
        assertTrue(section("override fun setSubtitleDelay(", "private fun requestedAudioDevice()").contains("if (!nativeCommandsBlocked())"))
        assertTrue(section("override fun play()", "override fun pause()").contains("if (nativeCommandsBlocked()) return"))
        assertTrue(section("override fun pause()", "override fun wantsToPlay()").contains("if (!dvPrimeActive && !nativeCommandsBlocked()) player.pause()"))
        val status = section("override fun status(): PlaybackStatus", "fun seekBy(")
        assertEquals(3, Regex("if \\(nativeCommandsBlocked\\(\\)\\)").findAll(status).count())
        assertTrue(status.indexOf("if (nativeCommandsBlocked())") < status.indexOf("refreshEffectiveOverrides()"))
        val seekBy = section("fun seekBy(", "override fun seekTo(")
        assertTrue(seekBy.contains("VlcNativeRetirement.isQuarantined"))
        assertTrue(seekBy.contains("val restarting = nativeCommandsBlocked() || hdrTransitions.waiting"))
        val seek = section("override fun seekTo(", "private fun ")
        assertTrue(seek.contains("VlcNativeRetirement.isQuarantined"))
        assertTrue(seek.contains("if (nativeCommandsBlocked()) {\n            pendingRestorePositionMs = positionMs.coerceAtLeast(0L)"))
        val restore = section("override fun restoreAfterRendererSwitch(", "fun setVideoPresentation(")
        assertTrue(restore.contains("if (prepared && !openingOrRestarting && !nativeCommandsBlocked())"))
        assertTrue(section("private fun retryPendingSeekWhenReady()", "private fun ",).contains("nativeCommandsBlocked()"))
        assertTrue(section("fun runtimeStats(", "override fun release()").contains("if (nativeCommandsBlocked()) return@runCatching null"))
    }

    // 4 VLC: LibVLC outlives retiring DV-surface players ----------------------------------------

    @Test fun libVlcIsReleasedOnlyAfterItsRetiringPlayers() {
        val released = mutableListOf<String>()
        val gate = VlcLibraryReleaseGate<String> { released += it }
        gate.retiring("lib"); gate.retiring("lib")
        gate.releaseWhenIdle("lib")
        assertTrue(released.isEmpty())
        assertTrue(gate.pending("lib"))
        gate.retired("lib")
        assertTrue(released.isEmpty())
        gate.retired("lib")
        assertEquals(listOf("lib"), released)
        gate.retired("lib") // stray: no second release
        gate.releaseWhenIdle("other")
        assertEquals(listOf("lib", "other"), released)
        // Retired without a pending release: nothing released.
        gate.retiring("third"); gate.retired("third")
        assertEquals(2, released.size)
    }

    @Test fun libVlcReleaseFailureReachesTheNativeRetirementOwner() {
        val gate = VlcLibraryReleaseGate<String> { error("native") }
        assertTrue(runCatching { gate.releaseWhenIdle("lib") }.isFailure)
        gate.retiring("b"); gate.releaseWhenIdle("b")
        assertTrue(runCatching { gate.retired("b") }.isFailure)
    }

    @Test fun everyLibVlcReleaseGoesThroughTheGate() {
        val vlc = source("ui/player/backend/VlcPlaybackView.kt")
        assertFalse(Regex("""libVlc\.release\(\)|retiringLibVlc\.release\(\)""").containsMatchIn(vlc))
        assertEquals(2, Regex("""libVlcRelease\.releaseWhenIdle\(""").findAll(vlc).count())
        assertFalse(vlc.contains("player.release(); libVlcRelease"))
        assertTrue(vlc.contains("VlcNativeRetirement.release(retiringPlayer, retiringLibVlc)"))
        assertTrue(vlc.contains("vlc-rebuild-release"))
        assertTrue(vlc.contains("libVlcRelease.retiring(retiringLibVlc)"))
        assertTrue(vlc.contains("libVlcRelease.retired(retiringLibVlc)"))
    }

    // 2 MPV ---------------------------------------------------------------------------------

    @Test fun closeRunsAPendingSurfaceDetachBeforeCleanup() {
        val scheduled = ArrayDeque<() -> Unit>()
        val order = mutableListOf<String>()
        var discarded = 0
        val queue = MpvCommandQueue({ scheduled.addLast(it) }, { throw AssertionError(it) })
        queue.submit("audio", discard = { discarded++ }) { order += "audio" }
        queue.submit("surface-detach", keepOnClose = true) { order += "detach" }
        queue.submit("filter", discard = { discarded++ }) { order += "filter" }
        queue.close { order += "cleanup" }
        while (scheduled.isNotEmpty()) scheduled.removeFirst()()
        assertEquals(listOf("detach", "cleanup"), order)
        assertEquals(2, discarded)
    }

    @Test fun pendingDetachSurvivesForegroundAttachAndClose() {
        val scheduled = ArrayDeque<() -> Unit>()
        val order = mutableListOf<String>()
        var copyReleased = false
        val queue = MpvCommandQueue({ scheduled.addLast(it) }, { throw AssertionError(it) })
        queue.submit("surface-detach", keepOnClose = true) { order += "detach" }
        queue.submit("surface-attach", discard = { copyReleased = true }) { order += "attach" }
        queue.close { order += "cleanup" }
        while (scheduled.isNotEmpty()) scheduled.removeFirst()()
        assertEquals(listOf("detach", "cleanup"), order)
        assertTrue(copyReleased)
    }

    @Test fun quickBackgroundForegroundRetiresOldSurfaceBeforeReattach() {
        val scheduled = ArrayDeque<() -> Unit>()
        val order = mutableListOf<String>()
        val gate = MpvSurfaceDetachGate()
        val queue = MpvCommandQueue({ scheduled.addLast(it) }, { throw AssertionError(it) })
        gate.attaching()
        val ticket = gate.requestDetach()
        queue.submit("surface-detach", keepOnClose = true) {
            order += "detach"
            gate.detached(ticket)
        }
        queue.submit("surface-attach") {
            // The destroyed window is no longer in use before the next VO is attached.
            assertTrue(gate.await(100))
            order += "reattach"
            gate.attaching()
        }
        while (scheduled.isNotEmpty()) scheduled.removeFirst()()
        assertEquals(listOf("detach", "reattach"), order)
        assertTrue(gate.inUse)
    }

    @Test fun keptDetachRunsAfterTheInFlightOperation() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val done = CountDownLatch(1)
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val queue = MpvCommandQueue({ executor.execute(it) }, { throw AssertionError(it) })
        try {
            queue.submit("native") { entered.countDown(); unblock.await(5, TimeUnit.SECONDS); order += "native" }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            queue.submit("surface-detach", keepOnClose = true) { order += "detach" }
            queue.close { order += "cleanup"; done.countDown() }
            unblock.countDown()
            assertTrue(done.await(2, TimeUnit.SECONDS))
            assertEquals(listOf("native", "detach", "cleanup"), order.toList())
        } finally { unblock.countDown(); executor.shutdownNow() }
    }

    @Test fun surfaceWaitReturnsWhenTheOwnerDetaches() {
        val gate = MpvSurfaceDetachGate()
        gate.attaching()
        val owner = Thread { Thread.sleep(50); gate.detached() }
        owner.start()
        val started = System.nanoTime()
        assertTrue(gate.await(2_000))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_500)
        owner.join()
    }

    @Test fun surfaceWaitIsBoundedWhenTheOwnerIsBlocked() {
        val gate = MpvSurfaceDetachGate()
        gate.attaching()
        val started = System.nanoTime()
        assertFalse(gate.await(100))
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue("waited $waited ms", waited in 90..1_000)
        // A later detach still releases future waiters at once.
        gate.detached()
        assertTrue(gate.await(10_000))
    }

    @Test fun surfaceWaitDoesNotBlockWithoutAnAttachedVoOrAfterClose() {
        val gate = MpvSurfaceDetachGate()
        assertTrue(gate.await(10_000)) // never attached
        gate.attaching()
        gate.closed()
        assertTrue(gate.await(10_000))
        gate.attaching() // a stale attach after close must not block
        assertTrue(gate.await(10_000))
    }

    @Test fun surfaceDestroyedWaitsBoundedAndNeverOnTheOwnerThread() {
        val controller = source("ui/player/backend/MpvPlaybackController.kt")
        val view = source("ui/player/backend/MpvPlaybackView.kt")
        assertTrue(view.contains("override fun surfaceDestroyed(holder: SurfaceHolder) {\n        // The window is gone when this returns; wait (bounded) until the VO stopped using it.\n        controller.detachSurfaceAndWait(holder.surface)"))
        assertTrue(view.contains("controller.detachSurfaceAndWait(videoSurface.holder.surface)"))
        val wait = controller.substring(controller.indexOf("fun detachSurfaceAndWait("))
        assertTrue(wait.indexOf("Looper.myLooper() === thread.looper) return") < wait.indexOf("surfaceGate.await("))
        assertTrue(controller.contains("mailbox.submit(\"surface-detach\", keepOnClose = true)"))
        assertTrue(controller.contains("mailbox.submit(\"surface-attach\""))
        assertTrue(view.contains("Lifecycle.Event.ON_START -> {"))
        assertTrue(view.contains("Lifecycle.Event.ON_STOP -> {"))
        assertTrue(view.contains("attachIfReady()"))
        assertFalse(controller.contains("} finally { surfaceGate.detached(ticket) }"))
        val detach = controller.substring(controller.indexOf("fun detachSurface(surface:"), controller.indexOf("fun detachSurfaceAndWait("))
        assertTrue(detach.indexOf("engine?.detachSurface()") < detach.indexOf("surfaceGate.detached(ticket)"))
        assertTrue(wait.contains("retiringSurfaceIdentity === surface"))
        val engine = source("ui/player/backend/MpvPlaybackEngine.kt")
        assertTrue(engine.contains("check(trySetProperty(\"vo\", \"null\"))"))
        assertFalse(engine.contains("runCatching { MpvNativeBridge.nativeDetachSurface(handle) }"))
        assertTrue(controller.contains("surfaceGate.closed()"))
        assertTrue(controller.indexOf("surfaceGate.attaching()") < controller.indexOf("player.attachSurface(copy, width, height)"))
        assertEquals(500L, SURFACE_DETACH_WAIT_MS)
    }

    @Test fun detachWaitIncludesAnAttachAlreadyTakenFromTheQueue() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val done = CountDownLatch(1)
        val gate = MpvSurfaceDetachGate()
        val queue = MpvCommandQueue({ executor.execute(it) }, { throw AssertionError(it) })
        try {
            queue.submit("surface-attach") {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                gate.attaching()
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val ticket = gate.requestDetach()
            queue.submit("surface-detach", keepOnClose = true) { gate.detached(ticket); done.countDown() }
            assertFalse(gate.await(10))
            resume.countDown()
            assertTrue(gate.await(2_000))
            assertTrue(done.await(2, TimeUnit.SECONDS))
        } finally { resume.countDown(); executor.shutdownNow() }
    }

    @Test fun mpvJniSurfaceOwnershipIsTransactional() {
        val shim = listOf(File("../native/ambientmpv/ambientmpv.c"), File("native/ambientmpv/ambientmpv.c"))
            .first { it.isFile }.readText()
        val attach = shim.substring(shim.indexOf("MpvNativeBridge_nativeAttachSurface"),
            shim.indexOf("MpvNativeBridge_nativeDetachSurface"))
        assertTrue(attach.contains("|| ctx->surface"))
        assertTrue(attach.contains("if (!next)"))
        assertTrue(attach.contains("mpv_set_option(ctx->mpv, \"wid\", MPV_FORMAT_INT64, &wid) < 0"))
        assertTrue(attach.indexOf("mpv_set_option") < attach.indexOf("ctx->surface = next"))
        assertTrue(attach.contains("DeleteGlobalRef(env, next)"))
        val detach = shim.substring(shim.indexOf("MpvNativeBridge_nativeDetachSurface"),
            shim.indexOf("MpvNativeBridge_nativePollEvent"))
        assertTrue(detach.contains("mpv_set_property_string(ctx->mpv, \"vo\", \"null\") < 0"))
        assertTrue(detach.indexOf("mpv_set_option") < detach.indexOf("DeleteGlobalRef"))
        assertTrue(detach.contains("surface_failure(env"))
        val engine = source("ui/player/backend/MpvPlaybackEngine.kt")
        val bind = engine.substring(engine.indexOf("MpvNativeBridge.nativeAttachSurface(handle, surface)"))
        assertTrue(bind.indexOf("attachedSurface = surface") < bind.indexOf("setProperty(\"android-surface-size\""))
    }

    @Test fun failedDetachDoesNotWakeWaitersBeforeConfirmedClose() {
        val gate = MpvSurfaceDetachGate()
        val scheduled = ArrayDeque<() -> Unit>()
        val errors = mutableListOf<Throwable>()
        val queue = MpvCommandQueue({ scheduled.addLast(it) }, errors::add)
        gate.attaching()
        val ticket = gate.requestDetach()
        queue.submit("surface-detach", keepOnClose = true) {
            fun nativeDetach() { error("VO did not retire") }
            nativeDetach()
            gate.detached(ticket)
        }
        scheduled.removeFirst()()
        assertEquals(1, errors.size)
        assertTrue(gate.inUse)
        assertFalse(gate.await(10))
        queue.close { gate.closed() }
        scheduled.removeFirst()()
        assertTrue(gate.await(100))
    }

    @Test fun anEarlierDetachCannotAcknowledgeANewerRequest() {
        val gate = MpvSurfaceDetachGate()
        val first = gate.requestDetach()
        val second = gate.requestDetach()
        gate.detached(first)
        assertFalse(gate.await(10))
        gate.detached(second)
        assertTrue(gate.await(100))
        gate.requestDetach()
        gate.closed()
        assertTrue(gate.await(100))
    }

    @Test fun closeWaitIncludesAnAttachAlreadyTakenFromTheQueue() {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val gate = MpvSurfaceDetachGate()
        val queue = MpvCommandQueue({ executor.execute(it) }, { throw AssertionError(it) })
        try {
            queue.submit("surface-attach") {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                gate.attaching()
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            gate.requestDetach()
            queue.close { gate.closed() }
            assertFalse(gate.await(10))
            resume.countDown()
            assertTrue(gate.await(2_000))
        } finally { resume.countDown(); executor.shutdownNow() }
    }

    // 3 Foreground service ---------------------------------------------------------------------

    @Test fun refusedServiceStartIsReportedNotThrown() {
        val blocked = mutableListOf<Throwable>()
        // ForegroundServiceStartNotAllowedException extends IllegalStateException.
        assertFalse(startForegroundServiceSafely({ throw IllegalStateException("startForegroundService() not allowed") }, blocked::add))
        assertFalse(startForegroundServiceSafely({ throw SecurityException("vendor") }, blocked::add))
        assertTrue(startForegroundServiceSafely({}, blocked::add))
        assertEquals(2, blocked.size)
        assertThrows(OutOfMemoryError::class.java) { startForegroundServiceSafely({ throw OutOfMemoryError() }, blocked::add) }
    }

    @Test fun acquireUsesTheGuardedStartAndActivityRetriesIt() {
        val session = source("ui/player/BackgroundPlaybackSession.kt")
        val acquire = session.substring(session.indexOf("fun <T : PlaybackHandle> acquire("), session.indexOf("val created = try {"))
        assertTrue(acquire.contains("startPlaybackService(context.applicationContext)"))
        assertFalse(acquire.contains("ContextCompat.startForegroundService"))
        assertTrue(source("ui/MainActivity.kt").contains("BackgroundPlaybackSession.retryBlockedPlaybackService(this)"))
    }
}
