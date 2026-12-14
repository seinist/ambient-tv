package com.ambient.tv.romm

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class RommCatalogOwnerTest {
    private data class Account(val key: String, val auth: String)

    @Test fun anOldRequestCannotPublishAfterAccountOrCredentialReplacement() {
        var epoch = 0L
        var account: Account? = Account("a", "secret-a")
        val original = checkNotNull(captureRommCatalogOwner({ epoch }, { account }, Account::key))
        assertTrue(original.isCurrent({ epoch }, { account }))
        account = Account("b", "secret-b")
        assertFalse(original.isCurrent({ epoch }, { account }))
        account = Account("a", "new-secret")
        assertFalse(original.isCurrent({ epoch }, { account }))
        account = original.account
        epoch++
        assertFalse(original.isCurrent({ epoch }, { account }))
        val replacement = checkNotNull(captureRommCatalogOwner({ epoch }, { account }, Account::key))
        account = null
        assertFalse(replacement.isCurrent({ epoch }, { account }))
    }

    @Test fun captureRejectsAnAccountThatChangesDuringTheRead() {
        var epoch = 0L
        assertNull(captureRommCatalogOwner({ epoch }, { epoch++; Account("a", "old") }, Account::key))
    }

    @Test fun retiredOwnerCannotStartAnotherExchangeOrPublishAfterIoDispatch() = runBlocking {
        var epoch = 0L
        val account = Account("a", "secret")
        val owner = checkNotNull(captureRommCatalogOwner({ epoch }, { account }, Account::key))
        val changes = MutableStateFlow(epoch)
        val check = { if (!owner.isCurrent({ epoch }, { account })) throw CancellationException("retired") }
        var exchanges = 0
        var published = false
        try {
            withRommRequestOwner(owner.revision, changes, check) {
                withContext(Dispatchers.IO) {
                    checkRommRequestCurrent()
                    exchanges++
                    epoch++
                    checkRommRequestCurrent()
                    exchanges++
                }
                published = true
            }
            fail("retired owner accepted")
        } catch (_: CancellationException) {
            assertEquals(1, exchanges)
            assertFalse(published)
        }
        // Independent, unowned setup requests do not inherit retired ownership.
        checkRommRequestCurrent()
    }

    @Test fun accountRetirementCancelsAlreadySuspendedWork() = runBlocking {
        val changes = MutableStateFlow(0L)
        val entered = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        val work = async {
            withRommRequestOwner(0L, changes, {}) {
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    released.complete(Unit)
                }
            }
        }
        entered.await()
        changes.value = 1L
        released.await()
        work.join()
        assertTrue(work.isCancelled)
    }

    @Test fun openingAgeCheckCannotAdmitRetiredOwnerOrSuppressNewEmptyCatalog() = runBlocking {
        var epoch = 0L
        var account = Account("a", "secret-a")
        val owner = checkNotNull(captureRommCatalogOwner({ epoch }, { account }, Account::key))
        val current = { candidate: RommCatalogOwner<Account> -> candidate.isCurrent({ epoch }, { account }) }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Long?>()
        val check = async {
            rommCatalogRefreshNeeded(owner, current, { pinned ->
                assertEquals(owner, pinned)
                entered.complete(Unit)
                release.await()
            }, { 1_000L }, 100L)
        }
        entered.await()
        account = Account("b", "secret-b")
        epoch++
        release.complete(0L)
        assertFalse(check.await())
        val replacement = checkNotNull(captureRommCatalogOwner({ epoch }, { account }, Account::key))
        assertTrue(rommCatalogRefreshNeeded(replacement, current, { pinned ->
            assertEquals(replacement, pinned)
            null
        }, { 1_000L }, 100L))
        assertFalse(rommCatalogRefreshNeeded(replacement, current, { 900L }, { 1_000L }, 100L))
        assertTrue(rommCatalogRefreshNeeded(replacement, current, { 899L }, { 1_000L }, 100L))
        assertFalse(rommCatalogRefreshNeeded(owner, current, { error("retired cache read") }, { 1_000L }, 100L))
    }

    @Test fun openingAgeCheckCancellationDoesNotAdmitRefresh() = runBlocking {
        val owner = RommCatalogOwner(0L, Account("a", "secret"), "a")
        val entered = CompletableDeferred<Unit>()
        val work = async {
            rommCatalogRefreshNeeded(owner, { true }, {
                entered.complete(Unit)
                awaitCancellation()
            }, { 1_000L }, 100L)
        }
        entered.await()
        work.cancel()
        work.join()
        assertTrue(work.isCancelled)
    }

    @Test fun serverSwitchClearsOldCatalogAndStatusButSameServerKeepsOfflineData() {
        val catalog = RommCatalog(fetchedAt = 123)
        val state = RommLibraryState("a", catalog, true, IllegalStateException("old"), 6, ownerRevision = 3)
        assertSame(state, state.forOwner("a", 3))
        val next = state.forOwner("b", 4)
        assertEquals("b", next.serverKey)
        assertNull(next.catalog)
        assertFalse(next.refreshing)
        assertNull(next.error)
        assertEquals(7L, next.revision)
        assertEquals(4L, next.ownerRevision!!)
    }

    @Test fun sameNamespaceReauthorizationKeepsOfflineCatalogButNotRetiredBusyOrError() {
        val catalog = RommCatalog(fetchedAt = 123)
        val retired = RommLibraryState("a", catalog, true, IllegalStateException("old"), 6, ownerRevision = 3)
        val next = retired.forOwner("a", 4)
        assertSame(catalog, next.catalog)
        assertFalse(next.refreshing)
        assertNull(next.error)
        assertEquals(7L, next.revision)
        assertEquals(4L, next.ownerRevision!!)
        assertSame(next, next.forOwner("a", 4))
        val empty = RommLibraryState("a", refreshing = true, ownerRevision = 3).forOwner("a", 4)
        assertNull(empty.catalog)
        assertFalse(empty.refreshing)
    }
}
