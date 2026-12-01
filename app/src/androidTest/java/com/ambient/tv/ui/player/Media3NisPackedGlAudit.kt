@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import com.ambient.tv.ui.player.backend.MPV_IMAGE_SHADERS
import java.nio.ByteBuffer

/** Compare the production packed NIS path with the exact preceding two-plane shader. */
internal fun auditMedia3NisPackedParity(context: Context, log: (String) -> Unit) {
    if (!media3FragmentHighp()) {
        log("SKIP NIS packed parity: fragment highp unavailable")
        return
    }
    val resource = checkNotNull(MPV_IMAGE_SHADERS["nis"]?.resourceId)
    val coefficients = checkNotNull(media3NisCoefficients(context.resources.openRawResource(resource)
        .bufferedReader().use { it.readText() }))
    val planes = media3RavuLutPlanes(coefficients.values)
    val resources = media3LutGlResources(listOf(NIS_TWO_PLANE_REFERENCE), listOf(
        Media3LutUpload(planes.high, coefficients.width, coefficients.height),
        Media3LutUpload(planes.low, coefficients.width, coefficients.height),
    ))
    var comparisons = 0
    try {
        val reference = Media3SinglePassProgram.forLuts(resources, listOf("uCoefHigh", "uCoefLow"))
        try {
            for ((w, h) in listOf(1 to 1, 3 to 5, 17 to 11, 31 to 19, 64 to 48)) {
                for ((tw, th) in listOf(w to h, w * 2 to h * 2, w * 2 + 1 to h * 2 + 1)) {
                    val owner = Media3ShaderResources()
                    try {
                        owner.build {
                            val candidate = acquire({ Media3NisEffect(tw, th).toGlShaderProgram(context, false)
                                as BaseGlShaderProgram }, { it.release() })
                            val size = candidate.configure(w, h)
                            reference.configure(w, h, 1f)
                            val input = acquire({ GlUtil.createTexture(w, h, false) }, GlUtil::deleteTexture)
                            val output = acquire({ GlUtil.createTexture(size.width, size.height, false) }, GlUtil::deleteTexture)
                            val fbo = acquire({ GlUtil.createFboForTexture(output) }, GlUtil::deleteFbo)
                            val inputBytes = ByteBuffer.allocateDirect(w * h * 4)
                            val outputBytes = ByteBuffer.allocateDirect(size.width * size.height * 4)
                            fun render(draw: () -> Unit): ByteArray {
                                GlUtil.focusFramebufferUsingCurrentContext(fbo, size.width, size.height)
                                GLES20.glClearColor(0f, 0f, 0f, 0f)
                                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                                draw()
                                outputBytes.clear()
                                GLES20.glReadPixels(0, 0, size.width, size.height, GLES20.GL_RGBA,
                                    GLES20.GL_UNSIGNED_BYTE, outputBytes)
                                GlUtil.checkGlError()
                                outputBytes.position(0)
                                return ByteArray(outputBytes.capacity()).also { outputBytes.get(it) }
                            }
                            repeat(8) { pattern ->
                                inputBytes.clear()
                                for (y in 0 until h) for (x in 0 until w) {
                                    for (channel in 0..2) {
                                        val edge = when (pattern) {
                                            3 -> x >= w / 2
                                            4 -> y >= h / 2
                                            5 -> x + y >= (w + h) / 2
                                            6 -> x - y >= (w - h) / 2
                                            else -> (x + y) % 2 == 0
                                        }
                                        val value = when (pattern) {
                                            0 -> 112
                                            1 -> (x * 31 + y * 79 + channel * 53 + x * y * 17) and 255
                                            2 -> when (channel) {
                                                0 -> x * 255 / maxOf(1, w - 1)
                                                1 -> y * 255 / maxOf(1, h - 1)
                                                else -> (x + y) * 255 / maxOf(1, w + h - 2)
                                            }
                                            else -> if (edge) 224 else 32
                                        }
                                        inputBytes.put(value.toByte())
                                    }
                                    inputBytes.put(255.toByte())
                                }
                                inputBytes.flip()
                                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, inputBytes)
                                GlUtil.checkGlError()
                                val expected = render { reference.draw(input, 0f) {
                                    reference.setVec2("uCoef", planes.min, planes.range)
                                } }
                                val actual = render { candidate.drawFrame(input, comparisons.toLong() * 33_333L) }
                                check(expected.contentEquals(actual)) {
                                    "NIS packed parity mismatch at ${w}x$h to ${size.width}x${size.height}, pattern=$pattern"
                                }
                                check(actual.indices.filter { it % 4 == 3 }.all { actual[it] == 255.toByte() })
                                comparisons++
                            }
                        }
                    } finally {
                        owner.release()
                    }
                }
            }
        } finally {
            reference.release()
        }
    } finally {
        resources.release()
    }
    log("PASS NIS packed LUT: $comparisons exact RGBA8 output comparisons")
}

