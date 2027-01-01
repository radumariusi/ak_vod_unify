package ro.ak.vodunify.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.EpisodeAir
import ro.ak.vodunify.core.catalog.SeasonSummary
import ro.ak.vodunify.core.catalog.airedEpisodeCount
import ro.ak.vodunify.core.catalog.totalEpisodeCount
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.db.WatchEventEntity
import ro.ak.vodunify.core.reconcile.LibraryStatus
import ro.ak.vodunify.core.tmdb.TmdbEpisodeRef
import ro.ak.vodunify.core.tmdb.TmdbSeasonSummary
import ro.ak.vodunify.core.tmdb.TmdbTitleDetails
import ro.ak.vodunify.core.tracking.LocalProgress
import ro.ak.vodunify.core.tracking.SeriesMarker
import ro.ak.vodunify.ui.library.LibraryLogic
import java.time.LocalDate

class LocalProgressTest {
    private val show = MediaRef(MediaType.SHOW, ExternalIds(tmdb = 1), "Serial")

    private fun ep(s: Int, e: Int, at: Long) = WatchEventEntity(
        id = "local|tv:tmdb:1:s${s}e$e|$at",
        source = "local",
        ref = TrackedRef("tv:tmdb:1", "EPISODE", "Serial", null, s, e, null, 1, null, null, null),
        watchedAt = at,
    )

    @Test
    fun computesProgressAndNextEpisode() {
        val events = listOf(ep(1, 1, 10), ep(1, 2, 20), ep(1, 2, 25), ep(1, 3, 30))
        val p = LocalProgress.show(show, events, mapOf(0 to 4, 1 to 3, 2 to 5), "local")
        assertEquals(8, p.aired)
        assertEquals(3, p.completed)
        assertEquals(2, p.next?.season)
        assertEquals(1, p.next?.episode)
        assertTrue(EpisodeNumber(1, 2) in p.watched)
    }

    @Test
    fun summaryAndLibraryStatus() {
        val summaries = LocalProgress.summaries(listOf(ep(1, 1, 10), ep(1, 2, 20)))
        val s = summaries.getValue("tv:tmdb:1")
        assertEquals(2, s.watched)
        assertEquals(2, s.lastEpisode)

        val inProgress = LibraryLogic.mergeSeries(emptyList(), summaries, mapOf("tv:tmdb:1" to 10))
        assertEquals(setOf(LibraryStatus.IN_PROGRESS), inProgress.single().statuses)
        val done = LibraryLogic.mergeSeries(emptyList(), summaries, mapOf("tv:tmdb:1" to 2))
        assertEquals(setOf(LibraryStatus.WATCHED), done.single().statuses)
        assertEquals("S1E2 · 2/10 episoade", LibraryLogic.seriesLabel(s, 10))
    }

    @Test
    fun markingAllAiredEpisodesCompletesASeriesWithFutureEpisodes() {
        val counts = SeriesMarker.airedCounts(
            listOf(SeasonSummary(0, "Speciale", 3, null), SeasonSummary(1, "Sezon 1", 3, null),
                SeasonSummary(2, "Sezon 2", 10, null), SeasonSummary(3, "Sezon 3", 6, null)),
            EpisodeAir(2, 2, null, null),
        )
        val previous = listOf(ep(1, 1, 1), ep(1, 2, 2), ep(1, 3, 3), ep(2, 1, 4))
        assertEquals(mapOf(1 to 3, 2 to 2), counts)
        assertEquals(4, LocalProgress.show(show, previous, counts, "local").completed)
        val marked = LocalProgress.show(show, previous + ep(2, 2, 5), counts, "local")
        assertEquals(marked.aired, marked.completed)
        assertEquals(0, LocalProgress.show(show, emptyList(), counts, "local").completed)
    }

    @Test
    fun announcedSeasonDoesNotReopenSeriesUntilItsFirstEpisodeAirs() {
        val premiere = LocalDate.of(2026, 12, 10)
        val show = TmdbTitleDetails(
            id = 1,
            numberOfEpisodes = 12,
            seasons = listOf(
                TmdbSeasonSummary(1, episodeCount = 4, airDate = "2025-01-01"),
                TmdbSeasonSummary(2, episodeCount = 8, airDate = premiere.toString()),
            ),
            lastEpisodeToAir = TmdbEpisodeRef(1, 4),
        )
        assertEquals(4, airedEpisodeCount(show, premiere.minusDays(1)))
        assertEquals(5, airedEpisodeCount(show.copy(lastEpisodeToAir = TmdbEpisodeRef(2, 1)), premiere))
        assertEquals(12, totalEpisodeCount(show))
    }

