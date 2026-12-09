package ro.ak.vodunify.library

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.ResumePoint
import ro.ak.vodunify.core.connector.WatchEvent
import ro.ak.vodunify.core.connector.WatchlistEntry
import ro.ak.vodunify.core.tracking.TrackingEntities
import ro.ak.vodunify.core.tracking.SeriesSummary
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.reconcile.reconcile
import ro.ak.vodunify.ui.library.LibraryFilter
import ro.ak.vodunify.ui.library.LibraryItem
import ro.ak.vodunify.ui.library.LibraryKindFilter
import ro.ak.vodunify.ui.library.LibraryLogic
import ro.ak.vodunify.ui.library.LibrarySort
import ro.ak.vodunify.ui.library.LibraryTab
import java.time.Instant

class LibraryLogicTest {
    private val matrix = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 603), "The Matrix", 1999)
    private val dune = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 438631), "Dune", 2021)
    private val got = MediaRef(MediaType.SHOW, ExternalIds(tmdb = 1399), "GoT", 2011)

    private val entries = reconcile(
        resume = listOf(TrackingEntities.resume(ResumePoint(got.copy(type = MediaType.EPISODE, season = 1, episode = 2), null, Instant.ofEpochMilli(5000), "simkl"))),
        latestWatches = emptyList(),
        watched = listOf(TrackingEntities.watched(WatchEvent(matrix, Instant.ofEpochMilli(3000), "trakt"))),
        list = listOf(
            TrackingEntities.watchlist(WatchlistEntry(dune, Instant.ofEpochMilli(4000), "wetrakr")),
            TrackingEntities.watchlist(WatchlistEntry(dune, Instant.ofEpochMilli(4000), "trakt")),
        ),
        next = emptyList(),
        own = emptyList(),
    ).library

    @Test fun filterBySourceAndTab() {
        assertEquals(3, LibraryLogic.filter(entries, LibraryFilter()).size)
        assertEquals(listOf("tv:tmdb:1399"), LibraryLogic.filter(entries, LibraryFilter(source = "simkl")).map { it.titleKey })
        assertEquals(2, LibraryLogic.filter(entries, LibraryFilter(source = "trakt")).size)
        assertEquals(listOf("movie:tmdb:438631"), LibraryLogic.filter(entries, LibraryFilter(LibraryTab.WATCHLIST, "wetrakr")).map { it.titleKey })
        assertEquals(0, LibraryLogic.filter(entries, LibraryFilter(LibraryTab.WATCHED, "wetrakr")).size)
    }

    @Test fun countsAndSubtitles() {
        val counts = LibraryLogic.countsBySource(entries, LibraryTab.ALL)
        assertEquals(3, counts[null])
        assertEquals(2, counts["trakt"])
        val gotEntry = entries.first { it.titleKey == "tv:tmdb:1399" }
        assertEquals("S01E02", LibraryLogic.subtitle(gotEntry, LibraryTab.IN_PROGRESS))
    }
    @Test fun watchedSeriesOnlyShowsEpisodeCount() {
        val summary = SeriesSummary("Serial", 1399, null, 36, 3, 12, 0L)
        assertEquals("36/36", LibraryLogic.seriesLabel(summary, 36, PosterStage.WATCHED))
        assertEquals("S3E12 · 36/40 episoade", LibraryLogic.seriesLabel(summary, 40, PosterStage.IN_PROGRESS))
    }

    @Test fun posterUsesTheCurrentStatusAndOmitsRedundantStatusText() {
        val byKey = entries.associateBy { it.titleKey }
        assertEquals(PosterStage.IN_PROGRESS, LibraryLogic.posterStage(byKey.getValue(got.titleKey)))
        assertEquals(PosterStage.WATCHED, LibraryLogic.posterStage(byKey.getValue(matrix.titleKey)))
        assertEquals(PosterStage.UNWATCHED, LibraryLogic.posterStage(byKey.getValue(dune.titleKey)))
        assertEquals("1999", LibraryLogic.subtitle(byKey.getValue(matrix.titleKey), LibraryTab.WATCHED))
        assertEquals("2021", LibraryLogic.subtitle(byKey.getValue(dune.titleKey), LibraryTab.WATCHLIST))
    }

    @Test fun filterByKindAndCountsByKind() {
        assertEquals(
            setOf("movie:tmdb:603", "movie:tmdb:438631"),
            LibraryLogic.filter(entries, LibraryFilter(kind = LibraryKindFilter.MOVIE)).map { it.titleKey }.toSet(),
        )
        assertEquals(
            listOf("tv:tmdb:1399"),
            LibraryLogic.filter(entries, LibraryFilter(kind = LibraryKindFilter.TV)).map { it.titleKey },
        )
        val movieCounts = LibraryLogic.countsBySource(entries, LibraryTab.ALL, LibraryKindFilter.MOVIE)
        assertEquals(2, movieCounts[null])
        assertEquals(2, movieCounts["trakt"])
        assertEquals(1, movieCounts["wetrakr"])
        assertNull(movieCounts["simkl"])
    }

    @Test fun sortRecentTitleAndRatingWithNullsLastAndTieBreakBeforeLimit() {
        val alphaOldHigh = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 101), "avatar", 2009)
        val betaTieSameRating = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 102), "Beta", 2020)
        val gammaNoRatingNew = MediaRef(MediaType.MOVIE, ExternalIds(tmdb = 103), "Gamma", 2024)
        val deltaMidRating = MediaRef(MediaType.SHOW, ExternalIds(tmdb = 104), "Delta", 2022)

        val richEntries = reconcile(
            resume = emptyList(),
            latestWatches = emptyList(),
            watched = listOf(
                TrackingEntities.watched(WatchEvent(alphaOldHigh, Instant.ofEpochMilli(1_000), "local")),
                TrackingEntities.watched(WatchEvent(betaTieSameRating, Instant.ofEpochMilli(3_000), "local")),
                TrackingEntities.watched(WatchEvent(gammaNoRatingNew, Instant.ofEpochMilli(5_000), "local")),
                TrackingEntities.watched(WatchEvent(deltaMidRating, Instant.ofEpochMilli(4_000), "local")),
            ),
            list = emptyList(),
            next = emptyList(),
            own = emptyList(),
        ).library

        val ratings = mapOf(
            "movie:tmdb:101" to 9.1,
            "movie:tmdb:102" to 9.1,
            "tv:tmdb:104" to 7.4,
            // movie:tmdb:103 has null rating
        )
        val titles = mapOf(
            "movie:tmdb:101" to "Avatar",
            "movie:tmdb:102" to "beta",
            "movie:tmdb:103" to "", // blank falls back to entry.ref.title ("Gamma")
            "tv:tmdb:104" to "Delta",
        )

        // RECENT: desc by lastActivityAt
        assertEquals(
            listOf("movie:tmdb:103", "tv:tmdb:104", "movie:tmdb:102", "movie:tmdb:101"),
            LibraryLogic.sort(richEntries, LibrarySort.RECENT).map { it.titleKey },
        )

        // TITLE: case-insensitive A-Z (with fallback to ref.title)
        assertEquals(
            listOf("movie:tmdb:101", "movie:tmdb:102", "tv:tmdb:104", "movie:tmdb:103"),
            LibraryLogic.sort(richEntries, LibrarySort.TITLE, titleOf = { titles[it.titleKey].orEmpty() }).map { it.titleKey },
        )

        // RATING: highest rating first, tie-break by lastActivityAt desc (102 before 101), nulls last (103)
        val byRating = LibraryLogic.sort(richEntries, LibrarySort.RATING, ratingOf = { ratings[it.titleKey] })
        assertEquals(
            listOf("movie:tmdb:102", "movie:tmdb:101", "tv:tmdb:104", "movie:tmdb:103"),
            byRating.map { it.titleKey },
        )

        // Sortare aplicată pe toată lista filtrată ÎNAINTE de .take(limit):
        // deși movie:tmdb:101 e cel mai vechi (ultimul în RECENT), cu limit=2 apare în primele 2 la RATING și TITLE.
        val limitedByRating = byRating.take(2).map { it.titleKey }
        assertEquals(listOf("movie:tmdb:102", "movie:tmdb:101"), limitedByRating)
        val limitedByTitle = LibraryLogic.sort(
            LibraryLogic.filter(richEntries, LibraryFilter(kind = LibraryKindFilter.MOVIE)),
            LibrarySort.TITLE,
            titleOf = { titles[it.titleKey].orEmpty() },
        ).take(1).map { it.titleKey }
        assertEquals(listOf("movie:tmdb:101"), limitedByTitle)
    }

    @Test fun libraryItemDeserializesLegacySnapshotWithoutBackdropUrl() {
        val legacyJson = """
            {
              "key": "movie:tmdb:603",
              "kind": "MOVIE",
              "tmdbId": 603,
              "title": "The Matrix",
              "subtitle": "1999",
              "posterUrl": "https://image.tmdb.org/t/p/w500/matrix.jpg",
              "progress": null,
              "showsProgress": false,
              "sources": ["AK Scrobbler"]
            }
        """.trimIndent()
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(LibraryItem.serializer(), legacyJson)
        assertEquals("movie:tmdb:603", decoded.key)
        assertEquals(TitleKind.MOVIE, decoded.kind)
        assertEquals("The Matrix", decoded.title)
        assertNull(decoded.backdropUrl)
        assertNull(decoded.rating)
        assertNull(decoded.posterStage)
    }

}
