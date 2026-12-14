package com.ambient.tv.ui.player.backend

/** Stable session-local UI IDs for VLC 4's opaque native track identifiers. */
internal class VlcOpaqueTrackIds {
    private val ids = linkedMapOf<String, Int>()

    fun id(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt()
        is String -> ids.getOrPut(raw) { ids.size }
        else -> -1
    }

    fun raw(id: Int): String? = ids.entries.firstOrNull { it.value == id }?.key

    fun snapshot(): Map<String, Int> = ids.toMap()

    /** Called on a replacement controller before it is exposed to the UI. */
    fun restore(snapshot: Map<String, Int>) {
        ids.clear()
        ids.putAll(snapshot)
    }
}
