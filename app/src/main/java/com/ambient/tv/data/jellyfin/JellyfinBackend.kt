package com.ambient.tv.data.jellyfin

import com.ambient.tv.data.mediabrowser.MediaBrowserBackend

object JellyfinBackend : MediaBrowserBackend("j:") {
    const val PREFIX = "j:"
}
