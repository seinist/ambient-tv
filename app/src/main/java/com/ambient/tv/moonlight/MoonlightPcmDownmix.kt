package com.ambient.tv.moonlight

/** GameStream order: FL, FR, FC, LFE, rear L/R, then side L/R.
 * Keep both output channels at the same fixed gain with enough headroom for
 * coherent full-scale input. No per-frame gain pumping or hard clipping.
 * Keep the coefficients and operation order in sync with native patch 0013.
 * Caller owns and bounds both arrays; no allocation in this packet hot path.
 */
internal fun moonlightDownmixStereo(input: ShortArray, output: ShortArray, frames: Int, channels: Int) {
    val gain = if (channels == 8) 1f / 3.164f else 1f / 2.664f
    for (i in 0 until frames) {
        val j = i * channels
        val center = input[j + 2] * .707f
        val bass = input[j + 3] * .25f
        var left = input[j].toFloat() + center + bass + input[j + 4] * .707f
        var right = input[j + 1].toFloat() + center + bass + input[j + 5] * .707f
        if (channels == 8) {
            left += input[j + 6] * .5f
            right += input[j + 7] * .5f
        }
        output[i * 2] = (left * gain).toInt().coerceIn(-32768, 32767).toShort()
        output[i * 2 + 1] = (right * gain).toInt().coerceIn(-32768, 32767).toShort()
    }
}
