package com.ambient.tv.util

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class LocaleDatePatternsTest {
    private val original = bestPatternFactory

    @After fun restore() {
        bestPatternFactory = original
    }

    @Test fun germanAndEnglishKeepTheEstablishedPattern() {
        bestPatternFactory = { _, _ -> error("must not be asked") }
        assertEquals("EEE dd.MM. HH:mm", localizedDatePattern(Locale.GERMANY, "EEEddMMHHmm", "EEE dd.MM. HH:mm"))
        assertEquals("EEE dd.MM. HH:mm", localizedDatePattern(Locale.US, "EEEddMMHHmm", "EEE dd.MM. HH:mm"))
    }

    @Test fun otherLanguagesUseThePlatformPatternForTheSameFields() {
        bestPatternFactory = { locale, skeleton -> "${locale.language}:$skeleton" }
        assertEquals("ja:EEEddMMHHmm", localizedDatePattern(Locale.JAPANESE, "EEEddMMHHmm", "EEE dd.MM. HH:mm"))
    }

    @Test fun missingPlatformGeneratorFallsBackToTheEstablishedPattern() {
        bestPatternFactory = { _, _ -> error("no platform") }
        assertEquals("dd.MM. HH:mm z", localizedDatePattern(Locale.FRENCH, "ddMMHHmmz", "dd.MM. HH:mm z"))
    }
}
