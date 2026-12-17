package com.ambient.tv.data.browse

import com.ambient.tv.data.files.FileKinds
import com.ambient.tv.data.mymedia.MyMediaPlaybackIndex.Target
import org.junit.Assert.assertEquals
import org.junit.Test

class MyMediaSourceHealthTest {
    @Test fun databaseAndUsbDoNotConsultNetworkHealth() {
        val file = Target("usb", "primary:film.mp4")
        fun noNetwork(id: String): SourceHealth = error("Unexpected network probe for $id")
        assertEquals(SourceHealth.ONLINE, myMediaSourceHealth(null, null, ::noNetwork))
        assertEquals(SourceHealth.ONLINE, myMediaSourceHealth(file, FileKinds.LOCAL, ::noNetwork))
        assertEquals(SourceHealth.OFFLINE, myMediaSourceHealth(file.copy(missing = true), FileKinds.LOCAL, ::noNetwork))
        assertEquals(SourceHealth.OFFLINE, myMediaSourceHealth(file, null, ::noNetwork))
    }

    @Test fun remoteFilesUseTheirOwnHost() {
        val file = Target("nas-a", "Movies/film.mp4")
        assertEquals(SourceHealth.OFFLINE, myMediaSourceHealth(file, "smb") { id ->
            assertEquals("nas-a", id)
            SourceHealth.OFFLINE
        })
    }
}