    @Test
    fun partialSeasonRemainsInProgressEvenIfRemainingEpisodesUnaired() {
        val showWithThreeSeasons = TmdbTitleDetails(
            id = 2,
            numberOfEpisodes = 24,
            seasons = listOf(
                TmdbSeasonSummary(1, episodeCount = 8, airDate = "2022-09-01"),
                TmdbSeasonSummary(2, episodeCount = 8, airDate = "2024-08-29"),
                TmdbSeasonSummary(3, episodeCount = 8, airDate = "2026-10-01"),
            ),
            lastEpisodeToAir = TmdbEpisodeRef(3, 6),
        )
        val total = totalEpisodeCount(showWithThreeSeasons)!!
        assertEquals(24, total)
        val watched22 = (1..8).map { ep(1, it, it.toLong()) } +
            (1..8).map { ep(2, it, 10L + it) } +
            (1..6).map { ep(3, it, 20L + it) }
        val summary = LocalProgress.summaries(watched22).getValue("tv:tmdb:1")
        val merged = LibraryLogic.mergeSeries(emptyList(), mapOf("tv:tmdb:1" to summary), mapOf("tv:tmdb:1" to total))
        assertEquals(setOf(LibraryStatus.IN_PROGRESS), merged.single().statuses)
        assertEquals("S3E6 · 22/24 episoade", LibraryLogic.seriesLabel(summary, total))
    }

    @Test
    fun rewatchActivatesAfterGapAndReturnsFirstUnwatchedFallback() {
        val dayMs = 24L * 60 * 60 * 1000L
        val oldBase = 1_000_000L
        val now = oldBase + 30L * dayMs
        val counts = (1..6).associateWith { 24 }

        // S1..S5 văzute acum 30 de zile
        val oldEvents = (1..5).flatMap { s ->
            (1..24).map { e -> ep(s, e, oldBase + (s * 100L + e) * 1000L) }
        }
        // Acum utilizatorul revede S1E24
        val allEvents = oldEvents + ep(1, 24, now)

        val p = LocalProgress.show(show, allEvents, counts, "local")
        assertTrue(p.isRewatch)
        assertEquals(2, p.next?.season)
        assertEquals(1, p.next?.episode)
        assertEquals(6, p.firstUnwatchedNext?.season)
        assertEquals(1, p.firstUnwatchedNext?.episode)

        // Dacă utilizatorul sare revizionarea după momentul ultimei vizionări, revine la S6E1
        val skipped = LocalProgress.show(show, allEvents, counts, "local", rewatchSkippedAt = now)
        assertFalse(skipped.isRewatch)
        assertEquals(6, skipped.next?.season)
        assertEquals(1, skipped.next?.episode)
        assertNull(skipped.firstUnwatchedNext)

        // Dacă mai vede S2E1 după skip, revizionarea se reactivează pentru S2E2
        val resumedRewatch = LocalProgress.show(show, allEvents + ep(2, 1, now + 5_000L), counts, "local", rewatchSkippedAt = now)
        assertTrue(resumedRewatch.isRewatch)
        assertEquals(2, resumedRewatch.next?.season)
        assertEquals(2, resumedRewatch.next?.episode)
        assertEquals(6, resumedRewatch.firstUnwatchedNext?.season)
        assertEquals(1, resumedRewatch.firstUnwatchedNext?.episode)
    }

    @Test
    fun fullyWatchedSeriesRewatchedFromS1E1SuggestsS1E2() {
        val old = 1_000_000L
        val now = old + LocalProgress.REWATCH_GAP_MS + 10_000L
        val counts = mapOf(1 to 3)
        val events = listOf(ep(1, 1, old), ep(1, 2, old + 1), ep(1, 3, old + 2), ep(1, 1, now))
        val p = LocalProgress.show(show, events, counts, "local")
        assertTrue(p.isRewatch)
        assertEquals(1, p.next?.season)
        assertEquals(2, p.next?.episode)
        assertNull(p.firstUnwatchedNext)
    }

    @Test
    fun recentManualMarkDoesNotTriggerRewatch() {
        val base = 10_000_000L
        val counts = mapOf(1 to 4, 2 to 4)
        // Episoade marcate în aceeași zi (< 7 zile diferență)
        val events = listOf(ep(1, 1, base), ep(1, 2, base + 100), ep(1, 3, base + 200), ep(1, 4, base + 300), ep(2, 1, base + 400), ep(1, 4, base + 5_000L))
        val p = LocalProgress.show(show, events, counts, "local")
        assertFalse(p.isRewatch)
        assertEquals(2, p.next?.season)
        assertEquals(2, p.next?.episode)
    }
}
