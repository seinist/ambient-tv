@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.LanczosResample

/**
 * Media3 constructs programs asynchronously on the GL thread. The policy belongs
 * to the submitted effect, not to the last player to publish an effect chain.
 * A construction scope also covers synchronous nested scalers (SSimSuperRes).
 * No precision state is retained between program constructions or frame draws.
 */
internal object Media3EffectPrecision {
    private class Scope(val halfFloatPasses: Boolean) {
        var supported: Boolean? = null
    }

    private val current = ThreadLocal<Scope>()

    fun <T> withPolicy(halfFloatPasses: Boolean, create: () -> T): T {
        val previous = current.get()
        current.set(Scope(halfFloatPasses))
        try {
            return create()
        } finally {
            if (previous == null) current.remove() else current.set(previous)
        }
    }

    fun resolve(useHdr: Boolean, supportsHalfFloat: () -> Boolean): Boolean {
        // This is the actual Media3 HDR input flag, never our SDR precision preference.
        if (useHdr) return true
        val scope = current.get() ?: return false
        if (!scope.halfFloatPasses) return false
        // Program construction stays on the current GL context, including nested
        // synchronous scalers. Reuse its capability for base and intermediate precision.
        return scope.supported ?: supportsHalfFloat().also { scope.supported = it }
    }
}

internal class Media3PrecisionEffect(
    internal val delegate: GlEffect,
    internal val halfFloatPasses: Boolean,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        delegate.isNoOp(inputWidth, inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Media3EffectPrecision.withPolicy(halfFloatPasses) {
            delegate.toGlShaderProgram(context, useHdr)
        }
}

/** Keep Media3's built-in matrix and Lanczos identities for its own effect optimizations. */
internal fun media3BindEffectPrecision(effect: Effect, halfFloatPasses: Boolean): Effect =
    when (effect) {
        is Brightness, is Contrast, is HslAdjustment, is LanczosResample -> effect
        is GlEffect -> Media3PrecisionEffect(effect, halfFloatPasses)
        else -> effect
    }
