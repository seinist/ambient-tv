package com.ambient.tv.util

// Seek-audit copy of app/src/main/java/com/ambient/tv/util/RunBestEffort.kt for the production
// VlcTimedMetadataReceiver.kt this harness compiles. Same behaviour; written without the app's
// unnamed-variable syntax because the harness builds with AGP's bundled Kotlin compiler.
/** Runs an operation whose failure can be ignored without interrupting the caller. */
internal inline fun <T> runBestEffort(block: () -> T) {
    runCatching(block)
}
