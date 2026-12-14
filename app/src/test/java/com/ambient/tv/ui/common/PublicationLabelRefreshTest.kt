package com.ambient.tv.ui.common

import org.junit.Test
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

class PublicationLabelRefreshTest {
    @Test fun staticLabelsMatchAbsoluteDateAndRecentOrFutureLabelsKeepTheirCadence() {
        val originalZone = TimeZone.getDefault()
        val originalLocale = Locale.getDefault()
        try {
            val random = Random(642)
            val day = 86_400_000L
            for (zone in listOf("UTC", "Europe/Berlin", "America/New_York", "Pacific/Apia", "Asia/Kathmandu", "Australia/Lord_Howe")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                for (locale in listOf(Locale.GERMAN, Locale.US, Locale.JAPANESE)) {
                    Locale.setDefault(locale)
                    repeat(200) {
                        val now = random.nextLong(946_684_800_000L, 1_893_456_000_000L)
                        val epoch = now - random.nextLong(3 * day, 3_650 * day)
                        check(!publicationLabelNeedsPeriodicRefresh(epoch, now))
                        val expected = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epoch))
                        check(relativePublishedLabel(epoch, now) == expected)
                        for (advance in listOf(1L, 60_000L, day, 365 * day)) {
                            check(relativePublishedLabel(epoch, now + advance) == expected)
                        }
                        for (age in listOf(-day, -1L, 0L, 1L, 60_000L, 3 * day - 1)) {
                            check(publicationLabelNeedsPeriodicRefresh(now - age, now))
                        }
                    }
                }
            }
        } finally {
            TimeZone.setDefault(originalZone)
            Locale.setDefault(originalLocale)
        }
    }
}
