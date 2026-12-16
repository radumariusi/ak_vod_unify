package ro.ak.vodunify.home

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.model.ContentFilter
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.HomeCatalog
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleOrigin
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.reconcile.LibraryEntry
import ro.ak.vodunify.core.reconcile.LibraryStatus
import ro.ak.vodunify.core.reconcile.ReconciledResume
import ro.ak.vodunify.core.reconcile.ReconciledView
import ro.ak.vodunify.core.tracking.SeriesSummary
import ro.ak.vodunify.ui.home.BecauseYouWatched
import ro.ak.vodunify.ui.home.HomeContentFilter
import ro.ak.vodunify.ui.home.HomeSnapshot

class BecauseYouWatchedTest {

    private fun movieEntry(id: Long, title: String, status: LibraryStatus, at: Long) = LibraryEntry(
        titleKey = "movie:tmdb:$id",
        ref = TrackedRef("movie:tmdb:$id", "MOVIE", title, 2024, null, null, null, id, null, null, null),
        statuses = setOf(status),
        sources = setOf(LOCAL_SOURCE),
        sourcesByStatus = mapOf(status to setOf(LOCAL_SOURCE)),
        lastActivityAt = at,
        resume = null,
        upNext = null,
    )

    private fun showEntry(id: Long, title: String, status: LibraryStatus, at: Long, hasResume: Boolean = false): LibraryEntry {
        val resume = if (hasResume) {
            val ref = TrackedRef("tv:tmdb:$id", "EPISODE", title, 2024, 1, 2, null, id, null, null, null)
            ReconciledResume(
                itemKey = "tv:tmdb:$id:s1e2",
                titleKey = "tv:tmdb:$id",
                winner = ResumePointEntity("local|tv:tmdb:$id:s1e2", LOCAL_SOURCE, ref, 0.4f, at, null),
                evidences = emptyList(),
            )
        } else {
            null
        }
        return LibraryEntry(
            titleKey = "tv:tmdb:$id",
            ref = TrackedRef("tv:tmdb:$id", "SHOW", title, 2024, null, null, null, id, null, null, null),
            statuses = setOf(status),
            sources = setOf(LOCAL_SOURCE),
            sourcesByStatus = mapOf(status to setOf(LOCAL_SOURCE)),
            lastActivityAt = at,
            resume = resume,
            upNext = null,
        )
    }

    private fun item(
        id: Long,
        kind: TitleKind = TitleKind.MOVIE,
        title: String = "Title $id",
        origin: TitleOrigin = TitleOrigin("en", listOf("US")),
        genreIds: List<Int> = emptyList(),
    ) = CatalogItem(id, kind, title, 2024, "", null, null, 7.5, genreIds = genreIds, origin = origin)

    @Test
    fun selectsLastTwoFinishedTitlesExcludingActiveResumeAndHiddenAndFiltersRecommendations() = runTest {
        val library = listOf(
            movieEntry(1L, "Matrix", LibraryStatus.WATCHED, 10_000L),
            movieEntry(2L, "Hidden Movie", LibraryStatus.WATCHED, 20_000L),
            showEntry(3L, "Serial Terminat", LibraryStatus.WATCHED, 15_000L, hasResume = false),
            showEntry(4L, "Serial Reînceput", LibraryStatus.WATCHED, 25_000L, hasResume = true),
            movieEntry(5L, "Old Watched", LibraryStatus.WATCHED, 5_000L),
            movieEntry(6L, "Watchlist Only", LibraryStatus.WATCHLIST, 30_000L),
        )
        val view = ReconciledView(
            resume = emptyList(),
            upNext = emptyList(),
            watchlist = emptyList(),
            library = library,
            series = mapOf(
                "tv:tmdb:7" to SeriesSummary("Serial Local Terminat", 7L, null, 8, 1, 8, 18_000L),
            ),
            latestWatches = emptyList(),
        )
        val hidden = mapOf("movie:tmdb:2" to 25_000L)
        val completedSeries = setOf("tv:tmdb:7")

        val anchors = BecauseYouWatched.selectAnchors(view, hidden, completedSeries)
        // Top 2 most recent valid: tv:tmdb:7 (18_000) and tv:tmdb:3 (15_000).
        // (movie:2 is hidden, tv:4 has active resume, movie:6 is watchlist).
        assertEquals(listOf("tv:tmdb:7", "tv:tmdb:3"), anchors.map { it.mediaKey })

        val watchedKeys = BecauseYouWatched.watchedMediaKeys(view, completedSeries)
        assertTrue("movie:tmdb:1" in watchedKeys)
        assertTrue("movie:tmdb:5" in watchedKeys)
        assertTrue("tv:tmdb:3" in watchedKeys)
        assertTrue("tv:tmdb:7" in watchedKeys)

        val filter = HomeContentFilter(setOf(ContentFilter.ANIME, ContentFilter.INDIAN))
        val recsByAnchor = mapOf(
            (TitleKind.TV to 7L) to listOf(
                item(7L, TitleKind.TV, "Self"),
                item(3L, TitleKind.TV, "Already Watched Show"),
                item(80L, TitleKind.TV, "Anime Rec", origin = TitleOrigin("ja", listOf("JP")), genreIds = listOf(16)),
                item(81L, TitleKind.TV, "Good Rec"),
            ),
            (TitleKind.TV to 3L) to listOf(
                item(90L, TitleKind.TV, "Indian Rec", origin = TitleOrigin("hi", listOf("IN"))),
            ),
        )

        val rows = BecauseYouWatched.buildRows(
            anchors = anchors,
            watchedMediaKeys = watchedKeys,
            filter = filter,
            loadRecommendations = { kind, id -> recsByAnchor[kind to id].orEmpty() },
        )

        // Second anchor has 0 valid items after filtering -> dropped!
        assertEquals(1, rows.size)
        assertEquals("because_1", rows[0].id)
        assertEquals("Pentru că ai văzut Serial Local Terminat", rows[0].title)
        assertEquals(listOf(81L), rows[0].items.map { it.id })
    }

    @Test
    fun homeContentFilterAlsoFiltersBecauseRowsInsideHomeCatalogAndSnapshotIsBackwardCompatible() {
        val filter = HomeContentFilter(setOf(ContentFilter.ANIME))
        val anime = item(10L, TitleKind.TV, "Anime", origin = TitleOrigin("ja", listOf("JP")), genreIds = listOf(16))
        val drama = item(11L, TitleKind.TV, "Drama")
        val catalog = HomeCatalog(
            hero = emptyList(),
            rows = listOf(
                CatalogRow("because_1", "Pentru că ai văzut X", listOf(anime, drama)),
                CatalogRow("because_2", "Pentru că ai văzut Y", listOf(anime)),
            ),
        )
        val filtered = filter.catalog(catalog)
        assertEquals(1, filtered.rows.size)
        assertEquals(listOf(11L), filtered.rows[0].items.map { it.id })

        // Legacy HomeSnapshot JSON without becauseRows deserializes cleanly
        val legacyJson = """{"catalogSavedAt":12345}"""
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(HomeSnapshot.serializer(), legacyJson)
        assertEquals(12345L, decoded.catalogSavedAt)
        assertTrue(decoded.becauseRows.isEmpty())
    }
}
