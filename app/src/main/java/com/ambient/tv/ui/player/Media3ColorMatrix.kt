@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.media3.effect.RgbMatrix

/**
 * Colour cast correction for decoders/drivers that converted video with the other matrix, the
 * same coefficients as MPV's quality_matrix_*.glsl hooks: R'G'B'(target) = M(target) *
 * inverse(M(decoded)) * R'G'B'(decoded). Media3's default SDR working colour space keeps the
 * input's gamma-encoded transfer, as MPV applies these on gamma-encoded RGB.
 */
internal val MEDIA3_COLOR_MATRIX_ROWS: Map<String, Array<FloatArray>> = mapOf(
    // Reddish, too warm HD/4K picture: BT.709 video decoded with the BT.601 matrix.
    "601_to_709" to arrayOf(
        floatArrayOf(1.086400f, -0.072349f, -0.014051f),
        floatArrayOf(0.096546f, 0.845052f, 0.058402f),
        floatArrayOf(-0.014106f, -0.027694f, 1.041800f),
    ),
    // Pale SD picture: BT.601 video decoded with the BT.709 matrix.
    "709_to_601" to arrayOf(
        floatArrayOf(0.913600f, 0.078478f, 0.007922f),
        floatArrayOf(-0.105040f, 1.172167f, -0.067127f),
        floatArrayOf(0.009578f, 0.032222f, 0.958200f),
    ),
)

/** The 4x4 column-major matrix Media3's [RgbMatrix] expects (alpha untouched). */
internal fun media3ColorMatrix(kind: String): FloatArray {
    val rows = MEDIA3_COLOR_MATRIX_ROWS[kind] ?: throw IllegalArgumentException("Unknown colour matrix $kind")
    val matrix = FloatArray(16)
    for (row in 0 until 3) for (column in 0 until 3) matrix[column * 4 + row] = rows[row][column]
    matrix[15] = 1f
    return matrix
}

/** One cheap pass on source pixels; Media3 merges it with neighbouring matrix effects. */
internal fun media3ColorMatrixEffect(kind: String): RgbMatrix {
    val matrix = media3ColorMatrix(kind)
    return RgbMatrix { _, _ -> matrix }
}
