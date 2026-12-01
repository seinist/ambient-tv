@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.os.Build
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil

/** Own the GL names before checking errors, including partial compile/link failures. */
internal interface Media3FullscreenCompiler {
    fun createProgram(): Int
    fun createShader(type: Int): Int
    fun compile(shader: Int, source: String)
    fun attach(program: Int, shader: Int)
    fun link(program: Int)
    fun detach(program: Int, shader: Int)
    fun deleteShader(shader: Int)
    fun deleteProgram(program: Int)
    fun check()
}

private object Media3GlesFullscreenCompiler : Media3FullscreenCompiler {
    override fun createProgram() = GLES20.glCreateProgram()
    override fun createShader(type: Int) = GLES20.glCreateShader(type)
    override fun compile(shader: Int, source: String) {
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        check()
        if (status[0] != GLES20.GL_TRUE)
            throw VideoFrameProcessingException("Fullscreen shader compile failed: " + GLES20.glGetShaderInfoLog(shader))
    }
    override fun attach(program: Int, shader: Int) = GLES20.glAttachShader(program, shader)
    override fun link(program: Int) {
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        check()
        if (status[0] != GLES20.GL_TRUE)
            throw VideoFrameProcessingException("Fullscreen shader link failed: " + GLES20.glGetProgramInfoLog(program))
    }
    override fun detach(program: Int, shader: Int) = GLES20.glDetachShader(program, shader)
    override fun deleteShader(shader: Int) = GLES20.glDeleteShader(shader)
    override fun deleteProgram(program: Int) {
        // Match Media3 1.11.1 GlProgram.delete(): API 28 devices can crash in
        // glDeleteProgram (b/446675921). Context teardown owns that exception.
        if (Build.VERSION.SDK_INT != 28) GLES20.glDeleteProgram(program)
    }
    override fun check() = GlUtil.checkGlError()
}

/** A linked executable has no need to retain its detached shader objects. */
@Suppress("UNUSED_VALUE") // The attachment flags are read on exceptional exits.
internal fun media3CompileOwnedFullscreenProgram(
    vertexSource: String, fragmentSource: String,
    gl: Media3FullscreenCompiler = Media3GlesFullscreenCompiler,
): Int {
    var program = 0
    var vertex = 0
    var fragment = 0
    var vertexAttached = false
    var fragmentAttached = false
    try {
        program = gl.createProgram()
        gl.check()
        if (program == 0) throw VideoFrameProcessingException("Fullscreen program allocation returned zero")
        vertex = gl.createShader(GLES20.GL_VERTEX_SHADER)
        gl.check()
        if (vertex == 0) throw VideoFrameProcessingException("Fullscreen vertex allocation returned zero")
        gl.compile(vertex, vertexSource)
        gl.attach(program, vertex)
        vertexAttached = true
        gl.check()
        fragment = gl.createShader(GLES20.GL_FRAGMENT_SHADER)
        gl.check()
        if (fragment == 0) throw VideoFrameProcessingException("Fullscreen fragment allocation returned zero")
        gl.compile(fragment, fragmentSource)
        gl.attach(program, fragment)
        fragmentAttached = true
        gl.check()
        gl.link(program)
        // Detach only after a successful link; the executable is unchanged.
        gl.detach(program, vertex)
        vertexAttached = false
        gl.check()
        gl.detach(program, fragment)
        fragmentAttached = false
        gl.check()
        val vertexName = vertex
        vertex = 0
        gl.deleteShader(vertexName)
        gl.check()
        val fragmentName = fragment
        fragment = 0
        gl.deleteShader(fragmentName)
        gl.check()
        return program
    } catch (failure: Throwable) {
        // Cleanup actions are independent, so failure of one cannot strand the rest.
        // Do not retry deletion of a name after a GL error may have consumed it.
        if (vertexAttached) media3ShaderRollback(failure) { gl.detach(program, vertex); gl.check() }
        if (fragmentAttached) media3ShaderRollback(failure) { gl.detach(program, fragment); gl.check() }
        if (vertex != 0) media3ShaderRollback(failure) { gl.deleteShader(vertex); gl.check() }
        if (fragment != 0) media3ShaderRollback(failure) { gl.deleteShader(fragment); gl.check() }
        if (program != 0) media3ShaderRollback(failure) { gl.deleteProgram(program); gl.check() }
        throw failure
    }
}

internal fun media3DeleteOwnedFullscreenProgram(program: Int) {
    if (Build.VERSION.SDK_INT == 28) return
    Media3GlesFullscreenCompiler.deleteProgram(program)
    Media3GlesFullscreenCompiler.check()
}
