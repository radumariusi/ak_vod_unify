package ro.ak.vodunify.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverKind
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverQuery
import ro.ak.vodunify.core.catalog.DiscoverRuntime
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.EpisodeAir
import ro.ak.vodunify.core.catalog.MovieReleaseEvent
import ro.ak.vodunify.core.catalog.ReleaseChannel
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleReleases
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.ui.home.FollowedTitle
import ro.ak.vodunify.ui.home.HomeSections
import ro.ak.vodunify.ui.home.NewReleaseViewing
import ro.ak.vodunify.ui.home.PersonalRows
import ro.ak.vodunify.ui.home.PersonalState
import java.time.LocalDate

class HomeSectionsTest {
    private val today = LocalDate.of(2026, 11, 21)

    private fun item(id: Long, kind: TitleKind) = CatalogItem(id, kind, "T$id", null, "", null, null, null)

    private fun movie(id: Long, date: String?) = FollowedTitle(TitleReleases(item(id, TitleKind.MOVIE), date, null, null))

    private fun show(id: Long, last: EpisodeAir?, next: EpisodeAir?, seen: Pair<Int, Int>? = null) =
        FollowedTitle(TitleReleases(item(id, TitleKind.TV), null, last, next), seen)

    @Test fun newMoviesAreFromTheLastMonthNewestFirst() {
        val list = listOf(movie(1, "2026-11-01"), movie(2, "2026-11-20"), movie(3, "2026-09-01"), movie(4, "2026-12-05"), movie(5, null))
        assertEquals(listOf(2L, 1L), HomeSections.newMovies(list, today).map { it.tmdbId })
        assertEquals(listOf(4L), HomeSections.soonMovies(list, today).map { it.tmdbId })
    }

    private fun movieWith(id: Long, vararg r: MovieReleaseEvent) =
        FollowedTitle(TitleReleases(item(id, TitleKind.MOVIE), null, null, null, r.toList()))

    @Test fun romanianCinemaBeatsUs() {
        val t = movieWith(
            1,
            MovieReleaseEvent(ReleaseChannel.CINEMA, "US", "2026-11-26"),
            MovieReleaseEvent(ReleaseChannel.CINEMA, "RO", "2026-12-05"),
        ).releases
        assertEquals(listOf("RO"), HomeSections.homeReleases(t).map { it.region })
    }

    @Test fun sameDayCinemasShareAHomePoster() {
        val t = movieWith(
            1,
            MovieReleaseEvent(ReleaseChannel.CINEMA, "US", "2026-11-20"),
            MovieReleaseEvent(ReleaseChannel.CINEMA, "RO", "2026-11-20"),
        )
        val release = checkNotNull(HomeSections.newMovies(listOf(t), today).single().release)
        assertEquals(listOf("RO", "US"), release.cinemaRegions)
    }

    @Test fun hidesWatchedMoviesAndKeepsOnlyUnseenEpisodesOfTheReleaseDay() {
        val date = "2026-11-20"
        val ep = EpisodeAir(1, 3, null, date)
        val series = show(4, ep, null)
        val poster = HomeSections.newEpisodes(listOf(series), today).single()
        val combined = HomeSections.withEpisodeRange(poster, (1..3).map { ep.copy(episode = it) }, null)
        val rows = PersonalRows(
            PersonalState.CONNECTED,
            newMovies = HomeSections.newMovies(listOf(movie(1, date), movie(2, date)), today),
            newEpisodes = listOf(combined),
        )
        val watched = NewReleaseViewing(setOf(1), mapOf(4L to setOf(EpisodeNumber(1, 1), EpisodeNumber(1, 3))))
        val visible = watched.hideWatched(rows)
        assertEquals(listOf(2L), visible.newMovies.map { it.tmdbId })
        assertEquals("S01E02 · 20.11", visible.newEpisodes.single().subtitle)
        val completed = watched.copy(episodes = mapOf(4L to (1..3).map { EpisodeNumber(1, it) }.toSet()))
        assertEquals(emptyList<Any>(), completed.hideWatched(rows).newEpisodes)
        assertEquals(rows, NewReleaseViewing(emptySet(), emptyMap()).hideWatched(rows))
    }

    @Test fun movieMovesFromSoonToNewAndCanBeInBoth() {
        val m = movieWith(
            7,
            MovieReleaseEvent(ReleaseChannel.CINEMA, "RO", "2026-11-14"),
            MovieReleaseEvent(ReleaseChannel.DIGITAL, "US", "2026-12-09"),
            MovieReleaseEvent(ReleaseChannel.STREAMING, "US", "2027-01-20", serviceId = "netflix", serviceName = "Netflix"),
        )
        val new = HomeSections.newMovies(listOf(m), today)
        val soon = HomeSections.soonMovies(listOf(m), today)
        assertEquals(ReleaseChannel.CINEMA, new.single().release?.channel)
        // Streaming bate digitalul: „acasă” înseamnă Netflix.
        assertEquals(ReleaseChannel.STREAMING, soon.single().release?.channel)
        assertEquals("20.01", soon.single().subtitle)
        // După data lansării în cinema, filmul trece în Noutăți.
        assertEquals(emptyList<Long>(), HomeSections.soonMovies(listOf(m), LocalDate.of(2027, 1, 21)).map { it.tmdbId })
    }

