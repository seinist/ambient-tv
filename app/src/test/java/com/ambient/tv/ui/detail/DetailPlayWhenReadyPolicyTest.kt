package com.ambient.tv.ui.detail

import org.junit.Assert.*
import org.junit.Test

class DetailPlayWhenReadyPolicyTest {
    @Test fun wakeThenFreshMetadataStartsExactlyAfterVerification() {
        // NAS off; explicit WOL/access check.
        assertEquals(DetailPlayWhenReadyDecision.WAIT, detailPlayWhenReadyDecision(true, true, false, true, false))
        // Host responds, connectionChecking becomes false, metadataRefreshing remains true.
        assertEquals(DetailPlayWhenReadyDecision.WAIT, detailPlayWhenReadyDecision(true, true, false, false, false))
        // A temporary metadata failure has a retry scheduled.
        assertEquals(DetailPlayWhenReadyDecision.WAIT, detailPlayWhenReadyDecision(true, true, false, false, false))
        assertEquals(DetailPlayWhenReadyDecision.PLAY, detailPlayWhenReadyDecision(true, false, true, false, false))
    }

    @Test fun terminalFailureRemovedAndNavigationNeverLaunch() {
        assertEquals(DetailPlayWhenReadyDecision.FAIL, detailPlayWhenReadyDecision(true, false, false, true, false))
        assertEquals(DetailPlayWhenReadyDecision.FAIL, detailPlayWhenReadyDecision(true, true, false, false, true))
        assertEquals(DetailPlayWhenReadyDecision.CANCEL, detailPlayWhenReadyDecision(false, false, true, false, false))
        assertEquals(DetailPlayWhenReadyDecision.FAIL, detailPlayWhenReadyDecision(true, false, true, true, false))
    }
}
