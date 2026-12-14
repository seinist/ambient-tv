package com.ambient.tv.data.emby

import com.ambient.tv.data.mediabrowser.MediaBrowserBackend

object EmbyBackend : MediaBrowserBackend("e:") {
    const val PREFIX = "e:"
}
