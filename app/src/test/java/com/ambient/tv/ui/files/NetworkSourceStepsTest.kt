package com.ambient.tv.ui.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSourceStepsTest {
    @Test
    fun newSourceStartsWithTheAddressAndAnExistingOneOnReview() {
        assertEquals(SourceStep.ADDRESS, sourceStartStep(existing = false))
        assertEquals(SourceStep.REVIEW, sourceStartStep(existing = true))
    }

    @Test
    fun onlyTheAddressStepNeedsInput() {
        assertFalse(sourceStepReady(SourceStep.ADDRESS, " "))
        assertTrue(sourceStepReady(SourceStep.ADDRESS, "192.168.1.20"))
        assertTrue(sourceStepReady(SourceStep.LOGIN, ""))
        assertTrue(sourceStepReady(SourceStep.CONNECTION, ""))
    }
}
