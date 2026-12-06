package com.ambient.tv.diagnostics

import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

/** Fixed labels only. Android enables these slices when collecting app traces. */
internal object StartupTrace {
    private val nextCookie = AtomicInteger()

    inline fun <T> section(label: String, block: () -> T): T {
        if (!Trace.isEnabled()) return block()
        Trace.beginSection(label)
        try {
            return block()
        } finally {
            Trace.endSection()
        }
    }

    suspend inline fun <T> span(label: String, crossinline block: suspend () -> T): T {
        if (!Trace.isEnabled()) return block()
        val cookie = nextCookie.incrementAndGet()
        Trace.beginAsyncSection(label, cookie)
        try {
            return block()
        } finally {
            Trace.endAsyncSection(label, cookie)
        }
    }

    fun event(label: String) = section(label) {}
}
