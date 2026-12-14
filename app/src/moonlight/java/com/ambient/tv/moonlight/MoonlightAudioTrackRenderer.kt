package com.ambient.tv.moonlight

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.ambient.tv.util.runBestEffort
import com.limelight.nvstream.av.audio.AudioRenderer
import com.limelight.nvstream.jni.MoonBridge
import kotlin.math.max
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Non-blocking PCM sink. Only a single owner may write, stop or release the AudioTrack. */
class MoonlightAudioTrackRenderer internal constructor(
    private val pacing: String,
    private val focusIntent: MoonlightAudioFocusIntent,
    private val onError: (String) -> Unit,
) : AudioRenderer {
    private val lock = ReentrantLock()
    private var track: AudioTrack? = null
    private var playing = false
    private var inputChannels = 2
    private var outputChannels = 2
    private var rate = 48_000
    private var frameSamples = 0
    private var scratch = ShortArray(0)
    private val lostSamples = java.util.concurrent.atomic.AtomicLong()
    private var failures = 0
    private var lastUnderruns = 0
    private var lastTuneNanos = 0L
    private var stableIntervals = 0
    private var minimumFrames = 0
    private var pending = ShortArray(0)
    private var pendingOffset = 0
    private var pendingLength = 0
    private var pendingSince = 0L
    private var writtenFrames = 0L
    private var muted = focusIntent.muted
    private var appliedFocusLossEpoch = -1L
    private var recoveryAttempts = 0
    private var sinkFailed = false
    @Volatile private var recovering = false
    private var closing = false
    private var recoveryThread: Thread? = null
    private var lastHead = 0L
    private var headEpoch = 0L
    private var invalidHeadSamples = 0
    private var lastQueueSample = 0L
    private var lastSnapshotNanos = 0L
    private var localQueuedMs = 0.0
    private var lastQueueEstimateNanos = 0L
    private var lastObservedHead = 0L
    private var playbackAdvancing = false
    private var nativeQueuedMs = -1
    @Volatile private var snapshot = MoonlightAudioMetrics()
    private val audioTimestamp = android.media.AudioTimestamp()
    private var timestampBacked = false
    @Volatile private var queueAdvice = MoonlightAudioQueueAdvice()
    private val nominalBudgetMs get() = when (pacing) { "latency" -> 35; "smooth" -> 80; else -> 55 }
    private val appliedQueueReductionMs get() = queueAdvice.applied(audioGeneration, nativeQueuedMs)
    private val targetBudgetMs get() = (nominalBudgetMs - appliedQueueReductionMs).coerceAtLeast(25)

    // The metrics worker must not take the PCM owner's lock. Publish the exact
    // sampled generation with its recommendation as one immutable value.
    internal fun setQueueReduction(ms: Int, generation: Long) {
        queueAdvice = MoonlightAudioQueueAdvice(generation, ms)
    }

    override fun setup(configuration: MoonBridge.AudioConfiguration, sampleRate: Int, samplesPerFrame: Int): Int =
        lock.withLock {
            if (closing || focusIntent.retired || recovering || !releaseLocked()) return@withLock -1
            if (sampleRate !in 8000..192000 || samplesPerFrame !in 1..8192) return@withLock -1
            inputChannels = configuration.channelCount
            if (inputChannels !in setOf(2, 6, 8)) return@withLock -1
            rate = sampleRate
            frameSamples = samplesPerFrame
            for (count in listOf(inputChannels, 2).distinct()) {
                val candidate = createTrack(count, sampleRate, samplesPerFrame) ?: continue
                track = candidate
                sinkFailed = false
                recoveryAttempts = 0
                outputChannels = count
                scratch = if (count != inputChannels) ShortArray(samplesPerFrame * count) else ShortArray(0)
                pending = ShortArray(samplesPerFrame * count)
                minimumFrames = minimumBufferFrames(count, sampleRate, samplesPerFrame, candidate)
                pendingLength = 0
                resetQueue()
                publishSnapshot(candidate)
                return@withLock 0
            }
            -1
        }

    private fun minimumBufferFrames(channels: Int, sampleRate: Int, samplesPerFrame: Int, t: AudioTrack): Int {
        val mask = when (channels) {
            6 -> AudioFormat.CHANNEL_OUT_5POINT1
            8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
            else -> AudioFormat.CHANNEL_OUT_STEREO
        }
        val minimumBytes = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minimumBytes <= 0) return t.bufferSizeInFrames
        val frameBytes = channels * 2
        return max(samplesPerFrame, (minimumBytes + frameBytes - 1) / frameBytes)
            .coerceAtMost(t.bufferSizeInFrames)
    }

    private fun createTrack(channels: Int, sampleRate: Int, samplesPerFrame: Int): AudioTrack? {
        val channelMask = when (channels) {
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            6 -> AudioFormat.CHANNEL_OUT_5POINT1
            8 -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
            else -> return null
        }
        val minimum = AudioTrack.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return null
        val packetBytes = samplesPerFrame * channels * 2
        val bytes = max(minimum, packetBytes * 8)
        if (bytes > 512 * 1024) return null
        val format = AudioFormat.Builder().setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(channelMask).build()
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        for (lowLatency in listOf(true, false)) {
            val candidate = runCatching {
                AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(bytes)
                    .apply { if (lowLatency) setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) }
                    .build()
            }.getOrNull() ?: continue
            if (candidate.state != AudioTrack.STATE_INITIALIZED) {
                runBestEffort { candidate.release() }
                continue
            }
            val packets = when (pacing) { "latency" -> 2; "smooth" -> 4; else -> 3 }
            runBestEffort { candidate.setBufferSizeInFrames(max(minimum / (channels * 2), samplesPerFrame * packets)) }
            // Android 12+ permits playback to begin before the entire ring buffer fills.
            // Retain the default threshold for smooth mode and surround fallback devices.
            if (android.os.Build.VERSION.SDK_INT >= 31 && channels == 2 && lowLatency && pacing != "smooth" &&
                candidate.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) {
                val startPackets = if (pacing == "latency") 1 else 2
                runBestEffort {
                    candidate.setStartThresholdInFrames(
                        (samplesPerFrame * startPackets).coerceIn(1, candidate.bufferSizeInFrames))
                }
            }
            return candidate
        }
        return null
    }

    override fun start() {
        lock.withLock {
            if (closing || focusIntent.retired || sinkFailed) return
            val focus = focusIntent.snapshot()
            muted = focus.muted
            val t = track ?: return
            try {
                if (!muted) t.play()
                appliedFocusLossEpoch = focus.lossEpoch
                playing = true
            } catch (_: Exception) {
                onError("Moonlight audio output could not start")
            }
        }
    }

    override fun wantsNativeStereoDownmix(): Boolean = lock.withLock {
        inputChannels != outputChannels && outputChannels == 2 && track != null
    }

    override fun supportsDirectPcm(channels: Int): Boolean = lock.withLock {
        track != null && channels == outputChannels
    }

    override fun playDirectPcm(pcm: ByteBuffer, samples: Int) {
        if (focusIntent.muted) return
        if (recovering) {
            if (samples in 1..(8192 * 8)) lostSamples.addAndGet(samples.toLong())
            return
        }
        lock.withMoonlightPcmOwner(onBusy = {
            if (samples in 1..(8192 * 8) && !focusIntent.muted) lostSamples.addAndGet(samples.toLong())
        }) {
            val t = track ?: return
            val focus = focusIntent.snapshot()
            if (closing || recovering || sinkFailed || !playing || muted || focus.muted ||
                focus.lossEpoch != appliedFocusLossEpoch || !moonlightValidPcmPacket(samples, frameSamples, outputChannels) ||
                !pcm.isDirect || samples > pcm.capacity() / 2) return
            pcm.clear()
            pcm.limit(samples * 2)
            pcm.order(ByteOrder.nativeOrder())
            writePcm(t, samples, null, pcm)
        }
    }

    override fun playDecodedAudio(audioData: ShortArray) {
        if (focusIntent.muted) return
        if (recovering) {
            if (audioData.size in 1..(8192 * 8)) lostSamples.addAndGet(audioData.size.toLong())
            return
        }
        lock.withMoonlightPcmOwner(onBusy = {
            if (audioData.size in 1..(8192 * 8) && !focusIntent.muted) lostSamples.addAndGet(audioData.size.toLong())
        }) {
            val t = track ?: return
            val focus = focusIntent.snapshot()
            if (closing || recovering || sinkFailed || !playing || muted || focus.muted ||
                focus.lossEpoch != appliedFocusLossEpoch || audioData.isEmpty()) return
            val nativeStereo = inputChannels != outputChannels && outputChannels == 2 && audioData.size == frameSamples * 2
            if (!moonlightValidPcmPacket(audioData.size, frameSamples,
                    if (nativeStereo) 2 else inputChannels)) return
            val data: ShortArray
            val length: Int
            if (inputChannels != outputChannels && !nativeStereo) {
                val frames = audioData.size / inputChannels
                if (frames > frameSamples) return
                moonlightDownmixStereo(audioData, scratch, frames, inputChannels)
                data = scratch
                length = frames * 2
            } else {
                data = audioData
                length = audioData.size
            }
            writePcm(t, length, data, null)
        }
    }

    // Called under the sole audio owner lock. Native views are never stored.
    private fun writePcm(t: AudioTrack, length: Int, data: ShortArray?, pcm: ByteBuffer?) {
            try {
                val now = System.nanoTime()
                // The native queue is a slow-moving latency estimate, not a per-packet
                // requirement. Sample it at the same 20 ms cadence as the local playback
                // head instead of taking a JNI/native lock for every decoded PCM callback.
                if (lastQueueSample == 0L || now - lastQueueSample >= 20_000_000L) {
                    // An unavailable diagnostic must not turn a healthy PCM sink into a
                    // recovery loop or keep dropping PCM against a stale native estimate.
                    nativeQueuedMs = runCatching { MoonBridge.getPendingAudioDuration() }.getOrDefault(-1)
                        .coerceAtLeast(-1)
                    val head = t.playbackHeadPosition.toLong() and 0xffffffffL
                    val playbackHead = moonlightUnwrapAudioHead(head, lastHead, headEpoch, writtenFrames)
                    if (playbackHead == null) {
                        // Hold writes until the clock recovers or the existing bounded
                        // sink-recovery path replaces the inconsistent AudioTrack.
                        lastQueueSample = now
                        timestampBacked = false
                        // A discontinuous clock ends the previous evidence epoch
                        // even if the same AudioTrack recovers on the next sample.
                        if (invalidHeadSamples == 0) audioGeneration++
                        queueAdvice = MoonlightAudioQueueAdvice()
                        snapshot = snapshot.copy(estimatedQueuedMs = null, nativeQueuedMs = -1,
                            sampledAtNanos = 0L, timestampBacked = false, queueReductionMs = 0,
                            audioGeneration = audioGeneration)
                        lostSamples.addAndGet(length.toLong())
                        discardPending()
                        if (++invalidHeadSamples >= 2) handleWriteError(AudioTrack.ERROR_DEAD_OBJECT)
                        return
                    }
                    invalidHeadSamples = 0
                    headEpoch = playbackHead - head
                    lastHead = head
                    playbackAdvancing = playbackHead > lastObservedHead && t.playState == AudioTrack.PLAYSTATE_PLAYING
                    lastObservedHead = playbackHead
                    // Query the device timestamp only four times a second on the existing PCM
                    // owner. Between timestamp samples use the continuously sampled head.
                    localQueuedMs = ((writtenFrames - playbackHead).coerceAtLeast(0L) * 1000.0 / rate)
                        .coerceAtMost(1000.0)
                    lastQueueSample = now
                    lastQueueEstimateNanos = now
                    if (now - lastSnapshotNanos >= 250_000_000L) {
                        val projected = runCatching {
                            if (playbackAdvancing && t.getTimestamp(audioTimestamp)) moonlightProjectAudioHead(
                                audioTimestamp.framePosition, audioTimestamp.nanoTime, playbackHead,
                                writtenFrames, rate, now) else null
                        }.getOrNull()
                        timestampBacked = projected != null
                        if (projected != null)
                            localQueuedMs = moonlightConservativeAudioQueue(localQueuedMs, writtenFrames, projected, rate)
                        publishSnapshot(t, now)
                        lastSnapshotNanos = now
                    }
                } else if (invalidHeadSamples != 0) {
                    lostSamples.addAndGet(length.toLong())
                    return
                } else if (lastQueueEstimateNanos != 0L) {
                    // Project normal playback between hardware queries, then account for
                    // every successful write below. The next hardware sample corrects drift.
                    localQueuedMs = moonlightEstimateQueuedAudio(localQueuedMs, now - lastQueueEstimateNanos, playbackAdvancing)
                    lastQueueEstimateNanos = now
                }
                // The device may impose a larger hardware floor. Account for both queues
                // rather than letting a second PCM queue accumulate behind common-c.
                val packetMs = frameSamples * 1000.0 / rate
                val budget = max(targetBudgetMs.toDouble(), minimumFrames * 1000.0 / rate + packetMs * 2)
                val total = nativeQueuedMs.coerceAtLeast(0) + localQueuedMs + pendingLength * 1000.0 / outputChannels / rate
                if (total >= budget || (pendingLength > 0 && now - pendingSince > 20_000_000L))
                    discardPending()
                if (moonlightAudioBudgetExhausted(nativeQueuedMs, localQueuedMs, budget)) {
                    lostSamples.addAndGet(length.toLong())
                    return
                }
                if (pendingLength > 0) {
                    val n = t.write(pending, pendingOffset, pendingLength, AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) { handleWriteError(n); lostSamples.addAndGet(length.toLong()); return }
                    if (!moonlightValidPcmWrite(n, pendingLength, outputChannels)) {
                        invalidWrite(length)
                        return
                    }
                    writtenFrames += n / outputChannels
                    localQueuedMs = (localQueuedMs + n * 1000.0 / outputChannels / rate).coerceAtMost(1000.0)
                    pendingOffset += n
                    pendingLength -= n
                    // If the older tail could not drain, bound latency by dropping it.
                    if (pendingLength > 0) discardPending()
                }
                // Draining the older tail may have consumed the remaining budget.
                // Recheck before writing the new packet rather than accumulating latency.
                if (moonlightAudioBudgetExhausted(nativeQueuedMs, localQueuedMs, budget)) {
                    lostSamples.addAndGet(length.toLong())
                    return
                }
                val written = if (pcm != null) {
                    val bytes = t.write(pcm, length * 2, AudioTrack.WRITE_NON_BLOCKING)
                    if (bytes < 0) bytes
                    else if (bytes > length * 2 || bytes % (outputChannels * 2) != 0) {
                        // Do not continue with a channel-shifted PCM stream.
                        invalidWrite(length)
                        return
                    } else bytes / 2
                } else t.write(checkNotNull(data), 0, length, AudioTrack.WRITE_NON_BLOCKING)
                if (written < 0) {
                    lostSamples.addAndGet(length.toLong())
                    handleWriteError(written)
                    return
                }
                if (!moonlightValidPcmWrite(written, length, outputChannels)) {
                    invalidWrite(length)
                    return
                }
                failures = 0
                writtenFrames += written / outputChannels
                localQueuedMs = (localQueuedMs + written * 1000.0 / outputChannels / rate).coerceAtMost(1000.0)
                val remaining = length - written
                if (remaining > 0) {
                    if (remaining <= pending.size) {
                        // Copy only an unwritten tail. Native storage is reused immediately
                        // after the callback returns, so the pending queue must own its data.
                        if (pcm != null) {
                            for (i in 0 until remaining) pending[i] = pcm.getShort((written + i) * 2)
                        } else checkNotNull(data).copyInto(pending, 0, written, length)
                        pendingOffset = 0
                        pendingLength = remaining
                        pendingSince = now
                    } else lostSamples.addAndGet(remaining.toLong())
                }
                if (now - lastTuneNanos >= 2_000_000_000L) {
                    val underruns = t.underrunCount
                    val buffer = t.bufferSizeInFrames
                    if (underruns > lastUnderruns) {
                        stableIntervals = 0
                        val cap = max(minimumFrames, rate * targetBudgetMs / 1000)
                        val target = (buffer + frameSamples).coerceAtMost(minOf(t.bufferCapacityInFrames, cap))
                        if (target > buffer) t.setBufferSizeInFrames(target)
                    } else {
                        val adaptiveCap = max(minimumFrames, rate * targetBudgetMs / 1000)
                        if (appliedQueueReductionMs > 0 && buffer > adaptiveCap) {
                            t.setBufferSizeInFrames((buffer - frameSamples).coerceAtLeast(adaptiveCap))
                            stableIntervals = 0
                        } else if (++stableIntervals >= 10) {
                            stableIntervals = 0
                            val target = (buffer - frameSamples).coerceAtLeast(minimumFrames)
                            if (target < buffer) t.setBufferSizeInFrames(target)
                        }
                    }
                    lastUnderruns = underruns
                    lastTuneNanos = now
                }
            } catch (_: Exception) {
                // A throwing write leaves the device's channel/frame position uncertain.
                // Do not carry a pending tail into the next callback on this track.
                discardPending()
                handleWriteError(AudioTrack.ERROR_DEAD_OBJECT)
            }
    }

    private fun invalidWrite(samples: Int) {
        // A partial channel frame cannot be repaired by concatenating the next PCM packet.
        lostSamples.addAndGet(samples.toLong())
        handleWriteError(AudioTrack.ERROR_DEAD_OBJECT)
    }

    private fun discardPending() {
        lostSamples.addAndGet(pendingLength.toLong())
        pendingOffset = 0
        pendingLength = 0
    }

    private fun handleWriteError(code: Int) {
        discardPending()
        if (code == AudioTrack.ERROR_DEAD_OBJECT) {
            // No subsequent successful write may rehabilitate a broken channel boundary.
            sinkFailed = true
            if (closing || recovering || focusIntent.retired) return
            if (recoveryAttempts >= 2) {
                playing = false
                snapshot = MoonlightAudioMetrics(droppedSamples = lostSamples.get(), audioGeneration = audioGeneration)
                onError("Moonlight audio recovery exhausted")
                return
            }
            recoveryAttempts++
            recovering = true
            // Detach the dead track under the owner lock, rebuild off the PCM callback.
            val old = track
            track = null
            val worker = Thread({
                val released = runCatching { old?.release() }.isSuccess
                val rebuilt = if (released && !focusIntent.retired) runCatching {
                    createTrack(outputChannels, rate, frameSamples)
                }.getOrNull() else null
                var failed = false
                val report = lock.withLock {
                    try {
                        if (!released) {
                            track = old // preserve failed release for explicit teardown
                            failed = true
                        } else if (rebuilt != null) {
                            // Transfer ownership even on initialization failure so cleanup can release it.
                            track = rebuilt
                            if (!closing && !focusIntent.retired) {
                                minimumFrames = minimumBufferFrames(outputChannels, rate, frameSamples, rebuilt)
                                resetQueue()
                                lastUnderruns = 0
                                stableIntervals = 0
                                failures = 0
                                val focus = focusIntent.snapshot()
                                muted = focus.muted
                                if (playing && !muted) rebuilt.play()
                                appliedFocusLossEpoch = focus.lossEpoch
                            }
                        } else failed = true
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        sinkFailed = failed || closing || focusIntent.retired
                        if (sinkFailed) playing = false
                        recovering = false
                        // A failed/closing sink must not publish plausible-looking old queue data.
                        if (sinkFailed) snapshot = MoonlightAudioMetrics(
                            droppedSamples = lostSamples.get(), audioGeneration = audioGeneration)
                        else if (rebuilt != null) publishSnapshot(rebuilt)
                    }
                    failed && !closing && !focusIntent.retired
                }
                if (report) onError("Moonlight audio device could not be restored")
            }, "moonlight-audio-recovery").apply { isDaemon = true }
            recoveryThread = worker
            try {
                worker.start()
            } catch (_: Exception) {
                // Starting a recovery thread can fail before it acquires the old sink.
                // Restore ownership and allow the normal teardown to release it.
                recoveryThread = null
                track = old
                recovering = false
                playing = false
                sinkFailed = true
                snapshot = MoonlightAudioMetrics(droppedSamples = lostSamples.get(), audioGeneration = audioGeneration)
                if (!closing && !focusIntent.retired) onError("Moonlight audio recovery worker could not start")
            }
        } else if (++failures >= 3) onError("Moonlight audio write failed ($code)")
    }

    /** A transient focus loss mutes the local sink; the remote game and video continue. */
    internal fun applyFocusIntent() = lock.withLock {
        if (closing) return@withLock
        val focus = focusIntent.snapshot()
        val lossChanged = focus.lossEpoch != appliedFocusLossEpoch
        if (muted == focus.muted && !lossChanged) return@withLock
        muted = focus.muted
        val t = track ?: return@withLock
        if (!playing || sinkFailed) return@withLock
        try {
            // Even if loss and gain arrived before this worker ran, retire old queued PCM.
            if (lossChanged || muted) {
                discardPending()
                t.pause()
                t.flush()
                resetQueue()
            }
            if (!muted && !focusIntent.muted) t.play()
            appliedFocusLossEpoch = focus.lossEpoch
            publishSnapshot(t)
        } catch (_: Exception) { handleWriteError(AudioTrack.ERROR_DEAD_OBJECT) }
    }

    private var audioGeneration = 0L

    private fun resetQueue() {
        audioGeneration++
        writtenFrames = 0L
        lastHead = 0L
        headEpoch = 0L
        invalidHeadSamples = 0
        lastQueueSample = 0L
        lastSnapshotNanos = 0L
        localQueuedMs = 0.0
        lastQueueEstimateNanos = 0L
        lastObservedHead = 0L
        lastTuneNanos = 0L
        lastUnderruns = 0
        stableIntervals = 0
        playbackAdvancing = false
        nativeQueuedMs = -1
        timestampBacked = false
        queueAdvice = MoonlightAudioQueueAdvice()
    }

    private fun publishSnapshot(t: AudioTrack, sampledAt: Long = 0L) {
        // A failed metrics query is not an audio device failure or a reason to abort recovery.
        runBestEffort {
            snapshot = MoonlightAudioMetrics(outputChannels, rate, t.bufferSizeInFrames,
                t.underrunCount, lostSamples.get(), localQueuedMs, nativeQueuedMs, recovering,
                sampledAt, timestampBacked, appliedQueueReductionMs, audioGeneration)
        }
    }

    // No AudioTrack/native calls or callback lock contention on the telemetry worker.
    internal fun metrics(): MoonlightAudioMetrics = snapshot.copy(droppedSamples = lostSamples.get(), recovering = recovering)

    override fun stop() {
        lock.withLock {
            closing = true
            playing = false
            discardPending()
            track?.let { runCatching { it.pause(); it.flush() } }
        }
    }

    override fun cleanup() { finishCleanup() }

    internal fun finishCleanup(): Boolean {
        val worker = lock.withLock { closing = true; playing = false; recoveryThread }
        if (worker != null) {
            if (worker === Thread.currentThread()) return false
            runBestEffort { worker.join(1500L) }
            if (worker.isAlive) return false
        }
        return lock.withLock { recoveryThread = null; releaseLocked() }
    }

    private fun releaseLocked(): Boolean {
        playing = false
        discardPending()
        track?.let {
            runBestEffort { it.pause() }
            runBestEffort { it.flush() }
            if (runCatching { it.release() }.isFailure) return false
        }
        track = null
        return true
    }
}
