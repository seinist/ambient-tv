package com.ambient.tv.ui.common

import androidx.compose.runtime.mutableStateListOf

/**
 * Small in-memory pool of artwork the user has actually browsed in this app session.
 * The screensaver never needs to wake a backend just to decorate an idle screen.
 */
object ScreensaverArtworkRegistry {
    private const val MAX_ITEMS = 24
    val urls = mutableStateListOf<String>()

    fun offer(vararg candidates: String?) {
        for (candidate in candidates) offerScreensaverArtwork(urls, candidate)
        trimToBound()
    }

    fun offerAll(candidates: Iterable<String?>) {
        for (candidate in candidates) {
            offerScreensaverArtwork(urls, candidate)
            trimToBound()
        }
    }

    private fun trimToBound() {
        while (urls.size > MAX_ITEMS) urls.removeAt(urls.lastIndex)
    }
}

/** Move a valid candidate to the head; an already-frontmost URL needs no snapshot writes. */
internal fun offerScreensaverArtwork(urls: MutableList<String>, candidate: String?) {
    val url = candidate?.trim()?.takeIf(String::isNotEmpty) ?: return
    val existing = urls.indexOf(url)
    if (existing == 0) return
    if (existing > 0) urls.removeAt(existing)
    urls.add(0, url)
}
