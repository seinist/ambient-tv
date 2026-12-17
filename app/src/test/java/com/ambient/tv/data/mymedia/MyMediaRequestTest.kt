package com.ambient.tv.data.mymedia

import com.ambient.tv.data.mymedia.MyMediaWork.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MyMediaRequestTest {
    @Test fun reloadSurvivesCoalescingWithoutExpandingTheScan() {
        val reload = Request(emptySet(), emptySet(), manual = true, reloadMetadata = true)
        val root = Request(null, setOf(42L), manual = true)
        val all = Request(null, null, manual = true)
        assertEquals(Request(emptySet(), setOf(42L), true, true), root.merge(reload))
        assertEquals(all.copy(reloadMetadata = true), reload.merge(all))
        assertFalse(root.merge(all).reloadMetadata)
    }
}
