package com.ambient.tv.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnimatorDurationScaleSourceTest {
    private class Fixture {
        var setting = 1f
        var reads = 0
        var registrations = 0
        var removals = 0
        var changed: (() -> Unit)? = null
        var pending: (() -> Unit)? = null
        var pendingDelay = -1L
        var cancellations = 0
        val source = AnimatorDurationScaleSource(
            read = { reads++; setting },
            register = { onChange ->
                check(changed == null) { "duplicate observer" }
                registrations++
                changed = onChange
                val remove: () -> Unit = { removals++; changed = null }
                remove
            },
            schedule = { delayMs, block ->
                check(pending == null) { "duplicate release" }
                pendingDelay = delayMs
                pending = block
                val cancel: () -> Unit = { cancellations++; pending = null }
                cancel
            },
        )
        fun runPending() { val block = checkNotNull(pending); pending = null; block() }
    }

    @Test fun focusChangesShareOneRegistrationAndReleaseOnlyAfterTheLinger() {
        val f = Fixture()
        repeat(50) {
            f.source.acquire()
            f.source.release()
        }
        assertEquals(1, f.registrations)
        assertEquals(0, f.removals)
        assertEquals(AnimatorDurationScaleSource.LINGER_MS, f.pendingDelay)
        f.runPending()
        assertEquals(1, f.removals)
        assertNull(f.changed)
        f.source.acquire()
        assertEquals(2, f.registrations)
    }

    @Test fun overlappingUsersKeepTheObserverUntilTheLastOneLeaves() {
        val f = Fixture()
        f.source.acquire()
        f.source.acquire()
        f.source.release()
        assertNull(f.pending)
        f.source.release()
        f.source.release() // unbalanced release is ignored
        f.source.acquire()
        assertEquals(1, f.cancellations)
        assertNull(f.pending)
        assertEquals(1, f.registrations)
        assertEquals(0, f.removals)
    }

    @Test fun registrationClosesTheReadRaceAndChangesArePublished() {
        val f = Fixture()
        f.setting = 0f
        f.source.acquire()
        assertEquals(0f, f.source.scale.floatValue)
        f.setting = 2f
        checkNotNull(f.changed)()
        assertEquals(2f, f.source.scale.floatValue)
        assertEquals(2f, f.source.current())
    }

    @Test fun invalidSettingsReadAsDefaultScale() {
        val f = Fixture()
        f.source.acquire()
        for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            f.setting = invalid
            checkNotNull(f.changed)()
            assertEquals(1f, f.source.scale.floatValue)
        }
    }

    @Test fun unobservedValueIsNeverTrusted() {
        val f = Fixture()
        f.source.acquire()
        f.source.release()
        f.runPending()
        f.setting = 0f
        // No observer: a direct read and a primed first composition both see the new setting.
        assertEquals(0f, f.source.current())
        f.source.prime()
        assertEquals(0f, f.source.scale.floatValue)
        f.setting = 1f
        f.source.acquire()
        assertEquals(1f, f.source.scale.floatValue)
    }

    @Test fun primeDoesNotReadWhileObserved() {
        val f = Fixture()
        f.source.acquire()
        val reads = f.reads
        f.source.prime()
        assertEquals(reads, f.reads)
    }
}