// Frozen reference from c9c99d80716ece3f2a8e48cac8b95482a6972716, default sharpness 0.25.
private const val NIS_TWO_PLANE_REFERENCE = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTexSampler;
uniform sampler2D uCoefHigh;
uniform sampler2D uCoefLow;
uniform vec2 uInputSize;
uniform vec2 uCoef;
varying vec2 vTexSamplingCoord;

const float kDetectRatio = 2.201171875;
const float kDetectThres = 0.062500000;
const float kMinContrastRatio = 2.000000000;
const float kRatioNorm = 0.125000000;
const float kSharpStartY = 0.449999988;
const float kSharpScaleY = 2.222222328;
const float kSharpStrengthMin = 0.099999994;
const float kSharpStrengthScale = 0.712500095;
const float kSharpLimitMin = 0.100000001;
const float kSharpLimitScale = 0.250000000;
const float kContrastBoost = 1.0;
const float kEps = 1.0;

float lumaOf(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float lumaAt(vec2 texel) { return lumaOf(texture2D(uTexSampler, (texel + 0.5) / uInputSize).rgb); }

// One texel of the 4x64 coefficient table: columns 0-1 coef_scaler, 2-3 coef_usm.
vec4 coef(float column, float phase) {
  vec2 uv = vec2((column + 0.5) / 4.0, (phase + 0.5) / 64.0);
  // 16-bit value from two bytes; factors below 1 keep mediump in range.
  vec4 q = texture2D(uCoefHigh, uv) * (65280.0 / 65535.0) + texture2D(uCoefLow, uv) * (255.0 / 65535.0);
  return q * uCoef.y + uCoef.x;
}

// GetEdgeMap on the 3x3 neighbourhood aRC (row R, column C) around one source pixel.
vec4 edgeMap(float a00, float a01, float a02, float a10, float a12, float a20, float a21, float a22) {
  float g0 = abs(a00 + a01 + a02 - a20 - a21 - a22);
  float g45 = abs(a10 + a00 + a01 - a21 - a22 - a12);
  float g90 = abs(a00 + a10 + a20 - a02 - a12 - a22);
  float g135 = abs(a10 + a20 + a21 - a01 - a02 - a12);
  float g090Max = max(g0, g90);
  float g090Min = min(g0, g90);
  float g45135Max = max(g45, g135);
  float g45135Min = min(g45, g135);
  if (g090Max + g45135Max == 0.0) return vec4(0.0);
  float e090 = min(g090Max / (g090Max + g45135Max), 1.0);
  float e45135 = 1.0 - e090;
  bool c090 = (g090Max > (g090Min * kDetectRatio)) && (g090Max > kDetectThres) && (g090Max > g45135Min);
  bool c45135 = (g45135Max > (g45135Min * kDetectRatio)) && (g45135Max > kDetectThres) && (g45135Max > g090Min);
  bool cg090 = g090Max == g0;
  bool cg45135 = g45135Max == g45;
  float fe090 = (c090 && c45135) ? e090 : 1.0;
  float fe45135 = (c090 && c45135) ? e45135 : 1.0;
  return vec4(
    (c090 && cg090) ? fe090 : 0.0,
    (c090 && !cg090) ? fe090 : 0.0,
    (c45135 && cg45135) ? fe45135 : 0.0,
    (c45135 && !cg45135) ? fe45135 : 0.0);
}

float calcLti(float p0, float p1, float p2, float p3, float p4, float p5, float phase) {
  bool selector = phase <= 32.0;
  float sel = selector ? p0 : p3;
  float aMin = min(min(p1, p2), sel);
  float aMax = max(max(p1, p2), sel);
  sel = selector ? p2 : p5;
  float bMin = min(min(p3, p4), sel);
  float bMax = max(max(p3, p4), sel);
  float aCont = aMax - aMin;
  float bCont = bMax - bMin;
  float contRatio = max(aCont, bCont) / (min(aCont, bCont) + kEps);
  return (1.0 - clamp((contRatio - kMinContrastRatio) * kRatioNorm, 0.0, 1.0)) * kContrastBoost;
}

// EvalPoly6: scaler taps plus luma-ramped, limited and LTI-damped USM taps.
float evalPoly6WithScaler(vec4 a, vec2 b, float phase, vec4 s0, vec4 s1) {
  // The axis-aligned filters reuse the normal filter's already decoded scaler taps.
  vec4 u0 = coef(2.0, phase);
  vec4 u1 = coef(3.0, phase);
  float y = dot(s0, a) + s1.x * b.x + s1.y * b.y;
  float yUsm = dot(u0, a) + u1.x * b.x + u1.y * b.y;
  float yScale = 1.0 - clamp((y - kSharpStartY) * kSharpScaleY, 0.0, 1.0);
  yUsm *= yScale * kSharpStrengthScale + kSharpStrengthMin;
  float limit = (yScale * kSharpLimitScale + kSharpLimitMin) * y;
  yUsm = min(limit, max(-limit, yUsm));
  yUsm *= calcLti(a.x, a.y, a.z, a.w, b.x, b.y, phase);
  return y + yUsm;
}

// Diagonal phases differ from the normal filter's phases; fetch their own scaler taps.
float evalPoly6(vec4 a, vec2 b, float phase) {
  return evalPoly6WithScaler(a, b, phase, coef(0.0, phase), coef(1.0, phase));
}

void main() {
  vec2 src = vTexSamplingCoord * uInputSize - 0.5;
  vec2 base = floor(src);
  float fx = src.x - base.x;
  float fy = src.y - base.y;
  float phX = floor(fx * 64.0);
  float phY = floor(fy * 64.0);

  // 6x6 luma support, p[i * 6 + j]: row i = y (base.y - 2 + i), column j = x (base.x - 2 + j).
  float p[36];
  for (int i = 0; i < 6; i++) {
    for (int j = 0; j < 6; j++) {
      p[i * 6 + j] = lumaAt(base + vec2(float(j - 2), float(i - 2)));
    }
  }

  // Edge map of the 2x2 source pixels around the output position, interpolated to it.
  vec4 e00 = edgeMap(p[7], p[8], p[9], p[13], p[15], p[19], p[20], p[21]);
  vec4 e01 = edgeMap(p[8], p[9], p[10], p[14], p[16], p[20], p[21], p[22]);
  vec4 e10 = edgeMap(p[13], p[14], p[15], p[19], p[21], p[25], p[26], p[27]);
  vec4 e11 = edgeMap(p[14], p[15], p[16], p[20], p[22], p[26], p[27], p[28]);
  vec4 w = mix(mix(e00, e01, fx), mix(e10, e11, fx), fy);
  float baseWeight = 1.0 - w.x - w.y - w.z - w.w;

  // FilterNormal: separable 6-tap scaler, vertical phase first.
  vec4 cy0 = coef(0.0, phY);
  vec4 cy1 = coef(1.0, phY);
  vec4 cx0 = coef(0.0, phX);
  vec4 cx1 = coef(1.0, phX);
  float v[6];
  for (int j = 0; j < 6; j++) {
    v[j] = dot(cy0, vec4(p[j], p[6 + j], p[12 + j], p[18 + j])) + cy1.x * p[24 + j] + cy1.y * p[30 + j];
  }
  float opY = (dot(cx0, vec4(v[0], v[1], v[2], v[3])) + cx1.x * v[4] + cx1.y * v[5]) * baseWeight;

  // AddDirFilters
  if (w.x > 0.0) {
    // 0 deg: same vertical scaler phase as FilterNormal.
    opY += evalPoly6WithScaler(
      vec4(mix(p[2], p[3], fx), mix(p[8], p[9], fx), mix(p[14], p[15], fx), mix(p[20], p[21], fx)),
      vec2(mix(p[26], p[27], fx), mix(p[32], p[33], fx)), phY, cy0, cy1) * w.x;
  }
  if (w.y > 0.0) {
    // 90 deg: same horizontal scaler phase as FilterNormal.
    opY += evalPoly6WithScaler(
      vec4(mix(p[12], p[18], fy), mix(p[13], p[19], fy), mix(p[14], p[20], fy), mix(p[15], p[21], fy)),
      vec2(mix(p[16], p[22], fy), mix(p[17], p[23], fy)), phX, cx0, cx1) * w.y;
  }
  if (w.z > 0.0) {
    // 45 deg
    float b45 = 0.5 + 0.5 * (fx - fy);
    float t1 = mix(p[13], p[8], b45);
    float t3 = mix(p[20], p[15], b45);
    float t5 = mix(p[27], p[22], b45);
    b45 -= 0.5;
    bool pos45 = b45 >= 0.0;
    float t0 = mix(p[7], pos45 ? p[2] : p[12], abs(b45));
    float t2 = mix(p[14], pos45 ? p[9] : p[19], abs(b45));
    float t4 = mix(p[21], pos45 ? p[16] : p[26], abs(b45));
    float t6 = mix(p[28], pos45 ? p[23] : p[33], abs(b45));
    float p45 = fx + fy;
    if (p45 >= 1.0) {
      opY += evalPoly6(vec4(t1, t2, t3, t4), vec2(t5, t6), floor((p45 - 1.0) * 64.0)) * w.z;
    } else {
      opY += evalPoly6(vec4(t0, t1, t2, t3), vec2(t4, t5), floor(p45 * 64.0)) * w.z;
    }
  }
  if (w.w > 0.0) {
    // 135 deg
    float b135 = 0.5 * (fx + fy);
    float t1 = mix(p[19], p[26], b135);
    float t3 = mix(p[14], p[21], b135);
    float t5 = mix(p[9], p[16], b135);
    b135 -= 0.5;
    bool pos135 = b135 >= 0.0;
    float t0 = mix(p[25], pos135 ? p[32] : p[18], abs(b135));
    float t2 = mix(p[20], pos135 ? p[27] : p[13], abs(b135));
    float t4 = mix(p[15], pos135 ? p[22] : p[8], abs(b135));
    float t6 = mix(p[10], pos135 ? p[17] : p[3], abs(b135));
    float p135 = 1.0 + (fx - fy);
    if (p135 >= 1.0) {
      opY += evalPoly6(vec4(t1, t2, t3, t4), vec2(t5, t6), floor((p135 - 1.0) * 64.0)) * w.w;
    } else {
      opY += evalPoly6(vec4(t0, t1, t2, t3), vec2(t4, t5), floor(p135 * 64.0)) * w.w;
    }
  }

  // Bilinear tap at the output position plus the luma correction (MPV: op.x += corr).
  vec3 rgb = texture2D(uTexSampler, vTexSamplingCoord).rgb;
  gl_FragColor = vec4(clamp(rgb + (opY - lumaOf(rgb)), 0.0, 1.0), 1.0);
}
"""
