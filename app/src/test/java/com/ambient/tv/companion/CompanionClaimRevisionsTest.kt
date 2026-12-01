package com.ambient.tv.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionClaimRevisionsTest {
    @Test fun changingOneClaimDoesNotInvalidateOtherPhones() {
        val revisions = CompanionClaimRevisions()
        val first = revisions.claim("first")
        val second = revisions.claim("second")
        assertNotEquals(first, second)
        revisions.release("first")
        assertNull(revisions.revision("first"))
        val replacement = revisions.claim("first")
        assertTrue(replacement > first)
        assertTrue(replacement > second)
        assertEquals(second, revisions.revision("second"))
        assertEquals(replacement, revisions.revision("first"))
        assertTrue(runCatching { revisions.claim("first") }.isFailure)
        assertEquals(replacement, revisions.revision("first"))
    }

    @Test fun interactionChangeCreatesDistinctNewTicketsForAllLiveClaims() {
        val revisions = CompanionClaimRevisions()
        val initial = (0..3).associateWith { revisions.claim("phone-$it") }
        var previous = initial
        var latest = initial.values.maxOrNull()!!
        repeat(1000) {
            val context = revisions.advance()
            assertTrue(context > latest)
            val current = (0..3).associateWith { revisions.revision("phone-$it")!! }
            assertEquals(4, current.values.toSet().size)
            current.forEach { (phone, revision) ->
                assertTrue(revision > previous.getValue(phone))
                assertTrue(revision > context)
            }
            previous = current
            latest = current.values.maxOrNull()!!
        }
        revisions.release("phone-0")
        revisions.release("phone-0")
        revisions.advance()
        assertNull(revisions.revision("phone-0"))
        assertTrue(revisions.claim("phone-0") > latest)
    }
}
