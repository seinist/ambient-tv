package com.ambient.tv.data.local

/** Keep the related controls in one value rather than growing the JVM-limited settings models. */
data class FilterWatchdogSettings(val seconds: Int = 0, val mode: String = "auto") {
    fun normalized() = FilterWatchdogSettings(
        seconds.takeIf { it in 2..60 } ?: 0,
        mode.takeIf { it in setOf("auto", "warn", "off") } ?: "auto",
    )

    companion object {
        /** Accept the draft integer encoding; current exports use PortableSettingsExtras. */
        fun fromBackupValue(value: Int): FilterWatchdogSettings = when (value) {
            in -160..-100 -> FilterWatchdogSettings(-100 - value, "warn").normalized()
            in -260..-200 -> FilterWatchdogSettings(-200 - value, "off").normalized()
            else -> FilterWatchdogSettings(value).normalized()
        }
    }
}
