package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaServerWizardStepsTest {
    @Test
    fun nextNeedsAnAddressAndPasswordSignInAUserName() {
        assertFalse(mediaServerStepReady(MediaServerStep.SERVER, " ", MediaServerLogin.CODE, ""))
        assertTrue(mediaServerStepReady(MediaServerStep.SERVER, "192.168.1.20", MediaServerLogin.CODE, ""))
        assertFalse(mediaServerStepReady(MediaServerStep.LOGIN, "nas", MediaServerLogin.PASSWORD, ""))
        assertTrue(mediaServerStepReady(MediaServerStep.LOGIN, "nas", MediaServerLogin.PASSWORD, "anna"))
        // A code sign-in finishes on its own once confirmed; there is no button to press.
        assertFalse(mediaServerStepReady(MediaServerStep.LOGIN, "nas", MediaServerLogin.CODE, "anna"))
    }

    @Test
    fun plexNeedsNoAddressForItsAccountAndNoTokenForAServer() {
        assertTrue(mediaServerStepReady(MediaServerStep.SERVER, "", MediaServerLogin.CODE, "", hostRequired = false, credentialRequired = false))
        assertFalse(mediaServerStepReady(MediaServerStep.LOGIN, "", MediaServerLogin.PASSWORD, "", hostRequired = false, credentialRequired = false))
        assertTrue(mediaServerStepReady(MediaServerStep.LOGIN, "192.168.1.20", MediaServerLogin.PASSWORD, "", hostRequired = false, credentialRequired = false))
    }

    @Test
    fun aSignedInAccountMovesTheSignInStepToTheResult() {
        assertEquals(MediaServerStep.DONE, mediaServerStepAfterSignIn(MediaServerStep.LOGIN, configured = true))
        assertEquals(MediaServerStep.LOGIN, mediaServerStepAfterSignIn(MediaServerStep.LOGIN, configured = false))
        assertEquals(MediaServerStep.SERVER, mediaServerStepAfterSignIn(MediaServerStep.SERVER, configured = true))
    }

    @Test
    fun addressShowsSchemePortAndPath() {
        assertEquals("https://jf.example.org:8920/jellyfin", mediaServerAddress(" jf.example.org ", "8920", "jellyfin", true))
        assertEquals("http://192.168.1.20", mediaServerAddress("192.168.1.20", "", "", false))
    }
}
