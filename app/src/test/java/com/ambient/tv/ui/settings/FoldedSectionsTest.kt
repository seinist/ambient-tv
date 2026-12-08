package com.ambient.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FoldedSectionsTest {
    @Test
    fun onlyFoldKeysStartASection() {
        assertEquals(42, foldedSectionTitle("fold:42"))
        assertNull(foldedSectionTitle("playback:back"))
        assertNull(foldedSectionTitle("fold:x"))
        assertNull(foldedSectionTitle(null))
    }
}
