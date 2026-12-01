package com.ambient.tv.ui.player

/** Preserve the original failure even if rollback itself fails. */
internal fun media3ShaderRollback(failure: Throwable, cleanup: () -> Unit) {
    try {
        cleanup()
    } catch (secondary: Throwable) {
        if (secondary !== failure) failure.addSuppressed(secondary)
    }
}

/** Attempt every cleanup independently and report the first failure. */
internal fun media3ReleaseShaderResources(vararg actions: () -> Unit) {
    var failure: Throwable? = null
    for (action in actions) {
        try {
            action()
        } catch (t: Throwable) {
            val primary = failure
            if (primary == null) failure = t else if (primary !== t) primary.addSuppressed(t)
        }
    }
    failure?.let { throw it }
}

/** One GL-context-owned resource batch. Construction is transactional; release is exactly once. */
internal class Media3ShaderResources {
    private val cleanup = mutableListOf<() -> Unit>()
    private var closed = false

    fun <T> acquire(create: () -> T, destroy: (T) -> Unit): T {
        check(!closed)
        val value = create()
        try {
            cleanup.add { destroy(value) }
        } catch (failure: Throwable) {
            media3ShaderRollback(failure) { destroy(value) }
            throw failure
        }
        return value
    }

    fun <T> build(block: Media3ShaderResources.() -> T): T = try {
        check(!closed)
        block()
    } catch (failure: Throwable) {
        media3ShaderRollback(failure) { release() }
        throw failure
    }

    fun release() {
        if (closed) return
        closed = true
        var failure: Throwable? = null
        for (i in cleanup.indices.reversed()) {
            try {
                cleanup[i]()
            } catch (t: Throwable) {
                val primary = failure
                if (primary == null) failure = t else if (primary !== t) primary.addSuppressed(t)
            }
        }
        cleanup.clear()
        failure?.let { throw it }
    }
}
