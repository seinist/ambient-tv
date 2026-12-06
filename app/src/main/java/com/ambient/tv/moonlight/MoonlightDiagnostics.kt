package com.ambient.tv.moonlight

/** Bound by UTF-16 units without splitting a supplementary Unicode character.
 * Reject control characters except the explicitly supported newline and tab. */
internal fun moonlightBoundedText(input: CharSequence): String = buildString {
    var i = 0
    // Bound the amount inspected even if a clipboard contains huge amounts of data.
    val limit = minOf(input.length, 4096)
    while (i < limit && length < 512) {
        val ch = input[i++]
        if (ch.isHighSurrogate()) {
            if (i < limit && input[i].isLowSurrogate()) {
                if (length + 2 > 512) break
                append(ch); append(input[i++])
            }
        } else if (!ch.isLowSurrogate() && (!ch.isISOControl() || ch == '\n' || ch == '\t')) append(ch)
    }
}

/** Explicit, redacted diagnostic snapshot. No account, host, app, or clipboard contents. */
internal fun moonlightDiagnosticReport(metrics: MoonlightStreamMetrics, displayHdr10: Boolean, displayMode: String,
                                       generation: Long = 0L): String =
    buildString {
        val video = metrics.video
        val audio = metrics.audio
        appendLine("Moonlight diagnostics v2")
        appendLine("session_generation=$generation measurement_id=${metrics.measurementId} sample_ns=${metrics.sampledAtNanos} decoder_generation=${video.decoderGeneration} audio_generation=${audio.audioGeneration}")
        appendLine("display_mode=$displayMode display_hdr10_capable=$displayHdr10")
        appendLine("decoder=${video.decoder} mime=${video.mime} size=${video.width}x${video.height} fps=${video.fps}")
        appendLine("compressed_input_path=${video.compressedInputPath} linear_block_copy_free_compatible=${video.linearBlockCopyFreeCompatible} native_direct_pictures=${video.nativeDirectPictures} native_array_fallback_pictures=${video.nativeArrayFallbackPictures} legacy_array_pictures=${video.legacyArrayPictures}")
        appendLine("hdr_signaled=${video.hdrSignaled} hdr_negotiated=${video.hdrNegotiated} hdr_configured=${video.hdr} hdr_pending=${video.hdrTransitionPending} decoder_hdr_evidence=${video.hdrOutputEvidence} color_standard=${video.outputColorStandard} color_transfer=${video.outputColorTransfer} color_range=${video.outputColorRange} hdr_static_bytes=${video.outputHdrStaticBytes}")
        appendLine("received=${video.received} missing=${video.missing} released=${video.rendered} dropped=${video.dropped} presented=${video.presented}")
        appendLine("input_rejected=${video.inputRejected} output_discarded=${video.outputDiscarded} decoder_render_callbacks=${video.presentationCallbacksInGeneration}")
        appendLine("output_fps=${metrics.outputFps.takeIf { metrics.outputFpsKnown }} presented_fps=${metrics.presentedFps.takeIf { metrics.presentedFpsKnown }} assembly_p95_ms=${video.assemblyP95Ms} release_p95_ms=${video.releaseP95Ms} presentation_p95_ms=${video.presentationP95Ms}")
        appendLine("rtt_ms=${metrics.rttMs} rtt_variance_ms=${metrics.rttVarianceMs} pending_video=${metrics.pendingVideoFrames.takeIf { it >= 0 }} input_dispatch_p95_ms=${metrics.inputDispatchP95Ms} pending_inputs=${metrics.pendingInputs}")
        appendLine("audio_rate=${audio.rate} channels=${audio.channels} underruns=${audio.underruns} dropped_samples=${audio.droppedSamples} queue_ms=${audio.estimatedQueuedMs} av_queue_difference_ms=${metrics.avQueueDifferenceMs}")
        appendLine("assembly_hist=${video.assemblyHistogram.joinToString(",")} release_hist=${video.releaseHistogram.joinToString(",")} presentation_hist=${video.presentationHistogram.joinToString(",")}")
        appendLine("input_oldest_hist=${metrics.inputOldestHistogram.joinToString(",")} input_latest_hist=${metrics.inputLatestHistogram.joinToString(",")} input_operation_hist=${metrics.inputOperationHistogram.joinToString(",")}")
        appendLine("Decoder/Surface observations only; not physical display or input-to-photon measurements.")
    }

/** The TLS library's reason for a failed pairing handshake, without addresses or pointers. */
internal fun pairingTlsDetail(error: Throwable): String? {
    val text = generateSequence(error) { it.cause }.take(4)
        .mapNotNull { it.message?.takeIf(String::isNotBlank) }
        .lastOrNull() ?: return null
    // OpenSSL codes such as "error:10000416:SSL routines:…" stay; pointers and addresses do not.
    return text
        .replace(Regex("0x[0-9a-fA-F]+"), "0x…")
        .replace(Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b"), "<ip>")
        .replace(Regex("(?<![\\w:])\\[?(?:[0-9a-fA-F]{0,4}:){2,}[0-9a-fA-F]{0,4}\\]?(%\\w+)?(?![\\w:])"), "<addr>")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(240)
}
