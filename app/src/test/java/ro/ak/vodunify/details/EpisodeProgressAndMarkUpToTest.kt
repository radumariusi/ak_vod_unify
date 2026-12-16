package ro.ak.vodunify.details

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.catalog.Episode
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.ui.details.EpisodeResumeInfo
import ro.ak.vodunify.ui.details.airedEpisodeNumbersUpTo
import ro.ak.vodunify.ui.details.episodeResumeInfo
import java.time.LocalDate

class EpisodeProgressAndMarkUpToTest {

    private fun episode(season: Int, number: Int, airDate: String?, runtime: Int? = 45) = Episode(
        season = season,
        number = number,
        name = "Episod $number",
        overview = "",
        stillUrl = null,
        airDate = airDate,
        runtimeMinutes = runtime,
    )

    private fun resume(type: String, season: Int?, episode: Int?, progress: Float?, positionMs: Long? = null) =
        ResumePointEntity(
            id = "local|tv:tmdb:1399",
            source = "local",
            ref = TrackedRef(
                mediaKey = "tv:tmdb:1399",
                type = type,
                title = "Show",
                year = 2024,
                season = season,
                episode = episode,
                episodeTitle = null,
                tmdbId = 1399L,
                imdbId = null,
                traktId = null,
                tvdbId = null,
            ),
            progress = progress,
            updatedAt = 1_000L,
            remoteId = null,
            positionMs = positionMs,
        )

    @Test
    fun `airedEpisodeNumbersUpTo marks only aired episodes from E01 up to target`() {
        val today = LocalDate.of(2026, 5, 10)
        val season2 = listOf(
            episode(2, 1, "2026-04-01"),
            episode(2, 2, "2026-04-08"),
            episode(2, 3, "2026-05-10"),
            episode(2, 4, "2026-05-17"), // viitor
            episode(2, 5, null), // fără dată = neapărut
        )

        assertEquals(
            listOf(EpisodeNumber(2, 1), EpisodeNumber(2, 2), EpisodeNumber(2, 3)),
            airedEpisodeNumbersUpTo(season2, season = 2, upToNumber = 5, today = today),
        )
        assertEquals(
            listOf(EpisodeNumber(2, 1), EpisodeNumber(2, 2)),
            airedEpisodeNumbersUpTo(season2, season = 2, upToNumber = 2, today = today),
        )
    }

    @Test
    fun `episodeResumeInfo matches episode and formats minutes or percent fallback`() {
        val ep = episode(2, 4, "2026-04-01", runtime = 50)

        assertEquals(
            EpisodeResumeInfo(0.42f, "În curs · min. 21"),
            episodeResumeInfo(ep, resume("EPISODE", 2, 4, progress = 0.42f, positionMs = 21 * 60_000L)),
        )
        assertEquals(
            EpisodeResumeInfo(0.50f, "În curs · min. 25"),
            episodeResumeInfo(ep, resume("EPISODE", 2, 4, progress = 0.50f, positionMs = null)),
        )
        assertEquals(
            EpisodeResumeInfo(0.35f, "În curs · 35%"),
            episodeResumeInfo(
                episode(2, 4, "2026-04-01", runtime = null),
                resume("EPISODE", 2, 4, progress = 0.35f, positionMs = null),
            ),
        )
        assertNull(episodeResumeInfo(ep, resume("EPISODE", 2, 5, progress = 0.5f)))
        assertNull(episodeResumeInfo(ep, resume("MOVIE", 2, 4, progress = 0.5f)))
    }
}
