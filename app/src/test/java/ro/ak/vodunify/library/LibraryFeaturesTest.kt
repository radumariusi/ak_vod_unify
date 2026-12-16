package ro.ak.vodunify.library

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.WatchlistEntry
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.db.WatchEventEntity
import ro.ak.vodunify.core.library.LibraryStatsCalculator
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.reconcile.reconcile
import ro.ak.vodunify.core.tracking.TrackingEntities
import ro.ak.vodunify.ui.library.LibraryFilter
import ro.ak.vodunify.ui.library.LibraryItem
import ro.ak.vodunify.ui.library.LibraryLogic
import ro.ak.vodunify.ui.library.LibraryTab
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

class LibraryFeaturesTest {

    @Test
    fun legacyLibraryFilterJsonDeserializesWithDefaultNewFields() {
        val legacyJson = """{"tab":"WATCHLIST","source":null,"sort":"RECENT","kind":"ALL"}"""
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(LibraryFilter.serializer(), legacyJson)
        assertEquals(LibraryTab.WATCHLIST, decoded.tab)
        assertFalse(decoded.onlyOnMyServices)
        assertEquals("", decoded.query)
    }

    @Test
    fun availableMediaKeysAndFilterSupportOnlyOnMyServicesAndQuickQuery() {
        val matrix = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 603), "The Matrix", 1999)
        val dune = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 438631), "Dune", 2021)
        val dark = MediaRef(MediaType.SHOW, ExternalIds(tmdb = 70523), "Dark", 2017)

        val entries = reconcile(
            resume = emptyList(),
            latestWatches = emptyList(),
            watched = emptyList(),
            list = listOf(
                TrackingEntities.watchlist(WatchlistEntry(matrix, Instant.ofEpochMilli(1_000), LOCAL_SOURCE)),
                TrackingEntities.watchlist(WatchlistEntry(dune, Instant.ofEpochMilli(2_000), LOCAL_SOURCE)),
                TrackingEntities.watchlist(WatchlistEntry(dark, Instant.ofEpochMilli(3_000), LOCAL_SOURCE)),
            ),
            next = emptyList(),
            own = emptyList(),
        ).library

        val availRows = listOf(
            AvailabilityEntity(
                mediaKey = matrix.titleKey,
                market = "RO",
                link = null,
                flatrate = "8:Netflix",
                free = "",
                rent = "",
                buy = "",
                updatedAt = 1_000L,
            ),
            AvailabilityEntity(
                mediaKey = dune.titleKey,
                market = "US", // user uses Netflix in RO, not US
                link = null,
                flatrate = "8:Netflix",
                free = "",
                rent = "",
                buy = "",
                updatedAt = 1_000L,
            ),
            AvailabilityEntity(
                mediaKey = dark.titleKey,
                market = "RO",
                link = null,
                flatrate = "",
                free = "119:Prime Video",
                rent = "",
                buy = "",
                updatedAt = 1_000L,
            ),
        )

        val ownedKeys = LibraryLogic.availableMediaKeys(
            rows = availRows,
            ownedServices = listOf(StreamingService.NETFLIX, StreamingService.PRIME_VIDEO),
            marketOf = { Market.RO },
        )
        assertEquals(setOf(matrix.titleKey, dark.titleKey), ownedKeys)

        val filteredByServices = LibraryLogic.filter(
            entries,
            LibraryFilter(tab = LibraryTab.WATCHLIST, onlyOnMyServices = true),
            availableKeys = ownedKeys,
        )
        assertEquals(setOf(matrix.titleKey, dark.titleKey), filteredByServices.map { it.titleKey }.toSet())

        val filteredByQuery = LibraryLogic.filter(
            entries,
            LibraryFilter(tab = LibraryTab.WATCHLIST, query = "matr"),
            availableKeys = null,
            titleOf = { if (it.titleKey == matrix.titleKey) "Matrix (RO)" else it.ref.title },
        )
        assertEquals(listOf(matrix.titleKey), filteredByQuery.map { it.titleKey })

        // Combined query + onlyOnMyServices
        val combined = LibraryLogic.filter(
            entries,
            LibraryFilter(tab = LibraryTab.WATCHLIST, onlyOnMyServices = true, query = "dune"),
            availableKeys = ownedKeys,
        )
        assertTrue(combined.isEmpty())
    }

    @Test
    fun pickSurpriseItemHandlesEmptySingleAndExcludesCurrent() {
        assertNull(LibraryLogic.pickSurpriseItem(emptyList()))

        val item1 = LibraryItem("k1", TitleKind.MOVIE, 1L, "Film 1", "2024", null, null, false, emptyList())
        val item2 = LibraryItem("k2", TitleKind.TV, 2L, "Serial 2", "2025", null, null, false, emptyList())

        assertEquals(item1, LibraryLogic.pickSurpriseItem(listOf(item1), excludeKey = "k1"))

        val picked = LibraryLogic.pickSurpriseItem(listOf(item1, item2), excludeKey = "k1", random = Random(42))
        assertEquals(item2, picked)
        assertNotEquals("k1", picked?.key)
    }

    @Test
    fun statsCalculatorAggregatesMonthYearTotalsAndTopFiveAppsExcludingHiddenTrackers() {
        val zone = ZoneId.of("Europe/Bucharest")
        val now = ZonedDateTime.of(2026, 12, 16, 20, 0, 0, 0, zone).toInstant()

        fun event(
            id: String,
            type: String,
            at: ZonedDateTime,
            pkg: String?,
            source: String = LOCAL_SOURCE,
        ) = WatchEventEntity(
            id = id,
            source = source,
            ref = TrackedRef("m:$id", type, "Title $id", 2026, null, null, null, 1L, null, null, null),
            watchedAt = at.toInstant().toEpochMilli(),
            appPackage = pkg,
        )

        val events = listOf(
            // Current month (Dec 2026)
            event("1", "MOVIE", ZonedDateTime.of(2026, 12, 5, 19, 0, 0, 0, zone), "com.netflix.ninja"),
            event("2", "EPISODE", ZonedDateTime.of(2026, 12, 10, 21, 0, 0, 0, zone), "com.netflix.ninja"),
            event("3", "EPISODE", ZonedDateTime.of(2026, 12, 12, 22, 0, 0, 0, zone), "com.disney.disneyplus"),
            // Earlier this year (Nov 2026)
            event("4", "MOVIE", ZonedDateTime.of(2026, 11, 20, 20, 0, 0, 0, zone), "com.stremio.one"),
            event("5", "EPISODE", ZonedDateTime.of(2026, 1, 2, 18, 0, 0, 0, zone), "com.nuvio.tv"),
            // Previous year (Dec 2025)
            event("6", "MOVIE", ZonedDateTime.of(2025, 12, 25, 20, 0, 0, 0, zone), "com.amazon.amazonvideo.livingroom"),
            event("7", "EPISODE", ZonedDateTime.of(2025, 6, 15, 20, 0, 0, 0, zone), "com.wbd.stream"),
            event("8", "EPISODE", ZonedDateTime.of(2025, 6, 16, 20, 0, 0, 0, zone), "com.netflix.ninja"),
            // Hidden external tracker event -> must be ignored
            event("9", "MOVIE", ZonedDateTime.of(2026, 12, 14, 20, 0, 0, 0, zone), "com.trakt.app", source = "trakt"),
        )

        val stats = LibraryStatsCalculator.compute(
            events = events,
            now = now,
            zone = zone,
            labelForPackage = { pkg ->
                when (pkg) {
                    "com.netflix.ninja" -> "Netflix"
                    "com.disney.disneyplus" -> "Disney+"
                    else -> pkg
                }
            },
        )

        assertEquals(1, stats.moviesThisMonth)
        assertEquals(2, stats.episodesThisMonth)
        assertEquals(2, stats.moviesThisYear)
        assertEquals(3, stats.episodesThisYear)
        assertEquals(3, stats.totalMovies)
        assertEquals(5, stats.totalEpisodes)

        assertEquals(5, stats.topApps.size)
        assertEquals("Netflix", stats.topApps.first().label)
        assertEquals(3, stats.topApps.first().count)
        assertTrue(stats.topApps.none { it.packageName == "com.trakt.app" })
    }
}
