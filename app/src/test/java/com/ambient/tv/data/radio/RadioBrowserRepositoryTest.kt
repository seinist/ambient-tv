package com.ambient.tv.data.radio

import com.ambient.tv.data.browse.BrowseLoadScheduler
import com.ambient.tv.data.browse.BrowseLoadPriority
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RadioBrowserRepositoryTest {
    @Test fun searchNormalizesFiltersAndPagesByStableUuid() = runBlocking {
        val api = FakeRadioBrowserApi().apply {
            stations = listOf(
                station("one", "One"),
                station("two", "Two"),
            )
        }
        val repository = RadioBrowserRepository(api)

        val page = repository.search(
            query = "  rock ",
            countryCode = " de ",
            language = " German ",
            tag = " pop ",
            offset = 4,
            limit = 2,
        )

        assertEquals(listOf("one", "two"), page.items.map { it.id })
        assertEquals(4, page.offset)
        assertEquals(2, page.limit)
        assertTrue(page.hasMore)
        assertEquals("rock", api.lastName)
        assertEquals("DE", api.lastCountryCode)
        assertEquals("German", api.lastLanguage)
        assertEquals("pop", api.lastTag)
        assertEquals(4, api.lastOffset)
        assertEquals(2, api.lastLimit)
    }

    @Test fun stationAlphabetSortPassesNameAndDirectionToServerPagination() = runBlocking {
        val api = FakeRadioBrowserApi().apply {
            stations = listOf(station("a", "Alpha"), station("z", "Zulu"))
        }
        val repository = RadioBrowserRepository(api)
        val page = repository.search(tag = "jazz", offset = 48, limit = 2, order = "name", reverse = false)
        assertEquals(listOf("a", "z"), page.items.map { it.id })
        assertEquals("name", api.lastOrder)
        assertFalse(api.lastReverse)
        assertEquals("jazz", api.lastTag)
        assertEquals(48, api.lastOffset)

        repository.search(tag = "jazz", offset = 96, limit = 2, order = "name", reverse = true)
        assertEquals("name", api.lastOrder)
        assertTrue(api.lastReverse)
        assertEquals(96, api.lastOffset)
    }

    @Test fun invalidCatalogRowsAreDroppedAndResolvedUrlWins() = runBlocking {
        val api = FakeRadioBrowserApi().apply {
            stations = listOf(
                station("", "Missing id"),
                station("blank-name", " "),
                station("valid", "Valid", url = "https://old.example/stream", resolved = "https://new.example/stream"),
            )
        }
        val station = RadioBrowserRepository(api).search(limit = 10).items.single()

        assertEquals("valid", station.id)
        assertEquals("https://new.example/stream", station.streamUrl)
        assertEquals(listOf("Rock", "Pop"), station.tags)
        assertEquals(listOf("German", "English"), station.languages)
        assertEquals("DE", station.countryCode)
        assertEquals(128, station.bitrateKbps)
        assertEquals(listOf("de", "en"), station.languageCodes)
        assertEquals("DE-BE", station.regionCode)
        assertEquals(4, station.clickTrend)
        assertEquals(52.52, station.latitude!!, 0.001)
        assertEquals(13.405, station.longitude!!, 0.001)
        assertEquals("2026-10-29T19:00:00Z", station.lastCheckOkTime)
        assertFalse(station.sslError)
        assertFalse(station.isHls)
    }

    @Test fun browseFacetsNormalizeCodesNamesAndFlexibleCounts() = runBlocking {
        val api = FakeRadioBrowserApi().apply {
            countryFacets = listOf(
                RadioBrowserFacetDto(" de ", JsonPrimitive(12)),
                RadioBrowserFacetDto("US", JsonPrimitive("9")),
                RadioBrowserFacetDto(" ", JsonPrimitive(4)),
            )
            languageFacets = listOf(
                RadioBrowserFacetDto(" german ", JsonPrimitive("7"), iso639 = "deu"),
                RadioBrowserFacetDto("English", JsonPrimitive(5), iso639 = "en"),
            )
            tagFacets = listOf(
                RadioBrowserFacetDto(" rock ", JsonPrimitive(8)),
                RadioBrowserFacetDto("pop", JsonPrimitive("6")),
            )
        }
        val repository = RadioBrowserRepository(api)

        assertEquals(listOf("DE", "US"), repository.countries().map { it.id })
        assertEquals(listOf(12, 9), repository.countries().map { it.stationCount })
        assertEquals(listOf("german", "English"), repository.languages().map { it.id })
        assertEquals(listOf("de", "en"), repository.languages().map { it.languageCode })
        assertEquals(listOf("rock", "pop"), repository.tags().map { it.id })
    }

    @Test fun playbackUsesClickUrlButFallsBackToCatalogStream() = runBlocking {
        val station = station("one", "One").toRadioStation()!!
        val api = FakeRadioBrowserApi().apply {
            click = RadioBrowserClickDto(stationUuid = "one", url = "https://fresh.example/stream")
        }
        val repository = RadioBrowserRepository(api)
        assertEquals("https://fresh.example/stream", repository.playbackUrl(station))

        api.throwOnClick = true
        assertEquals(station.streamUrl, repository.playbackUrl(station))
    }

    @Test fun cancelledPlaybackResolutionDoesNotFallBackToCatalogUrl() = runBlocking {
        val station = station("one", "One").toRadioStation()!!
        val api = FakeRadioBrowserApi().apply { awaitClickCancellation = true }
        val pending = async { RadioBrowserRepository(api).playbackUrl(station) }

        api.clickStarted.await()
        pending.cancel()
        try {
            pending.await()
            fail("cancelled playback URL resolution returned a fallback URL")
        } catch (_: CancellationException) {
            // Cancellation is control flow: the superseded station must never start.
        }
    }

    @Test fun stationLookupUsesUuidAndCanReturnNull() = runBlocking {
        val api = FakeRadioBrowserApi().apply { stations = emptyList() }
        assertNull(RadioBrowserRepository(api).station("missing"))
        assertEquals("missing", api.lastUuid)
    }

    private fun loader(scheduler: BrowseLoadScheduler) = object : RadioCatalogLoader {
        override suspend fun <T : Any> load(key: String, priority: BrowseLoadPriority, block: suspend () -> T): T =
            scheduler.load(key, priority, block)
    }

    @Test fun equivalentCatalogReadsShareNetworkWorkAcrossPrioritiesAndForceRefresh() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val api = FakeRadioBrowserApi().apply {
            stations = listOf(station("one", "One"))
            searchGate = gate
        }
        val scheduler = BrowseLoadScheduler()
        val repository = RadioBrowserRepository(api, loader = loader(scheduler))
        val home = async(start = CoroutineStart.UNDISPATCHED) {
            repository.search("  Rock ", countryCode = " de ", priority = BrowseLoadPriority.HOME)
        }
        try {
            withTimeout(3_000) { api.searchStarted.await() }
            val visible = async(start = CoroutineStart.UNDISPATCHED) {
                repository.search("Rock", countryCode = "DE", forceRefresh = true)
            }
            home.cancelAndJoin()
            gate.complete(Unit)
            assertEquals(listOf("one"), withTimeout(3_000) { visible.await() }.items.map { it.id })
            assertEquals(1, api.searchCalls.get())
            assertEquals(0, scheduler.inFlightCount)
            repository.search("Rock", countryCode = "DE", forceRefresh = true)
            assertEquals(2, api.searchCalls.get())
        } finally {
            gate.complete(Unit)
            home.cancelAndJoin()
        }
    }

    @Test fun differentOutboundCaseCursorAndOrderCannotShareTheSameFlight() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val api = FakeRadioBrowserApi().apply { searchGate = gate }
        val scheduler = BrowseLoadScheduler()
        val repository = RadioBrowserRepository(api, loader = loader(scheduler))
        val jobs = listOf(
            async(start = CoroutineStart.UNDISPATCHED) { repository.search("Rock", limit = 10) },
            async(start = CoroutineStart.UNDISPATCHED) { repository.search("rock", limit = 10) },
            async(start = CoroutineStart.UNDISPATCHED) { repository.search("Rock", limit = 10, offset = 10) },
            async(start = CoroutineStart.UNDISPATCHED) { repository.search("Rock", limit = 10, order = "name") },
        )
        try {
            withTimeout(3_000) { while (api.searchCalls.get() < jobs.size) yield() }
        } finally { gate.complete(Unit) }
        jobs.forEach { withTimeout(3_000) { it.await() } }
        assertEquals(4, api.searchCalls.get())
        assertEquals(0, scheduler.inFlightCount)
    }

    @Test fun lastCatalogConsumerCancelsTransportAndDoesNotRetainTheFlight() = runBlocking {
        val api = FakeRadioBrowserApi().apply { searchGate = CompletableDeferred() }
        val scheduler = BrowseLoadScheduler()
        val repository = RadioBrowserRepository(api, loader = loader(scheduler))
        val job = async(start = CoroutineStart.UNDISPATCHED) { repository.search("Rock") }
        try {
            withTimeout(3_000) { api.searchStarted.await() }
        } finally { job.cancelAndJoin() }
        withTimeout(3_000) { api.searchCancelled.await() }
        assertEquals(0, scheduler.inFlightCount)
        api.searchGate?.complete(Unit)
        repository.search("Rock")
        assertEquals(2, api.searchCalls.get())
    }

    private fun station(
        uuid: String,
        name: String,
        url: String = "https://example.test/$uuid",
        resolved: String = "",
    ) = RadioBrowserStationDto(
        stationUuid = uuid,
        name = name,
        url = url,
        resolvedUrl = resolved,
        country = "Germany",
        countryCode = "de",
        language = "German, English, German",
        languageCodes = "de,en,de",
        regionCode = "de-be",
        tags = "Rock, Pop, Rock",
        codec = "mp3",
        bitrate = 128,
        hls = 0,
        clickTrend = 4,
        latitude = 52.52,
        longitude = 13.405,
        lastCheckOkTime = "2026-10-29T19:00:00Z",
        sslError = 0,
    )

    private class FakeRadioBrowserApi : RadioBrowserApiService {
        val searchCalls = AtomicInteger()
        val searchStarted = CompletableDeferred<Unit>()
        val searchCancelled = CompletableDeferred<Unit>()
        var searchGate: CompletableDeferred<Unit>? = null
        var stations: List<RadioBrowserStationDto> = emptyList()
        var countryFacets: List<RadioBrowserFacetDto> = emptyList()
        var languageFacets: List<RadioBrowserFacetDto> = emptyList()
        var tagFacets: List<RadioBrowserFacetDto> = emptyList()
        var click = RadioBrowserClickDto()
        var throwOnClick = false
        var awaitClickCancellation = false
        val clickStarted = CompletableDeferred<Unit>()
        var lastName: String? = null
        var lastCountryCode: String? = null
        var lastLanguage: String? = null
        var lastTag: String? = null
        var lastOffset = -1
        var lastLimit = -1
        var lastOrder: String? = null
        var lastReverse: Boolean = false
        var lastUuid: String? = null

        override suspend fun searchStations(
            name: String?,
            countryCode: String?,
            language: String?,
            tag: String?,
            order: String,
            reverse: Boolean,
            offset: Int,
            limit: Int,
            hideBroken: Boolean,
        ): List<RadioBrowserStationDto> {
            lastName = name
            lastCountryCode = countryCode
            lastLanguage = language
            lastTag = tag
            lastOrder = order
            lastReverse = reverse
            lastOffset = offset
            lastLimit = limit
            searchCalls.incrementAndGet()
            searchStarted.complete(Unit)
            try {
                searchGate?.await()
            } catch (cancelled: CancellationException) {
                searchCancelled.complete(Unit)
                throw cancelled
            }
            return stations
        }

        override suspend fun countryCodes(
            order: String,
            reverse: Boolean,
            hideBroken: Boolean,
            limit: Int,
        ): List<RadioBrowserFacetDto> = countryFacets.take(limit)

        override suspend fun languages(
            order: String,
            reverse: Boolean,
            hideBroken: Boolean,
            limit: Int,
        ): List<RadioBrowserFacetDto> = languageFacets.take(limit)

        override suspend fun tags(
            order: String,
            reverse: Boolean,
            hideBroken: Boolean,
            limit: Int,
        ): List<RadioBrowserFacetDto> = tagFacets.take(limit)

        override suspend fun topClicked(limit: Int, hideBroken: Boolean): List<RadioBrowserStationDto> = stations

        override suspend fun stationByUuid(
            stationUuid: String,
            hideBroken: Boolean,
        ): List<RadioBrowserStationDto> {
            lastUuid = stationUuid
            return stations
        }

        override suspend fun resolveAndCountClick(stationUuid: String): RadioBrowserClickDto {
            clickStarted.complete(Unit)
            if (awaitClickCancellation) awaitCancellation()
            if (throwOnClick) error("offline")
            return click
        }
    }
}
