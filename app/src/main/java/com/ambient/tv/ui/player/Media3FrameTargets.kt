@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.util.GlUtil

/** State owned only for one uninterrupted multipass draw, never across Media3 frames. */
internal class Media3FrameTargets {
    private val savedFramebuffer = IntArray(1)
    private val savedViewport = IntArray(4)
    private val borrowedReadFramebuffer = IntArray(1)
    private var bindingKnown = false
    private var target = GLES20.GL_FRAMEBUFFER
    private var currentFbo = 0
    private var x = 0
    private var y = 0
    private var width = 0
    private var height = 0

    fun capture(es3: Boolean) {
        // GLES3 draw binding is independent of the read binding. GLES2 uses the combined target.
        target = if (es3) GLES30.GL_DRAW_FRAMEBUFFER else GLES20.GL_FRAMEBUFFER
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, savedFramebuffer, 0)
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, savedViewport, 0)
        GlUtil.checkGlError()
        currentFbo = savedFramebuffer[0]
        x = savedViewport[0]
        y = savedViewport[1]
        width = savedViewport[2]
        height = savedViewport[3]
        bindingKnown = true
    }

    fun focus(fbo: Int, width: Int, height: Int) = focus(fbo, 0, 0, width, height, false)

    fun output() = focus(savedFramebuffer[0], savedViewport[0], savedViewport[1],
        savedViewport[2], savedViewport[3], false)

    private fun focus(fbo: Int, x: Int, y: Int, width: Int, height: Int, force: Boolean) {
        val rebind = force || !bindingKnown
        if (rebind || currentFbo != fbo) GLES20.glBindFramebuffer(target, fbo)
        if (rebind || this.x != x || this.y != y || this.width != width || this.height != height) {
            GLES20.glViewport(x, y, width, height)
        }
        GlUtil.checkGlError()
        currentFbo = fbo
        this.x = x
        this.y = y
        this.width = width
        this.height = height
        bindingKnown = true
    }

    fun restoreAfterFailure() = focus(savedFramebuffer[0], savedViewport[0], savedViewport[1],
        savedViewport[2], savedViewport[3], true)

    /**
     * A nested synchronous scaler can bind both framebuffer targets or change the viewport.
     * Its draw state is not ours to cache; the next focus must rebind unconditionally.
     * On ES3 preserve the independent read binding even for legacy nested scalers.
     */
    fun externalDraw(draw: () -> Unit) {
        val restoreRead = target == GLES30.GL_DRAW_FRAMEBUFFER
        if (restoreRead) {
            GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, borrowedReadFramebuffer, 0)
            GlUtil.checkGlError()
        }
        bindingKnown = false
        try {
            draw()
        } catch (failure: Throwable) {
            if (restoreRead) media3ShaderRollback(failure) { restoreBorrowedRead() }
            throw failure
        }
        if (restoreRead) restoreBorrowedRead()
    }

    private fun restoreBorrowedRead() {
        GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, borrowedReadFramebuffer[0])
        GlUtil.checkGlError()
    }

    /** Other framebuffer/viewport changes inside draw must go through externalDraw. */
    inline fun render(es3: Boolean, draw: Media3FrameTargets.() -> Unit) {
        capture(es3)
        try {
            draw()
            output()
        } catch (failure: Throwable) {
            // A failed GL call may have modified state before reporting the error.
            // Force restoration and keep the original exception if restoration fails.
            media3ShaderRollback(failure) { restoreAfterFailure() }
            throw failure
        }
    }
}
