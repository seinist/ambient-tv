package com.ambient.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class FilterWatchdogSettingsTest {
    @Test fun legacyDurationsAndEveryPolicyRoundTrip() {
        for (seconds in listOf(0) + (2..60)) {
            assertEquals(seconds, FilterWatchdogSettings(seconds, "auto").toBackupValue())
            assertEquals(FilterWatchdogSettings(seconds), FilterWatchdogSettings.fromBackupValue(seconds))
            for (mode in listOf("auto", "warn", "off")) {
                val value = FilterWatchdogSettings(seconds, mode)
                assertEquals(value, FilterWatchdogSettings.fromBackupValue(value.toBackupValue()))
            }
        }
    }

    @Test fun unrelatedInvalidValuesUseAdaptiveAuto() {
        for (value in listOf(Int.MIN_VALUE, -1, 1, 61, Int.MAX_VALUE)) {
            assertEquals(FilterWatchdogSettings(), FilterWatchdogSettings.fromBackupValue(value))
        }
    }
}
