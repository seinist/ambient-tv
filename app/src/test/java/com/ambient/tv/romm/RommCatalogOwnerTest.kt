package com.ambient.tv.romm

import org.junit.Assert.*
import org.junit.Test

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

    @Test fun serverSwitchClearsOldCatalogAndStatusButSameServerKeepsOfflineData() {
        val catalog = RommCatalog(fetchedAt = 123)
        val state = RommLibraryState("a", catalog, true, IllegalStateException("old"), 6)
        assertSame(state, state.forServerKey("a"))
        val next = state.forServerKey("b")
        assertEquals("b", next.serverKey)
        assertNull(next.catalog)
        assertFalse(next.refreshing)
        assertNull(next.error)
        assertEquals(7L, next.revision)
    }
}
