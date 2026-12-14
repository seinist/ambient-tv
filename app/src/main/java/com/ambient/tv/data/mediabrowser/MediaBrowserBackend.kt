package com.ambient.tv.data.mediabrowser

/** Ids of one Emby-family server carry its prefix, so two servers can never share an item id. */
open class MediaBrowserBackend(private val prefix: String) {
    fun id(raw: String): String = if (raw.startsWith(prefix)) raw else "$prefix$raw"
    fun raw(id: String): String = id.removePrefix(prefix)
    fun owns(id: String): Boolean = id.startsWith(prefix)
}
