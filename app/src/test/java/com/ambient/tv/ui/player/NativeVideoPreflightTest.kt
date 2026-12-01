package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeVideoPreflightTest {
    @Test fun autoAttemptsNativeBeforeServerConversion() {
        assertEquals("mpv", nativeVideoPreflightBackend("auto", "auto", true, true, true))
    }

    @Test fun explicitNativeRendererDoesNotDependOnMediaCodecSupport() {
        assertEquals("mpv", nativeVideoPreflightBackend("mpv", "mpv", true, true, true))
        assertEquals("vlc", nativeVideoPreflightBackend("vlc", "vlc", true, false, false))
    }

    @Test fun explicitPlatformAndDolbyVisionRestrictionsRemainAuthoritative() {
        assertEquals("media3", nativeVideoPreflightBackend("media3", "media3", true, true, true))
        assertEquals("media3", nativeVideoPreflightBackend("auto", "media3", true, true, false))
        assertEquals("media3", nativeVideoPreflightBackend("mpv", "media3", true, true, false))
    }

    @Test fun supportedPlatformOrMissingNativeModuleDoesNotChangeRenderer() {
        assertEquals("auto", nativeVideoPreflightBackend("auto", "auto", false, true, true))
        assertEquals("auto", nativeVideoPreflightBackend("auto", "auto", true, false, true))
    }

    @Test fun failedItemProbeDoesNotProveOfflineServer() {
        assertEquals(NativeFailureRecovery.STREAM_FAILURE, nativeFailureRecovery(false, false, true, false))
        assertEquals(NativeFailureRecovery.STREAM_FAILURE, nativeFailureRecovery(true, false, true, false))
        assertEquals(NativeFailureRecovery.AUTH_REQUIRED, nativeFailureRecovery(false, true, true, false))
        assertEquals(NativeFailureRecovery.SERVER_OFFLINE, nativeFailureRecovery(false, false, false, false))
        assertEquals(NativeFailureRecovery.SERVER_OFFLINE, nativeFailureRecovery(false, false, true, true))
    }
}
