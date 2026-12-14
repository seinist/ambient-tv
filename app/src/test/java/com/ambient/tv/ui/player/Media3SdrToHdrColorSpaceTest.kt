package com.ambient.tv.ui.player

import androidx.media3.common.C
import org.junit.Assert.*
import org.junit.Test

class Media3SdrToHdrColorSpaceTest {
    @Test fun bt709AndBt601AreConvertedLikeMpv() {
        assertTrue(media3SdrToHdrColorSpace(C.COLOR_SPACE_BT709))
        assertTrue(media3SdrToHdrColorSpace(C.COLOR_SPACE_BT601))
    }

    @Test fun unknownAndWideGamutAreNeverGuessed() {
        assertFalse(media3SdrToHdrColorSpace(null))
        assertFalse(media3SdrToHdrColorSpace(Format_NO_VALUE))
        assertFalse(media3SdrToHdrColorSpace(C.COLOR_SPACE_BT2020))
    }

    private companion object {
        const val Format_NO_VALUE = -1
    }
}
