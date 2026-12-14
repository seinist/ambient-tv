package com.ambient.tv.ui.youtube

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class YouTubeLocalPreparationTest {
    @Test fun rapidFocusChangeCancelsDwellBeforeAnyPreparation() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val dwell = CompletableDeferred<Unit>()
        var prepared = 0
        val job = launch {
            youtubePrepareAfterDwell(wait = { entered.complete(Unit); dwell.await() }) { prepared++ }
        }
        withTimeout(2000L) { entered.await() }
        job.cancel()
        job.join()
        assertEquals(0, prepared)
        youtubePrepareAfterDwell(wait = {}) { prepared++ }
        assertEquals(1, prepared)
    }

    @Test fun stableFocusRunsOnlyAfterTheDwell() = runBlocking {
        val events = mutableListOf<String>()
        youtubePrepareAfterDwell(wait = { events += "dwell" }) { events += "prepare" }
        assertEquals(listOf("dwell", "prepare"), events)
    }

    @Test fun localCandidateDoesNotRequestProviderMetadataOrFormats() {
        val engine = File("src/main/java/com/ambient/tv/youtube/SmartTubeEngine.kt").readText()
            .substringAfter("internal suspend fun prepareLocalPlaybackCandidate(")
            .substringBefore("private fun requestSelectedTransportWarmup(")
        assertTrue(engine.contains("localCandidateSlot.tryLock()"))
        assertTrue(engine.contains("localCandidateSlot.unlock()"))
        assertTrue(engine.contains("warmSelectedTransport(renderer, 0L)"))
        assertTrue(engine.contains("isLowRamDevice"))
        assertFalse(engine.contains("loadPlayableFormatInfo("))
        assertFalse(engine.contains("manager("))
        assertFalse(engine.contains("metadata(videoId"))
        assertFalse(engine.contains("service("))
    }

    @Test fun preparationUsesForegroundLifecycleAndAuthoritativeSuccessor() {
        val base = File("src/main/java/com/ambient/tv/ui/youtube")
        val effect = base.resolve("YouTubeLocalPreparation.kt").readText()
        assertTrue(effect.contains("repeatOnLifecycle(Lifecycle.State.RESUMED)"))
        val screen = base.resolve("YouTubePlayerScreen.kt").readText()
            .substringAfter("val successor = state.nextVideo")
            .substringBefore("val persistentVideoHost")
        assertTrue(screen.contains("!isTrailer && !state.loading"))
        assertTrue(screen.contains("nextUpPreferences.first.enabled && nextUpPreferences.second"))
        assertTrue(screen.contains("!successor.isChannel && !successor.isUpcoming"))
    }
}
