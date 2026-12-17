package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VlcStopTraceTest {
    @Test fun keepsOnlyLibVlcLinesOfTheLogcat() {
        // libVLC's Android logger, its stdout/stderr bridge and libvlcjni's Java side.
        assertTrue(VlcStopTrace.isLibVlcLine("12-16 18:00:30.990 22170 28501 D VLC     : [b2c4] main input: Stopping"))
        assertTrue(VlcStopTrace.isLibVlcLine("12-16 18:00:31.002 22170 28502 W VLC: [c0a8] mediacodec decoder: dequeue timed out"))
        assertTrue(VlcStopTrace.isLibVlcLine("12-16 18:00:31.010 22170 22170 E VLC-std : some stderr output"))
        assertTrue(VlcStopTrace.isLibVlcLine("12-16 18:00:31.011 22170 22170 E VLC/LibVLC: Can't load vlcjni library"))
        // Everything else of the app (and platform lines about it) stays out.
        assertFalse(VlcStopTrace.isLibVlcLine("12-16 18:00:30.944 22170 22170 I audio-route: Audio plan backend=vlc"))
        assertFalse(VlcStopTrace.isLibVlcLine("12-16 18:00:30.944 22170 22170 I app     : VLC native release settled in 15118 ms"))
        assertFalse(VlcStopTrace.isLibVlcLine("12-16 18:00:30.944 22170 22170 I VlcPlaybackView: AV-AUDIT VLC detach"))
        assertFalse(VlcStopTrace.isLibVlcLine("--------- beginning of main"))
        assertFalse(VlcStopTrace.isLibVlcLine(""))
    }
}
