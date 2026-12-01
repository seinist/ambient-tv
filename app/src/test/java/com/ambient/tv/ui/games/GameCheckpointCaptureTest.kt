package com.ambient.tv.ui.games

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCheckpointCaptureTest {
    @Test fun noSramAndNoRequestedAutoIsNotAnErrorOrAWrite() {
        for (absent in listOf(null, ByteArray(0))) {
            val result = captureGameCheckpoint(16, 16, { absent }, null)
            assertEquals(null, result.sram)
            assertEquals(null, result.auto)
            assertEquals(null, result.failure)
        }
    }

    @Test fun independentSuccessfulBuffersSurviveFailureOfTheOtherCapture() {
        val bytes = byteArrayOf(1, 2, 3)
        val error = IOException("native capture failed")
        val stateOnly = captureGameCheckpoint(16, 16, { throw error }, { bytes })
        assertEquals(null, stateOnly.sram)
        assertTrue(stateOnly.auto === bytes)
        assertTrue(stateOnly.failure === error)
        val sramOnly = captureGameCheckpoint(16, 16, { bytes }, { throw error })
        assertTrue(sramOnly.sram === bytes)
        assertEquals(null, sramOnly.auto)
        assertTrue(sramOnly.failure === error)
    }

    @Test fun requestedAutoMustBeNonemptyAndBothPayloadsAreBounded() {
        val bytes = byteArrayOf(1, 2)
        for (absent in listOf(null, ByteArray(0))) {
            val result = captureGameCheckpoint(2, 2, { bytes }, { absent })
            assertTrue(result.sram === bytes)
            assertEquals(null, result.auto)
            assertTrue(result.failure is IOException)
        }
        val invalid = captureGameCheckpoint(1, 1, { bytes }, { bytes })
        assertEquals(null, invalid.sram)
        assertEquals(null, invalid.auto)
        assertTrue(invalid.failure is IOException)
        assertEquals(1, invalid.failure!!.suppressed.size)
        val valid = captureGameCheckpoint(2, 2, { bytes }, { bytes })
        assertTrue(valid.sram === bytes)
        assertTrue(valid.auto === bytes)
        assertEquals(null, valid.failure)
    }

    @Test fun duplicateFailureInstanceIsNotSelfSuppressed() {
        val error = IllegalStateException("same native failure")
        val result = captureGameCheckpoint(16, 16, { throw error }, { throw error })
        assertTrue(result.failure === error)
        assertEquals(0, error.suppressed.size)
    }
}
