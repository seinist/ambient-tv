package com.ambient.tv.util

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Date/time pattern for a UI language. German and English keep the established fixed patterns
 * (e.g. `EEE dd.MM. HH:mm`); every other language gets the platform's best pattern for the same
 * fields ([skeleton], CLDR skeleton syntax), so field order, separators and month/day names
 * follow that language. Times stay 24-hour (`HH`) in skeletons, like the fixed patterns.
 * Falls back to [legacy] where the platform generator is unavailable (plain JVM tests).
 */
fun localizedDatePattern(locale: Locale, skeleton: String, legacy: String): String {
    if (locale.language in FIXED_PATTERN_LANGUAGES) return legacy
    val key = locale.toLanguageTag() + "|" + skeleton
    patterns[key]?.let { return it }
    val pattern = runCatching { bestPatternFactory(locale, skeleton) }.getOrNull()?.takeIf { it.isNotBlank() } ?: legacy
    patterns[key] = pattern
    return pattern
}

private val FIXED_PATTERN_LANGUAGES = setOf("de", "en")
private val patterns = ConcurrentHashMap<String, String>()

/** Tests may replace the platform generator. */
@Volatile
internal var bestPatternFactory: (Locale, String) -> String =
    { locale, skeleton -> android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton) }
    set(value) {
        field = value
        patterns.clear()
    }
