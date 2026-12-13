package com.ambient.tv.ui.youtube

import com.ambient.tv.domain.model.VideoChapter
import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeDetailChaptersTest {
    @Test fun duplicateStartTimesBecomeOneButton() {
        // A repeated start time crashed the chapter row ("Key 380 was already used").
        val chapters = youtubeDetailChapters(listOf(
            VideoChapter(380, "Intro", null), VideoChapter(0, "Start", null),
            VideoChapter(380, "Intro again", null), VideoChapter(-1, "broken", null),
        ))
        assertEquals(listOf(0L, 380L), chapters.map { it.startMs })
        assertEquals("Intro", chapters[1].title)
    }

    @Test fun repeatedVideosInARowAreShownOnce() {
        assertEquals(listOf("a", "b"), listOf("a", "b", "a").distinctRowKeys { it })
    }
}
