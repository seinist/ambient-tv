package com.ambient.tv.ui.player

/** Deterministic guard for the instrumented measurement itself, before any network playback. */
internal fun verifyYouTubeStartupMotionEvidenceContracts() {
    val a = IntArray(768) { i ->
        0xff000000.toInt() or (((i * 37) and 255) shl 16) or
            (((i * 11) and 255) shl 8) or ((i * 71) and 255)
    }
    val b = IntArray(a.size) { a[(it + 7) % a.size] }
    val black = IntArray(a.size)
    val gray = IntArray(a.size) { 0x888888 }
    val noise = IntArray(a.size) { a[it] xor 1 }
    val sparse = a.copyOf().apply { repeat(6) { this[it] = b[it] } }
    val alpha = IntArray(a.size) { a[it] xor 0x7f000000 }
    val cases = mapOf(
        "motion" to youtubeStartupMotionEvidence(a, b),
        "frozen" to !youtubeStartupMotionEvidence(a, a),
        "black-to-texture" to !youtubeStartupMotionEvidence(black, b),
        "texture-to-black" to !youtubeStartupMotionEvidence(a, black),
        "uniform changes" to !youtubeStartupMotionEvidence(black, gray),
        "rounding noise" to !youtubeStartupMotionEvidence(a, noise),
        "sparse changes" to !youtubeStartupMotionEvidence(a, sparse),
        "alpha only" to !youtubeStartupMotionEvidence(a, alpha),
        "different sizes" to !youtubeStartupMotionEvidence(a, b.copyOf(64)),
        "empty" to !youtubeStartupMotionEvidence(IntArray(0), IntArray(0)),
        "tiny samples" to !youtubeStartupMotionEvidence(a.copyOf(63), b.copyOf(63)),
        "reverse motion" to youtubeStartupMotionEvidence(b, a),
    )
    cases.forEach { (name, pass) -> check(pass) { "Startup motion evidence: $name" } }
}
