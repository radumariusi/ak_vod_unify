package ro.ak.vodunify.home

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.Episode
import ro.ak.vodunify.core.catalog.EpisodeAir
import ro.ak.vodunify.core.catalog.Season
import ro.ak.vodunify.core.catalog.SeasonSummary
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.db.WatchEventEntity
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.tracking.LocalUpNext
import ro.ak.vodunify.core.tracking.SeriesSummary
import ro.ak.vodunify.ui.home.PersonalMapper
import ro.ak.vodunify.ui.home.PersonalRows
import ro.ak.vodunify.ui.home.PersonalState
import java.time.LocalDate

class LocalUpNextTest {
    private val today = LocalDate.of(2026, 11, 21)

    private fun showDetails(
        id: Long,
        title: String,
        seasons: List<SeasonSummary>,
        lastAired: EpisodeAir?,
    ) = TitleDetails(
        item = CatalogItem(
            id = id,
            kind = TitleKind.TV,
            title = title,
            year = 2024,
            overview = "Show overview",
            posterUrl = "https://img/poster_$id.jpg",
            backdropUrl = "https://img/bg_$id.jpg",
            rating = 8.2,
            genreIds = listOf(18),
        ),
        originalTitle = null,
        tagline = null,
        genres = listOf("Dramă"),
        runtimeMinutes = 50,
        seasonCount = seasons.size,
        episodeCount = seasons.sumOf { it.episodeCount },
        status = "Returning Series",
        voteCount = 200,
        cast = emptyList(),
        crew = emptyList(),
        studios = emptyList(),
        seasons = seasons,
        availability = emptyList(),
        recommendations = emptyList(),
        imdbId = "tt$id",
        trailerYoutubeKey = null,
        nextEpisode = null,
        lastAiredEpisode = lastAired,
    )

    private fun watchEvent(id: Long, season: Int, episode: Int, watchedAt: Long) = WatchEventEntity(
        id = "local|tv:tmdb:$id:s${season}e$episode@$watchedAt",
        source = LOCAL_SOURCE,
        ref = TrackedRef(
            mediaKey = "tv:tmdb:$id",
            type = "EPISODE",
            title = "Show $id",
            year = 2024,
            season = season,
            episode = episode,
            episodeTitle = null,
            tmdbId = id,
            imdbId = "tt$id",
            traktId = null,
            tvdbId = null,
        ),
        watchedAt = watchedAt,
    )

    @Test
    fun computesNextAiredEpisodeAndSeasonRolloverAndSkipsContinueHiddenAndUnaired() = runTest {
        val summaries = mapOf(
            "tv:tmdb:100" to SeriesSummary("Serial 100", 100L, "tt100", 1, 1, 1, 5_000L),
            "tv:tmdb:101" to SeriesSummary("Serial 101", 101L, "tt101", 3, 1, 3, 4_000L),
            "tv:tmdb:102" to SeriesSummary("Serial 102", 102L, "tt102", 1, 1, 1, 6_000L),
            "tv:tmdb:103" to SeriesSummary("Serial 103", 103L, "tt103", 1, 1, 1, 3_000L),
            "tv:tmdb:104" to SeriesSummary("Serial 104", 104L, "tt104", 1, 1, 1, 2_000L),
        )
        val watches = listOf(
            watchEvent(100L, 1, 1, 5_000L),
            watchEvent(101L, 1, 3, 4_000L),
            watchEvent(102L, 1, 1, 6_000L),
            watchEvent(103L, 1, 1, 3_000L),
            watchEvent(104L, 1, 1, 2_000L),
        )
        val details = mapOf(
            // 100: next aired episode in same season (S01E02)
            100L to showDetails(
                100L,
                "Serial 100",
                listOf(SeasonSummary(1, "Sezonul 1", 4, 2024, "2024-01-01")),
                EpisodeAir(1, 3, "Ep 3", "2026-11-10"),
            ),
            // 101: watched S01E03 (end of S1) -> rollover to S02E01
            101L to showDetails(
                101L,
                "Serial 101",
                listOf(
                    SeasonSummary(1, "Sezonul 1", 3, 2024, "2024-01-01"),
                    SeasonSummary(2, "Sezonul 2", 5, 2026, "2026-10-01"),
                ),
                EpisodeAir(2, 2, "Ep 2", "2026-11-01"),
            ),
            // 102: active in continueShows -> skipped
            102L to showDetails(
                102L,
                "Serial 102",
                listOf(SeasonSummary(1, "Sezonul 1", 4, 2024, "2024-01-01")),
                EpisodeAir(1, 2, "Ep 2", "2026-11-01"),
            ),
            // 103: hidden -> skipped
            103L to showDetails(
                103L,
                "Serial 103",
                listOf(SeasonSummary(1, "Sezonul 1", 4, 2024, "2024-01-01")),
                EpisodeAir(1, 2, "Ep 2", "2026-11-01"),
            ),
            // 104: next episode airDate is in the future (and lastAired was null) -> skipped
            104L to showDetails(
                104L,
                "Serial 104",
                listOf(SeasonSummary(1, "Sezonul 1", 2, 2026, "2026-11-15")),
                null,
            ),
        )
        val seasons = mapOf(
            (100L to 1) to Season(
                1,
                "S1",
                "",
                listOf(
                    Episode(1, 1, "Pilot", "", null, "2026-11-01", 45),
                    Episode(1, 2, "Al doilea pas", "Ep overview", "https://img/still_100_2.jpg", "2026-11-08", 48),
                ),
            ),
            (101L to 2) to Season(
                2,
                "S2",
                "",
                listOf(
                    Episode(2, 1, "Început nou", "", null, "2026-10-01", 50),
                ),
            ),
            (104L to 1) to Season(
                1,
                "S1",
                "",
                listOf(
                    Episode(1, 1, "Ep 1", "", null, "2026-11-15", 45),
                    Episode(1, 2, "Viitor", "", null, "2026-12-01", 45),
                ),
            ),
        )

        val result = LocalUpNext.compute(
            seriesSummaries = summaries,
            latestWatches = watches,
            activeContinueKeys = setOf("tv:tmdb:102"),
            hiddenTitles = mapOf("tv:tmdb:103" to 4_000L),
            today = today,
            dispatcher = Dispatchers.Unconfined,
            loadDetails = { details[it] },
            loadSeason = { id, s -> seasons[id to s] },
        )

        assertEquals(listOf("upnext:tv:tmdb:100:s1e2", "upnext:tv:tmdb:101:s2e1"), result.map { it.key })

        val first = result[0]
        assertEquals("S01E02 · Al doilea pas", first.subtitle)
        assertEquals("S01E02", first.episodeCode)
        assertEquals(1, first.season)
        assertEquals(2, first.episode)
        assertEquals("Al doilea pas", first.episodeTitle)
        assertEquals("https://img/still_100_2.jpg", first.backdropUrl)
        assertFalse(first.showsProgress)
        assertNull(first.progress)

        val second = result[1]
        assertEquals("S02E01 · Început nou", second.subtitle)
        assertEquals("https://img/bg_101.jpg", second.backdropUrl)
        assertEquals(2, second.season)
        assertEquals(1, second.episode)

        // PersonalRows.continueEmpty must be false when only upNextShows is populated
        val rows = PersonalRows(PersonalState.CONNECTED, upNextShows = result)
        assertFalse(rows.continueEmpty)
        assertTrue(PersonalRows(PersonalState.CONNECTED).continueEmpty)
    }

