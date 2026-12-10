@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.ui.performance.PerformanceProfileResolver
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Exercises the running processor and the effects handed to ExoPlayer, without compiling GL. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Media3FilterRuntimeTest.PreferencesApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class Media3FilterRuntimeTest {
    class PreferencesApplication : Application(), dagger.hilt.internal.GeneratedComponentManager<Any> {
        val testPreferences by lazy {
            AppPreferences(getSharedPreferences("media3-filter-runtime", 0)).apply {
                performanceModeKey = "balanced"
                playbackPerformanceModeKey = "balanced"
            }
        }
        private val component by lazy {
            object : dagger.hilt.internal.GeneratedComponent, VideoImagePreferencesEntryPoint {
                private val resolver = PerformanceProfileResolver(this@PreferencesApplication, testPreferences)
                override fun preferences() = testPreferences
                override fun performanceProfileResolver() = resolver
            }
        }
        override fun generatedComponent(): Any = component
    }

    private class PlayerFixture(initialFormat: Format) {
        var format = initialFormat
        var playbackState = Player.STATE_READY
        var playWhenReady = true
        var positionMs = 90_000L
        var prepareCount = 0
        var counterReads = 0
        var counters: DecoderCounters? = null
        val effects = mutableListOf<List<Effect>>()
        val analyticsListeners = linkedSetOf<AnalyticsListener>()
        lateinit var processing: Media3ImageProcessing
        private val eventTime = AnalyticsListener.EventTime(
            0L, Timeline.EMPTY, 0, null, 0L,
            Timeline.EMPTY, 0, null, 0L, 0L,
        )
        var playbackSpeed = 1f
        val player = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "Media3 filter player fixture"
                "getApplicationLooper" -> Looper.getMainLooper()
                "getVideoFormat" -> format
                "addAnalyticsListener" -> { analyticsListeners += args!![0] as AnalyticsListener; null }
                "removeAnalyticsListener" -> { analyticsListeners -= args!![0] as AnalyticsListener; null }
                "getVideoDecoderCounters" -> { counterReads++; counters }
                "getMediaItemCount" -> 1
                "getCurrentMediaItem" -> MediaItem.EMPTY
                "getCurrentMediaItemIndex" -> 0
                "getCurrentPosition" -> positionMs
                "getPlaybackState" -> playbackState
                "getPlayWhenReady" -> playWhenReady
                "isPlaying" -> playWhenReady && playbackState == Player.STATE_READY
                "isCurrentMediaItemLive" -> false
                "getPlaybackParameters" -> androidx.media3.common.PlaybackParameters(playbackSpeed)
                "setForegroundMode" -> null
                "stop" -> { playbackState = Player.STATE_IDLE; null }
                "setVideoEffects" -> {
                    @Suppress("UNCHECKED_CAST")
                    effects += (args!![0] as List<Effect>).toList()
                    null
                }
                "seekTo" -> { positionMs = args!!.last() as Long; null }
                "setPlayWhenReady" -> { playWhenReady = args!![0] as Boolean; null }
                "pause" -> { playWhenReady = false; null }
                "prepare" -> { playbackState = Player.STATE_READY; prepareCount++; null }
                else -> error("Unexpected player call: ${method.name}")
            }
        } as ExoPlayer

        fun playing(value: Boolean) {
            playWhenReady = value
            analyticsListeners.toList().forEach { it.onIsPlayingChanged(eventTime, value) }
        }

        fun state(value: Int) {
            playbackState = value
            analyticsListeners.toList().forEach { it.onPlaybackStateChanged(eventTime, value) }
        }

        fun seek() {
            val old = Player.PositionInfo(null, 0, MediaItem.EMPTY, null, 0,
                positionMs, positionMs, C.INDEX_UNSET, C.INDEX_UNSET)
            positionMs += 30_000L
            val next = Player.PositionInfo(null, 0, MediaItem.EMPTY, null, 0,
                positionMs, positionMs, C.INDEX_UNSET, C.INDEX_UNSET)
            analyticsListeners.toList().forEach {
                it.onPositionDiscontinuity(eventTime, old, next, Player.DISCONTINUITY_REASON_SEEK)
            }
        }

        fun surface(width: Int, height: Int) {
            analyticsListeners.toList().forEach { it.onSurfaceSizeChanged(eventTime, width, height) }
        }

        fun inputFormat(next: Format) {
            format = next
            analyticsListeners.toList().forEach { it.onVideoInputFormatChanged(eventTime, next, null) }
        }
    }

    @Test fun precisionBindingPreservesBuiltInsAndDelegatesCustomNoOp() {
        val builtIns = listOf(
            androidx.media3.effect.Brightness(0.1f),
            androidx.media3.effect.Contrast(0.1f),
            androidx.media3.effect.HslAdjustment.Builder().adjustSaturation(10f).build(),
            androidx.media3.effect.LanczosResample.scaleToFit(3840, 2160),
        )
        builtIns.forEach { effect ->
            assertSame(effect, media3BindEffectPrecision(effect, true))
            assertSame(effect, media3BindEffectPrecision(effect, false))
        }
        val scaler = Media3CubicScaleEffect(3840, 2160, b = 0f, c = 0.5f)
        val full = media3BindEffectPrecision(scaler, true) as Media3PrecisionEffect
        val reduced = media3BindEffectPrecision(scaler, false) as Media3PrecisionEffect
        assertSame(scaler, full.delegate)
        assertSame(scaler, reduced.delegate)
        assertTrue(full.halfFloatPasses)
        assertFalse(reduced.halfFloatPasses)
        for ((w, h) in listOf(1920 to 1080, 3840 to 2160, 4000 to 2000)) {
            assertEquals(scaler.isNoOp(w, h), full.isNoOp(w, h))
            assertEquals(scaler.isNoOp(w, h), reduced.isNoOp(w, h))
        }
    }

    private val fixtures = mutableListOf<PlayerFixture>()

    private fun sdr(width: Int = 3840, height: Int = 2160, fps: Float = 60f): Format =
        Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(width).setHeight(height).setFrameRate(fps).build()

    private fun start(format: Format, options: Media3ImageOptions): PlayerFixture {
        val context = RuntimeEnvironment.getApplication() as PreferencesApplication
        context.testPreferences.media3ImageOptions = options
        return PlayerFixture(format).also { fixture ->
            fixtures += fixture
            fixture.processing = Media3ImageProcessing.get(context, fixture.player)
            fixture.surface(3840, 2160)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @After fun releaseProcessors() {
        fixtures.forEach { Media3ImageProcessing.release(it.player) }
        PlaybackOutputTransition.clear()
    }

    @Test fun uhd60SendsCasToPlayerAndReportsEachSkippedCleanupFilter() {
        val fixture = start(sdr(), Media3ImageOptions(
            enabled = true, sharpening = "cas", deblock = "light", denoise = "medium", deband = "strong",
        ))

        assertTrue((fixture.effects.single().single() as Media3PrecisionEffect).delegate is Media3SharpenEffect)
        assertTrue(fixture.processing.effectsActive)
        assertTrue(fixture.processing.gpuPipelineInitialized)
        assertEquals("sharpen CAS", fixture.processing.appliedProcessing().videoFilters)
        assertEquals(fixture.processing.appliedProcessing(), Media3ImageProcessing.peekApplied(fixture.player))
        val exclusions = fixture.processing.filterBudgetExclusions
        assertEquals(listOf(Media3Stage.Deblock("light"), Media3Stage.Denoise("medium"),
            Media3Stage.Deband("strong")), exclusions.map { it.stage })
        assertTrue(exclusions.all { it.width == 3840 && it.height == 2160 && it.frameRate == 60f })
        assertTrue(fixture.processing.filtersOverBudget)
    }

    @Test fun uhd60SkipsAdaptiveButStillSendsIndependentGrainEffect() {
        val fixture = start(sdr(), Media3ImageOptions(
            enabled = true, sharpening = "adaptive", filmGrain = "light",
        ))

        assertTrue((fixture.effects.single().single() as Media3PrecisionEffect).delegate is Media3FilmGrainEffect)
        assertEquals("film grain light", fixture.processing.appliedProcessing().videoFilters)
        assertEquals(listOf(Media3Stage.Sharpen("adaptive")),
            fixture.processing.filterBudgetExclusions.map { it.stage })
        assertEquals("adaptive", fixture.processing.options.sharpening)
        assertTrue(fixture.processing.effectsActive)
    }

    @Test fun nisFallbackRestoresSavedCasAndDoesNotClaimIntegratedSharpening() {
        val fixture = start(sdr(1920, 1080), Media3ImageOptions(
            enabled = true, scaler = "nis", sharpening = "cas",
        ))

        val effects = fixture.effects.single()
        assertEquals(2, effects.size)
        assertTrue((effects[0] as Media3PrecisionEffect).delegate is Media3CubicScaleEffect)
        assertTrue((effects[1] as Media3PrecisionEffect).delegate is Media3SharpenEffect)
        assertEquals("sharpen CAS", fixture.processing.appliedProcessing().videoFilters)
        assertEquals(media3ScalerLabel("catmull_rom"), fixture.processing.appliedProcessing().upscaler)
        assertNull(fixture.processing.integratedSharpening)
        assertTrue(fixture.processing.filterBudgetExclusions.isEmpty())
        assertTrue(fixture.processing.effectReductions.any {
            (it.requested as? Media3Stage.Scale)?.scaler == "nis" &&
                (it.applied as? Media3Stage.Scale)?.scaler == "catmull_rom"
        })
        assertEquals("nis", fixture.processing.options.scaler)
    }

    @Test fun protectedHdrAndDolbyVisionSourcesNeverInitializeTheGpuPipeline() {
        val formats = listOf(
            sdr().buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
            sdr().buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs("dvhe.07.06").build(),
            sdr().buildUpon().setColorInfo(ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020).setColorTransfer(C.COLOR_TRANSFER_ST2084).build()).build(),
            sdr().buildUpon().setColorInfo(ColorInfo.Builder()
                .setColorSpace(C.COLOR_SPACE_BT2020).setColorTransfer(C.COLOR_TRANSFER_HLG).build()).build(),
        )
        for (format in formats) {
            val fixture = start(format, Media3ImageOptions(enabled = true, sharpening = "cas"))
            assertTrue(fixture.effects.isEmpty())
            assertFalse(fixture.processing.gpuPipelineInitialized)
            assertFalse(fixture.processing.effectsActive)
            assertNotNull(fixture.processing.sourceRestriction)
            assertEquals("off", fixture.processing.appliedProcessing().videoFilters)
            assertEquals(0, fixture.prepareCount)
        }
    }

    @Test fun automaticProfileRestoreUpdatesRunningChainWithoutSecondPrepare() {
        val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
        assertEquals(1, fixture.prepareCount)
        assertTrue(fixture.processing.effectsActive)

        fixture.processing.restoreAutomaticOptions(Media3ImageOptions())
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, fixture.prepareCount)
        assertFalse(fixture.processing.effectsActive)
        assertTrue(fixture.effects.last().isEmpty())
    }

    @Test fun adaptiveStreamFormatChangeReevaluatesTheRunningChainWithoutChangingSettings() {
        val options = Media3ImageOptions(enabled = true, sharpening = "adaptive",
            deband = "light", filmGrain = "light")
        val fixture = start(sdr(1920, 1080), options)
        assertEquals(3, fixture.effects.single().size)
        assertEquals(1, fixture.prepareCount)

        fixture.inputFormat(sdr())
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, fixture.effects.size)
        assertTrue((fixture.effects.last().single() as Media3PrecisionEffect).delegate is Media3FilmGrainEffect)
        assertEquals("film grain light", fixture.processing.appliedProcessing().videoFilters)
        assertEquals(listOf(Media3Stage.Deband("light"), Media3Stage.Sharpen("adaptive")),
            fixture.processing.filterBudgetExclusions.map { it.stage })
        assertEquals(options, fixture.processing.options)
        // A source-format update replaces the live chain without a user-requested restart.
        assertEquals(1, fixture.prepareCount)
    }

    @Test fun watchdogSleepsWhenInactiveOrSettledAndRearmsOnWorkloadOnlyChange() {
        val fixture = start(sdr(), Media3ImageOptions())
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(5, TimeUnit.SECONDS)
        assertEquals(0, fixture.counterReads)

        val active = Media3ImageOptions(enabled = true, sharpening = "cas")
        fixture.processing.restoreAutomaticOptions(active)
        looper.idle()
        PlaybackOutputTransition.clear()
        assertTrue(fixture.processing.effectsActive)
        looper.idleFor(3, TimeUnit.SECONDS)
        assertEquals(3, fixture.counterReads)

        fixture.processing.dismissRenderOverload()
        looper.idleFor(5, TimeUnit.SECONDS)
        assertEquals(3, fixture.counterReads)
        val chainUpdates = fixture.effects.size

        fixture.inputFormat(sdr(fps = 24f))
        looper.idle()
        assertEquals(chainUpdates, fixture.effects.size)
        looper.idleFor(2, TimeUnit.SECONDS)
        assertEquals(5, fixture.counterReads)

        fixture.processing.restoreAutomaticOptions(Media3ImageOptions())
        looper.idle()
        assertFalse(fixture.processing.effectsActive)
        looper.idleFor(5, TimeUnit.SECONDS)
        assertEquals(5, fixture.counterReads)
    }

    @Test fun releaseCancelsWatchdogAndDetachesAnalyticsListener() {
        val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
        val looper = shadowOf(Looper.getMainLooper())
        PlaybackOutputTransition.clear()
        looper.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, fixture.counterReads)
        assertEquals(1, fixture.analyticsListeners.size)
        val updates = fixture.effects.size
        Media3ImageProcessing.release(fixture.player)
        assertTrue(fixture.analyticsListeners.isEmpty())
        // A retained UI reference cannot restart the detached processor.
        fixture.processing.attachRenderTarget(Any())
        fixture.processing.restoreOverloadContinue(null)
        fixture.inputFormat(sdr(fps = 24f))
        looper.idleFor(10, TimeUnit.SECONDS)
        assertEquals(1, fixture.counterReads)
        assertEquals(updates, fixture.effects.size)
    }


    @Test fun sameGeometryStillRechecksProtectedTrackAdmission() {
        val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
        val looper = shadowOf(Looper.getMainLooper())
        assertEquals(1, fixture.effects.size)
        val original = fixture.effects.single().single()
        repeat(5) {
            fixture.inputFormat(sdr().buildUpon().setCodecs("avc1.640028").build())
            looper.idle()
        }
        assertEquals(1, fixture.effects.size)
        assertSame(original, fixture.effects.single().single())
        fixture.inputFormat(sdr().buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build())
        looper.idle()
        assertFalse(fixture.processing.effectsActive)
        assertEquals(Media3ImageSourceRestriction.DRM, fixture.processing.sourceRestriction)
        assertTrue(fixture.effects.last().isEmpty())
        fixture.inputFormat(sdr())
        looper.idle()
        assertTrue(fixture.processing.effectsActive)
        assertNull(fixture.processing.sourceRestriction)
        assertEquals(3, fixture.effects.size)
        // The initialized video sink still follows its existing live-update policy.
        assertEquals(1, fixture.prepareCount)
    }


    @Test fun watchdogRejectsEmptyAndCrossDecoderWindows() {
        val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
        val context = RuntimeEnvironment.getApplication() as PreferencesApplication
        context.testPreferences.frameDropTestSeconds = 6
        val looper = shadowOf(Looper.getMainLooper())
        PlaybackOutputTransition.clear()
        fixture.counters = DecoderCounters()
        // A stalled decoder's empty window is not a successful performance sample.
        looper.idleFor(9, TimeUnit.SECONDS)
        assertFalse(fixture.processing.renderOverloaded)
        assertEquals(9, fixture.counterReads)

        fun tick(dropped: Int, rendered: Int) {
            checkNotNull(fixture.counters).apply {
                droppedBufferCount += dropped
                renderedOutputBufferCount += rendered
            }
            looper.idleFor(1, TimeUnit.SECONDS)
        }

        repeat(3) { tick(0, 60) } // Establish the original decoder's baseline.
        fixture.counters = DecoderCounters().apply {
            droppedBufferCount = 100_000
            renderedOutputBufferCount = 100_000
        }
        // Larger cumulative counts from a new decoder must not contaminate the old sample.
        repeat(8) { tick(12, 48) }
        assertFalse(fixture.processing.renderOverloaded)
        assertTrue(fixture.playWhenReady)
        tick(12, 48) // A complete new 6-second window, excluding the warm-up.
        assertTrue(fixture.processing.renderOverloaded)
        assertFalse(fixture.playWhenReady)
        assertEquals(20.0, fixture.processing.overloadDropPercent!!, 0.001)
        val reads = fixture.counterReads
        looper.idleFor(5, TimeUnit.SECONDS)
        assertEquals(reads, fixture.counterReads)
    }


    @Test fun shortPlaybackTransitionsRestartTheEntireWatchdogWindow() {
        for (transition in listOf<(PlayerFixture) -> Unit>(
            { it.playing(false); it.playing(true) },
            { it.state(Player.STATE_BUFFERING); it.state(Player.STATE_READY) },
            { it.seek() },
        )) {
            val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
            val context = RuntimeEnvironment.getApplication() as PreferencesApplication
            context.testPreferences.frameDropTestSeconds = 6
            val looper = shadowOf(Looper.getMainLooper())
            PlaybackOutputTransition.clear()
            fixture.counters = DecoderCounters()
            fun tick() {
                checkNotNull(fixture.counters).apply {
                    droppedBufferCount += 12
                    renderedOutputBufferCount += 48
                }
                looper.idleFor(1, TimeUnit.SECONDS)
            }
            repeat(8) { tick() }
            assertFalse(fixture.processing.renderOverloaded)
            transition(fixture) // All events are between ticks; counter identity stays unchanged.
            repeat(8) { tick() }
            assertFalse(fixture.processing.renderOverloaded)
            tick()
            assertTrue(fixture.processing.renderOverloaded)
            assertEquals(20.0, fixture.processing.overloadDropPercent!!, 0.001)
            Media3ImageProcessing.release(fixture.player)
        }
    }

    @Test fun pausedOrBufferingWatchdogDoesNotPollAndResumeRearmsIt() {
        val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
        val looper = shadowOf(Looper.getMainLooper())
        PlaybackOutputTransition.clear()
        looper.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, fixture.counterReads)
        fixture.playing(false)
        looper.idleFor(10, TimeUnit.SECONDS)
        assertEquals(1, fixture.counterReads)
        fixture.playing(true)
        looper.idleFor(1, TimeUnit.SECONDS)
        assertEquals(2, fixture.counterReads)
        fixture.state(Player.STATE_BUFFERING)
        looper.idleFor(10, TimeUnit.SECONDS)
        assertEquals(2, fixture.counterReads)
        fixture.state(Player.STATE_READY)
        looper.idleFor(1, TimeUnit.SECONDS)
        assertEquals(3, fixture.counterReads)
    }

    @Test fun otherPlaybackSpeedIsNotSampledAsOverload() {
        val fixture = start(sdr(), Media3ImageOptions(enabled = true, sharpening = "cas"))
        val looper = shadowOf(Looper.getMainLooper())
        PlaybackOutputTransition.clear()
        fixture.playbackSpeed = 1.5f
        looper.idleFor(10, TimeUnit.SECONDS)
        assertEquals(0, fixture.counterReads)
        assertFalse(fixture.processing.renderOverloaded)
        fixture.playbackSpeed = 1f
        looper.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, fixture.counterReads)
    }
}
