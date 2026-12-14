package com.ambient.tv.util

/** Runs an operation whose failure can be ignored without interrupting the caller. */
internal inline fun <T> runBestEffort(block: () -> T) {
    val _ = runCatching(block)
}
