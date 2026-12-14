package com.ambient.tv.ui.player.backend

internal fun svpRate(value: Double): String =
    String.format(java.util.Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

/**
 * What SVP is doing right now, for the panel (localized) and Stats for Nerds (English).
 * [reason] is null while frames are interpolated.
 */
data class SvpState(
    val mode: String,
    val custom: Boolean = false,
    val reason: SvpInactiveReason? = null,
    val sourceFps: Double? = null,
    val targetFps: Double? = null,
    /** 1 CPU, 2 Vulkan, 0 unknown. */
    val backend: Int = 0,
    /** Actual native transport, if reported by the running adapter. */
    val transport: String? = null,
) {
    val active: Boolean get() = reason == null
}

/** "23.976 → 60 fps" once both rates are known. */
internal fun svpRates(source: Double?, target: Double?): String? {
    val s = source?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val t = target?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    return "${svpRate(s)} → ${svpRate(t)} fps"
}

/**
 * SVP is planned for this source and still warming up (start, after a seek): the originals play
 * while it starts. The chip shows already and pulses ([svpBadgeLabel]).
 */
internal fun svpBadgeWarming(state: SvpState?): Boolean =
    state?.reason == SvpInactiveReason.STARTING && state.targetFps?.let { it.isFinite() && it > 0.0 } == true

/**
 * OSD chip while frames are interpolated or SVP warms up for them ([svpBadgeWarming]); null
 * otherwise, including a transient timing passthrough, so the codec bar never advertises SVP
 * that is not running or about to.
 * TV: "SVP 23.976 → 60". [compact] (handheld): "SVP 60", the source rate is in the FPS chip.
 */
internal fun svpBadgeLabel(state: SvpState?, compact: Boolean = false): String? {
    if (state?.active != true && !svpBadgeWarming(state)) return null
    state ?: return null
    val s = state.sourceFps?.takeIf { it.isFinite() && it > 0.0 }
    val t = state.targetFps?.takeIf { it.isFinite() && it > 0.0 }
    return when {
        t == null -> "SVP"
        compact -> "SVP ${svpRate(t)}"
        s != null -> "SVP ${svpRate(s)} → ${svpRate(t)}"
        else -> "SVP"
    }
}

/**
 * OSD chip while mpv smoothing presents a picture per vsync, like SVP's: "Smoothing 23.976 → 60",
 * [compact] (handheld) "Smoothing 60". Null when it does not run or a rate is unknown.
 */
internal fun smoothingBadgeLabel(label: String, rates: Pair<Double, Double>?, compact: Boolean = false): String? {
    val s = rates?.first?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val t = rates.second.takeIf { it.isFinite() && it > 0.0 } ?: return null
    return if (compact) "$label ${svpRate(t)}" else "$label ${svpRate(s)} → ${svpRate(t)}"
}

/**
 * Builds the state from the engine's facts. [decision] is the static policy for the current
 * source; [runtimeReason] comes from the adapter (MPV metadata, VLC frame counter).
 */
internal fun svpState(
    mode: String,
    custom: Boolean,
    unavailable: SvpInactiveReason?,
    overloaded: Boolean,
    decision: SvpDecision,
    inChain: Boolean,
    runtimeReason: SvpInactiveReason?,
    backend: Int = 0,
    transport: String? = null,
): SvpState? {
    if (mode == "off") return null
    val run = decision as? SvpDecision.Run
    val reason = unavailable
        ?: SvpInactiveReason.OVERLOAD.takeIf { overloaded }
        ?: (decision as? SvpDecision.Skip)?.reason
        ?: runtimeReason
        // Planned but not attached yet (filter chain still being rebuilt).
        ?: SvpInactiveReason.STARTING.takeIf { !inChain }
    return SvpState(mode, custom, reason, run?.source, run?.target, backend, transport)
}

/** English line for Stats for Nerds and the FPS overlay. Null when SVP is switched off. */
internal fun svpTransportLabel(transport: String?): String? = when (transport) {
    "host-i420" -> "Copy-back"
    "hardware-resident" -> "Zero-Copy"
    else -> null
}

internal fun formatSvpStatus(state: SvpState?): String? {
    state ?: return null
    val reason = state.reason
    if (reason == null) {
        val mode = if (state.custom) "custom" else state.mode
        val backend = when (state.backend) { 1 -> "CPU"; 2 -> "Vulkan"; else -> null }
        return listOfNotNull(svpRates(state.sourceFps, state.targetFps) ?: "on", mode, backend, svpTransportLabel(state.transport)).joinToString(" · ")
    }
    return when (reason) {
        SvpInactiveReason.ENGINE -> "unavailable (player)"
        SvpInactiveReason.PERFORMANCE_MODE -> "unavailable (performance mode)"
        SvpInactiveReason.LIBRARY -> "unavailable (library)"
        SvpInactiveReason.HDR -> "unavailable (HDR)"
        SvpInactiveReason.RESOLUTION -> "off (resolution limit)"
        SvpInactiveReason.SOURCE_RATE_LIMIT -> "off (source > 30 fps)"
        SvpInactiveReason.SOURCE_RATE_UNKNOWN -> "waiting for source rate"
        SvpInactiveReason.DISPLAY_RATE_UNKNOWN -> "display rate unknown"
        SvpInactiveReason.NOT_NEEDED -> "not needed (source ≥ target)"
        SvpInactiveReason.FORMAT -> "passthrough (format)"
        SvpInactiveReason.TIMING -> "passthrough (timing)"
        SvpInactiveReason.PASSTHROUGH -> "passthrough"
        SvpInactiveReason.STARTING -> "starting"
        SvpInactiveReason.OVERLOAD -> "off (load)"
    }
}

/**
 * Engine busy share between two samples of the cumulative analysis+synthesis time, in percent.
 * Null for the first sample, a rebuilt engine (counters restart) or no elapsed time. Several
 * engine threads can exceed 100 %.
 */
/**
 * Motion search time per source picture between two (analysis µs, source pictures) samples, in
 * ms. Null on the first sample, across an engine reset (counters went back) or without pictures.
 */
internal fun mpvSvpSearchMsPerPicture(previous: Pair<Long, Long>?, analysisUs: Long, inputs: Long): Double? {
    val (thenUs, thenInputs) = previous ?: return null
    val pictures = inputs - thenInputs
    val spentUs = analysisUs - thenUs
    if (pictures <= 0L || spentUs < 0L) return null
    return spentUs / 1000.0 / pictures
}

/**
 * MPV's automatic profile fallback: the preset's analysis is lighter only while an own analysis
 * profile runs (not while the quality probe already uses the preset's analysis).
 */
internal fun svpAutoLightHelps(options: com.ambient.tv.data.local.SvpOptions, probing: Boolean): Boolean = options.isCustom && !probing

/** "Search 112 / 42 ms" against the source frame, and whether the profile is the bottleneck. */
internal fun svpSearchTooHeavy(searchMs: Double?, frameMs: Double?): Boolean =
    searchMs != null && frameMs != null && frameMs > 0.0 && searchMs > frameMs

internal fun mpvSvpEngineShare(previous: Pair<Long, Long>?, nowMs: Long, costUs: Long): Double? {
    val (thenMs, thenUs) = previous ?: return null
    val elapsedMs = nowMs - thenMs
    val spentUs = costUs - thenUs
    if (elapsedMs <= 0L || spentUs < 0L) return null
    return (spentUs / 10.0 / elapsedMs).coerceAtMost(999.0)
}
