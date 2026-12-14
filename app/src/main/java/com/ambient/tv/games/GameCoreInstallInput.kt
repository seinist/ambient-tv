package com.ambient.tv.games

import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** The installer owns its input, including failures before ZIP extraction or file creation. */
internal class CoreInstallInput(input: InputStream) : FilterInputStream(input) {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) super.close()
    }
}
