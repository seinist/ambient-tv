package com.ambient.tv.ui.player.teletext

import com.ambient.tv.livetv.teletext.HbbtvApplication
import com.ambient.tv.livetv.teletext.LiveTeletext
import com.ambient.tv.livetv.teletext.TeletextAnnouncedPage
import kotlin.random.Random
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TeletextServiceProjectionTest {
    @Test fun actionRowsFollowServiceChangesWithoutPageRevisions() = runBlocking {
        val random = Random(642)
        val apps = listOf(null, HbbtvApplication("https://example.org/a", null, 1),
            HbbtvApplication("https://example.org/b", "Service", 2))
        val idle = LiveTeletext.Status()
        var status = idle
        val samples = buildList {
            add(idle)
            repeat(4000) { i ->
                status = when (random.nextInt(20)) {
                    0 -> idle
                    1 -> status.copy(hasTeletext = !status.hasTeletext)
                    2 -> status.copy(hbbtv = apps.random(random))
                    3 -> status.copy(announced = listOf(TeletextAnnouncedPage(0x150, "deu", 2)))
                    4 -> status.copy(subtitlePagesSeen = listOf(0x150), subtitlePage = 0x150)
                    else -> status.copy(revision = i.toLong(), running = random.nextBoolean())
                }
                add(status)
            }
        }
        val expectedServices = mutableListOf<Pair<Boolean, HbbtvApplication?>>()
        val expectedAvailability = mutableListOf<Boolean>()
        for (sample in samples) {
            val service = sample.hasTeletext to sample.hbbtv
            if (expectedServices.lastOrNull() != service) expectedServices.add(service)
            if (expectedAvailability.lastOrNull() != sample.hasTeletext) expectedAvailability.add(sample.hasTeletext)
        }
        assertEquals(expectedServices, samples.asFlow().teletextServiceChanges().toList().map { it.hasTeletext to it.hbbtv })
        assertEquals(expectedAvailability, samples.asFlow().teletextAvailabilityChanges().toList())
    }

    @Test fun nativeSubtitlePolicyAndOverlayDemandPreserveEveryCombination() {
        for (available in listOf(false, true)) for (live in listOf(false, true)) {
            for (choice in listOf("off", "auto", "150", "899")) for (viewer in listOf(false, true)) {
                assertEquals(available && choice != "off" && live,
                    teletextNeedsNativeSubtitleDisable(available, choice, live))
                assertEquals(choice != "off" && !viewer, teletextSubtitleOverlayVisible(choice, viewer))
            }
        }
    }

    @Test fun applicationCanRemainAvailableOnChannelsWithoutTeletext() = runBlocking {
        val idle = LiveTeletext.Status()
        val hbbtv = idle.copy(hbbtv = HbbtvApplication("https://example.org/app", "HbbTV", 1))
        val samples = listOf(idle, hbbtv, hbbtv.copy(revision = 100L), hbbtv.copy(hasTeletext = true), idle)
        assertEquals(listOf(idle, hbbtv, samples[3], idle), samples.asFlow().teletextServiceChanges().toList())
        assertEquals(listOf(false, true, false), samples.asFlow().teletextAvailabilityChanges().toList())
    }
}
