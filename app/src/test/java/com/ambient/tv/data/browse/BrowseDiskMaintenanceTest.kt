package com.ambient.tv.data.browse

import org.junit.Assert.*
import org.junit.Test

class BrowseDiskMaintenanceTest {
    @Test fun revokedMaintenanceDoesNotRequireAnotherPublication() {
        val work = BrowseDiskMaintenance()
        var writes = 0
        var attempts = 0
        work.runIfPending { fail("Unexpected prune before commit") }
        writes++
        work.onCommit()
        repeat(3) {
            val revoked = IllegalStateException("foreground busy")
            try {
                work.runIfPending { attempts++; throw revoked }
                fail("Expected revocation")
            } catch (failure: IllegalStateException) {
                assertSame(revoked, failure)
            }
            assertTrue(work.pending)
        }
        work.runIfPending { attempts++ }
        assertFalse(work.pending)
        work.runIfPending { fail("Completed maintenance must not run again") }
        assertEquals(1, writes)
        assertEquals(4, attempts)
    }

    @Test fun commitsCoalesceAndPersistentErrorCanBeRetired() {
        val work = BrowseDiskMaintenance()
        repeat(100) { work.onCommit() }
        var attempts = 0
        work.runIfPending { attempts++ }
        assertEquals(1, attempts)
        work.onCommit()
        work.discardFailedAttempt()
        assertFalse(work.pending)
        work.runIfPending { fail("Retired attempt must not spin") }
        work.onCommit()
        work.runIfPending { attempts++ }
        assertEquals(2, attempts)
        assertFalse(work.pending)
    }
}