    @Test
    fun personalMapperResumePopulatesEpisodeMetadata() {
        val entity = ResumePointEntity(
            id = "local|tv:tmdb:55:s3e4",
            source = LOCAL_SOURCE,
            ref = TrackedRef(
                mediaKey = "tv:tmdb:55",
                type = "EPISODE",
                title = "Serial",
                year = 2023,
                season = 3,
                episode = 4,
                episodeTitle = "Capitolul 4",
                tmdbId = 55L,
                imdbId = null,
                traktId = null,
                tvdbId = null,
            ),
            progress = 0.35f,
            updatedAt = 1_000L,
            remoteId = null,
        )
        val item = PersonalMapper.resume(entity, null)
        assertEquals(3, item.season)
        assertEquals(4, item.episode)
        assertEquals("Capitolul 4", item.episodeTitle)
    }

    @Test
    fun localUpNextEmitsRewatchBadgeAndSupportsSkip() = runTest {
        val oldBase = 1_000_000L
        val now = oldBase + 30L * 24 * 60 * 60 * 1000L
        val summaries = mapOf("tv:tmdb:200" to SeriesSummary("Serial 200", 200L, "tt200", 4, 1, 2, now))
        val watches = listOf(
            watchEvent(200L, 1, 1, oldBase),
            watchEvent(200L, 1, 2, oldBase + 100),
            watchEvent(200L, 2, 1, oldBase + 200),
            watchEvent(200L, 2, 2, oldBase + 300),
            watchEvent(200L, 1, 2, now),
        )
        val details = mapOf(
            200L to showDetails(
                200L,
                "Serial 200",
                listOf(
                    SeasonSummary(1, "Sezonul 1", 2, 2020, "2020-01-01"),
                    SeasonSummary(2, "Sezonul 2", 2, 2021, "2021-01-01"),
                    SeasonSummary(3, "Sezonul 3", 2, 2022, "2022-01-01"),
                ),
                EpisodeAir(3, 1, "Unwatched", "2022-01-01"),
            ),
        )
        val seasons = mapOf(
            (200L to 2) to Season(2, "S2", "", listOf(Episode(2, 1, "Reîntoarcerea", "", null, "2021-01-01", 45))),
            (200L to 3) to Season(3, "S3", "", listOf(Episode(3, 1, "Nou", "", null, "2022-01-01", 45))),
        )

        val rewatchItems = LocalUpNext.compute(
            seriesSummaries = summaries,
            latestWatches = watches,
            activeContinueKeys = emptySet(),
            hiddenTitles = emptyMap(),
            today = today,
            dispatcher = Dispatchers.Unconfined,
            loadDetails = { details[it] },
            loadSeason = { id, s -> seasons[id to s] },
        )
        assertEquals(1, rewatchItems.size)
        assertTrue(rewatchItems[0].isRewatch)
        assertEquals("S02E01 · Revizionare · Reîntoarcerea", rewatchItems[0].subtitle)
        assertEquals("S03E01", rewatchItems[0].unwatchedNextCode)

        val skippedItems = LocalUpNext.compute(
            seriesSummaries = summaries,
            latestWatches = watches,
            activeContinueKeys = emptySet(),
            hiddenTitles = emptyMap(),
            today = today,
            dispatcher = Dispatchers.Unconfined,
            rewatchSkips = mapOf("tv:tmdb:200" to now),
            loadDetails = { details[it] },
            loadSeason = { id, s -> seasons[id to s] },
        )
        assertEquals(1, skippedItems.size)
        assertFalse(skippedItems[0].isRewatch)
        assertEquals("S03E01 · Nou", skippedItems[0].subtitle)
        assertNull(skippedItems[0].unwatchedNextCode)
    }
}
