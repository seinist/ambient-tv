package com.ambient.tv.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class FilterWatchdogSettingsTest {
    @Test fun legacyDurationsAndEveryPolicyRoundTrip() {
        for (seconds in listOf(0) + (2..60)) {
            assertEquals(FilterWatchdogSettings(seconds), FilterWatchdogSettings.fromBackupValue(seconds))
            assertEquals(FilterWatchdogSettings(seconds, "warn"), FilterWatchdogSettings.fromBackupValue(-100 - seconds))
            assertEquals(FilterWatchdogSettings(seconds, "off"), FilterWatchdogSettings.fromBackupValue(-200 - seconds))
        }
    }

    @Test fun unrelatedInvalidValuesUseAdaptiveAuto() {
        for (value in listOf(Int.MIN_VALUE, -1, 1, 61, Int.MAX_VALUE)) {
            assertEquals(FilterWatchdogSettings(), FilterWatchdogSettings.fromBackupValue(value))
        }
    }
}
