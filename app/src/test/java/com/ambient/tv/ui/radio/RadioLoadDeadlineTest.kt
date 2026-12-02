package com.ambient.tv.ui.radio

import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RadioLoadDeadlineTest {
    @Test fun anAnswerInTimeIsReturnedUnchanged() = runBlocking {
        assertEquals(listOf("rock", "jazz"), radioLoadWithinDeadline(1_000L) { listOf("rock", "jazz") })
    }

    @Test fun aLoadThatNeverAnswersEndsAsAnOrdinaryFailure() = runBlocking {
        try {
            radioLoadWithinDeadline<List<String>>(50L) { awaitCancellation() }
            fail("A silent mirror must not keep the page loading")
        } catch (error: IOException) {
            // The page's failure branch only runs for non-cancellation errors; an IOException
            // can never be a CancellationException, so catching it proves exactly that.
            assertTrue(error.message.orEmpty().contains("did not answer"))
        }
    }

    @Test fun aRealFailureKeepsItsOwnError() = runBlocking {
        val failure = IllegalStateException("HTTP 503")
        try {
            radioLoadWithinDeadline<List<String>>(1_000L) { throw failure }
            fail("The original error must reach the caller")
        } catch (error: IllegalStateException) {
            // Coroutine stack-trace recovery may hand over a copy whose cause is the original.
            assertEquals("HTTP 503", error.message)
        }
    }
}
