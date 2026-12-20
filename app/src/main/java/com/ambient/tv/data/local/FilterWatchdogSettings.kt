package com.ambient.tv.data.local

/** Keep the related controls in one value rather than growing the JVM-limited settings models. */
data class FilterWatchdogSettings(val seconds: Int = 0, val mode: String = "auto") {
    fun normalized() = FilterWatchdogSettings(
        seconds.takeIf { it in 2..60 } ?: 0,
        mode.takeIf { it in setOf("auto", "warn", "off") } ?: "auto",
    )

    /**
     * The historical backup has a single integer slot and is near the JVM parameter limit.
     * Preserve the exact old representation for Auto. Reserved negative ranges carry the
     * two newer policies and the duration. Old versions safely normalize them to adaptive Auto.
     */
    fun toBackupValue(): Int = normalized().let {
        when (it.mode) {
            "warn" -> -100 - it.seconds
            "off" -> -200 - it.seconds
            else -> it.seconds
        }
    }

    companion object {
        fun fromBackupValue(value: Int): FilterWatchdogSettings = when (value) {
            in -160..-100 -> FilterWatchdogSettings(-100 - value, "warn").normalized()
            in -260..-200 -> FilterWatchdogSettings(-200 - value, "off").normalized()
            else -> FilterWatchdogSettings(value).normalized()
        }
    }
}
