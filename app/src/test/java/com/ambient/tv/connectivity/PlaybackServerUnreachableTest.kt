package com.ambient.tv.connectivity

import com.ambient.tv.ui.common.MediaSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class PlaybackServerUnreachableTest {
    @Test
    fun `classifies local media systems`() {
        assertEquals(MediaSystem.FILES, PlaybackServerUnreachable.mediaSystemForRatingKey("files:src:YQ"))
        assertTrue(PlaybackServerUnreachable.appliesToLocalMedia("12345"))
        assertFalse(PlaybackServerUnreachable.appliesToLocalMedia("youtube:abc"))
        assertFalse(PlaybackServerUnreachable.appliesToLocalMedia("spotify:track:1"))
    }

    @Test
    fun `server rejection is not an offline response`() {
        for (code in listOf(400, 401, 403, 404, 406, 415, 422, 500))
            assertFalse(PlaybackServerUnreachable.isGatewayStatus(code))
        for (code in listOf(502, 503, 504))
            assertTrue(PlaybackServerUnreachable.isGatewayStatus(code))
        for (code in listOf(2000, 2003, 2004, 2005, 2006, 2007, 2008))
            assertFalse(PlaybackServerUnreachable.isNetworkErrorCode(code))
        for (code in listOf(1003, 2001, 2002))
            assertTrue(PlaybackServerUnreachable.isNetworkErrorCode(code))
    }

    @Test
    fun `detects network causes and messages`() {
        assertTrue(PlaybackServerUnreachable.isNetworkish(SocketTimeoutException("timeout"), null))
        assertTrue(PlaybackServerUnreachable.isNetworkish(UnknownHostException("host"), null))
        assertTrue(PlaybackServerUnreachable.isNetworkish(null, "Unexpected end of stream"))
        assertFalse(PlaybackServerUnreachable.isNetworkish(null, "Audio decoder failed"))
    }
}