    @Test fun newEpisodesSkipWhatYouAlreadySaw() {
        val ep = EpisodeAir(2, 5, "X", "2026-11-18")
        val list = listOf(
            show(1, ep, null, seen = 2 to 4),
            show(2, ep, null, seen = 2 to 5),
            show(3, ep, null),
            show(4, EpisodeAir(1, 1, null, "2026-08-01"), null),
        )
        val out = HomeSections.newEpisodes(list, today)
        assertEquals(listOf(1L, 3L), out.map { it.tmdbId })
        assertEquals("S02E05 · 18.11", out.first().subtitle)
    }

    @Test fun soonEpisodesInTheNextWeeks() {
        val list = listOf(
            show(1, null, EpisodeAir(3, 1, null, "2026-12-01")),
            show(2, null, EpisodeAir(1, 1, null, "2027-06-01")),
            show(3, null, EpisodeAir(1, 2, null, "2026-11-25")),
        )
        assertEquals(listOf(3L, 1L), HomeSections.soonEpisodes(list, today).map { it.tmdbId })
    }

    @Test fun discoverParamsUseTheServiceLibrary() {
        val f = DiscoverFilters(
            kind = DiscoverKind.TV,
            sort = DiscoverSort.NEWEST,
            genreId = 18,
            excludeGenreId = 10767,
            period = DiscoverPeriod("2026", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)),
            service = DiscoverService("HBO Max", setOf(1899, 384), Market.US, owned = true),
            minVotes = 500,
            runtime = DiscoverRuntime.MEDIUM,
            country = "KR",
        )
        val p = DiscoverQuery.params(f, 2, "ro-RO", today)
        assertEquals("first_air_date.desc", p["sort_by"])
        assertEquals("2026-01-01", p["first_air_date.gte"])
        assertEquals("2026-11-21", p["first_air_date.lte"])
        assertEquals("384|1899", p["with_watch_providers"])
        assertEquals("US", p["watch_region"])
        assertEquals("KR", p["with_origin_country"])
        assertEquals("18", p["with_genres"])
        assertEquals("10767", p["without_genres"])
        assertEquals("500", p["vote_count.gte"])
        assertEquals("35", p["with_runtime.gte"])
        assertEquals("55", p["with_runtime.lte"])
        assertEquals("2", p["page"])
        assertNull(DiscoverQuery.params(DiscoverFilters(), 1, "ro-RO", today)["watch_region"])
    }

    @Test fun discoverRuntimeAndMergeAllWorkAcrossMoviesAndShows() {
        val movieFilters = DiscoverFilters(kind = DiscoverKind.ALL, runtime = DiscoverRuntime.LONG)
        val mp = DiscoverQuery.params(movieFilters, 1, "ro-RO", today, targetKind = TitleKind.MOVIE)
        val tp = DiscoverQuery.params(movieFilters, 1, "ro-RO", today, targetKind = TitleKind.TV)
        assertEquals("120", mp["with_runtime.gte"])
        assertEquals("55", tp["with_runtime.gte"])

        val m1 = item(1, TitleKind.MOVIE).copy(rating = 7.5, year = 2024)
        val m2 = item(2, TitleKind.MOVIE).copy(rating = 8.9, year = 2025)
        val s1 = item(3, TitleKind.TV).copy(rating = 8.2, year = 2026)

        assertEquals(listOf(1L, 3L, 2L), DiscoverQuery.mergeAll(listOf(m1, m2), listOf(s1), DiscoverSort.POPULAR).map { it.id })
        assertEquals(listOf(2L, 3L, 1L), DiscoverQuery.mergeAll(listOf(m1, m2), listOf(s1), DiscoverSort.TOP_RATED).map { it.id })
        assertEquals(listOf(3L, 2L, 1L), DiscoverQuery.mergeAll(listOf(m1, m2), listOf(s1), DiscoverSort.NEWEST).map { it.id })
    }

    @Test
    fun `full day label has the weekday`() {
        assertEquals("joi, 26 noiembrie 2026", HomeSections.fullDayLabel(LocalDate.of(2026, 11, 26)))
        val ms = java.time.ZonedDateTime.of(2026, 11, 22, 21, 30, 0, 0, java.time.ZoneId.of("Europe/Bucharest")).toInstant().toEpochMilli()
        assertEquals("Văzut duminică, 22 noiembrie 2026, 21:30", HomeSections.watchedLabel(ms, java.time.ZoneId.of("Europe/Bucharest")))
    }
}
