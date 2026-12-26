package ro.ak.vodunify.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.model.EpisodeEntry
import ro.ak.vodunify.core.calendar.model.MovieReleaseKind
import ro.ak.vodunify.core.calendar.time.RomaniaTime
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.calendar.CalendarMode
import ro.ak.vodunify.ui.calendar.CalendarTab
import ro.ak.vodunify.ui.calendar.CalendarUiState
import ro.ak.vodunify.ui.calendar.toItem
import java.time.LocalDate

class CalendarFiltersTest {

    private val day = LocalDate.of(2026, 12, 16)

    private fun episodeItem(
        epNum: Int,
        watched: Boolean,
        followed: Boolean = true,
    ) = EpisodeEntry(
        showId = 100 + epNum,
        showName = "Serial $epNum",
        posterUrl = null,
        stillUrl = null,
        seasonNumber = 1,
        episodeNumber = epNum,
        episodeTitle = "Ep $epNum",
        overview = null,
        releaseAt = day.atTime(10, 0).atZone(RomaniaTime.ZONE),
        timeIsApproximate = false,
        watchOn = null,
        watchRegion = null,
        availability = emptyList(),
        tmdbRating = 8.0,
        tmdbVotes = 200,
        imdbId = null,
        categories = emptySet(),
        isSeasonPremiere = epNum == 1,
        isNewShow = true,
        isFollowed = followed,
    ).toItem(watched = watched)

    @Test
    fun hideWatchedFiltersWatchedEntriesAndCombinesWithOtherToggles() {
        val unwatchedFollowed = episodeItem(1, watched = false, followed = true)
        val watchedFollowed = episodeItem(2, watched = true, followed = true)
        val unwatchedOther = episodeItem(3, watched = false, followed = false)
        val rejectedWatched = episodeItem(4, watched = true, followed = true)

        val base = CalendarUiState(
            passed = listOf(unwatchedFollowed, watchedFollowed, unwatchedOther),
            rejected = listOf(rejectedWatched),
        )

        assertEquals(3, base.visible.size)

        val hidden = base.copy(hideWatched = true)
        assertEquals(listOf(unwatchedFollowed, unwatchedOther), hidden.visible)

        val hiddenAndFollowed = base.copy(hideWatched = true, onlyFollowed = true, showRejected = true)
        assertEquals(listOf(unwatchedFollowed), hiddenAndFollowed.visible)
    }

    @Test
    fun activeFilterCountReflectsActiveFlagsAndMovieKindsOnlyWhenTabIncludesMovies() {
        val showsDefault = CalendarUiState(tab = CalendarTab.SHOWS)
        assertEquals(0, showsDefault.activeFilterCount)

        // movieKinds modified on SHOWS tab should NOT count
        val showsCustomMovieKinds = showsDefault.copy(
            movieKinds = setOf(MovieReleaseKind.STREAMING),
        )
        assertEquals(0, showsCustomMovieKinds.activeFilterCount)

        // movieKinds modified on MOVIES or ALL tab SHOULD count
        val moviesCustomMovieKinds = showsCustomMovieKinds.copy(tab = CalendarTab.MOVIES)
        assertEquals(1, moviesCustomMovieKinds.activeFilterCount)

        val allFilters = CalendarUiState(
            tab = CalendarTab.ALL,
            onlyFollowed = true,
            onlyMyApps = true,
            showRejected = true,
            hideWatched = true,
            movieKinds = setOf(MovieReleaseKind.CINEMA_RO),
        )
        assertEquals(5, allFilters.activeFilterCount)
    }

    @Test
    fun calendarTabAndModeDefaultsAndNormalization() {
        val defaultState = CalendarUiState()
        assertEquals(CalendarTab.ALL, defaultState.tab)
        assertTrue(defaultState.tab.includesMovies && defaultState.tab.includesEpisodes)
        assertEquals(CalendarTab.ALL, CalendarTab.fromNameOrDefault(null))
        assertEquals(CalendarTab.ALL, CalendarTab.fromNameOrDefault("UNKNOWN"))
        assertEquals(CalendarTab.SHOWS, CalendarTab.fromNameOrDefault("SHOWS"))
        assertEquals(CalendarTab.MOVIES, CalendarTab.fromNameOrDefault("MOVIES"))

        assertEquals(CalendarMode.TODAY, CalendarMode.fromNameOrDefault(null))
        assertEquals(CalendarMode.TODAY, CalendarMode.fromNameOrDefault("INVALID"))
        for (mode in CalendarMode.entries) {
            assertEquals(mode, CalendarMode.fromNameOrDefault(mode.name))
        }

        try {
            assertEquals("ALL", UiPrefs.calendarDefaultTab.value)
            UiPrefs.setCalendarDefaultTab("MOVIES")
            assertEquals("MOVIES", UiPrefs.calendarDefaultTab.value)
            UiPrefs.setCalendarDefaultTab("BAD")
            assertEquals("ALL", UiPrefs.calendarDefaultTab.value)

            assertEquals("TODAY", UiPrefs.calendarDefaultMode.value)
            UiPrefs.setCalendarDefaultMode("MONTH")
            assertEquals("MONTH", UiPrefs.calendarDefaultMode.value)
            UiPrefs.setCalendarDefaultMode("BAD")
            assertEquals("TODAY", UiPrefs.calendarDefaultMode.value)
        } finally {
            UiPrefs.setCalendarDefaultTab("ALL")
            UiPrefs.setCalendarDefaultMode("TODAY")
        }
    }
}
