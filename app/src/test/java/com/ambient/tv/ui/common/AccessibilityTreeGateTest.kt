package com.ambient.tv.ui.common

import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_BRAILLE
import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC
import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_HAPTIC
import android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_SPOKEN
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityTreeGateTest {
    private val launcher = EnabledAccessibilityService("com.spocky.projengmenu/.Service", isTool = false, feedbackType = FEEDBACK_HAPTIC)

    @Test fun aLauncherServiceAloneDoesNotNeedTheTree() {
        assertFalse(semanticsTreeWanted(true, false, listOf(launcher)))
    }

    @Test fun screenReadersBrailleAndToolsKeepTheTree() {
        val talkBack = EnabledAccessibilityService("talkback", isTool = false, feedbackType = FEEDBACK_SPOKEN)
        val braille = EnabledAccessibilityService("braille", isTool = false, feedbackType = FEEDBACK_BRAILLE)
        val switchAccess = EnabledAccessibilityService("switch", isTool = true, feedbackType = FEEDBACK_GENERIC)
        assertTrue(semanticsTreeWanted(true, false, listOf(launcher, talkBack)))
        assertTrue(semanticsTreeWanted(true, false, listOf(braille)))
        assertTrue(semanticsTreeWanted(true, false, listOf(launcher, switchAccess)))
    }

    @Test fun touchExplorationKeepsTheTree() {
        assertTrue(semanticsTreeWanted(true, true, listOf(launcher)))
    }

    @Test fun withoutAnyServiceNothingChanges() {
        assertTrue(semanticsTreeWanted(false, false, emptyList()))
        assertTrue(semanticsTreeWanted(true, false, emptyList()))
    }
}
