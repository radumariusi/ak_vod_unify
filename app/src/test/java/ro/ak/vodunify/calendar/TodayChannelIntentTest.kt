package ro.ak.vodunify.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.android.TodayChannel
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.ui.navigation.Routes
import ro.ak.vodunify.ui.navigation.shouldUseSingleTopForTitleIntent

class TodayChannelIntentTest {

    @Test
    fun parsesValidMovieEpisodeAndTvTargets() {
        assertEquals(TitleKind.MOVIE to 603L, TodayChannel.parseItemTarget("movie-603"))
        assertEquals(TitleKind.TV to 1399L, TodayChannel.parseItemTarget("episode-1399-2-5"))
        assertEquals(TitleKind.TV to 94997L, TodayChannel.parseItemTarget("tv-94997"))
        assertEquals(TitleKind.TV to 1399L, TodayChannel.parseItemTarget("  episode-1399-0-1  "))
    }

    @Test
    fun rejectsNullBlankAndMalformedTargets() {
        assertNull(TodayChannel.parseItemTarget(null))
        assertNull(TodayChannel.parseItemTarget(""))
        assertNull(TodayChannel.parseItemTarget("   "))
        assertNull(TodayChannel.parseItemTarget("movie-0"))
        assertNull(TodayChannel.parseItemTarget("movie--603"))
        assertNull(TodayChannel.parseItemTarget("movie-abc"))
        assertNull(TodayChannel.parseItemTarget("tv-0"))
        assertNull(TodayChannel.parseItemTarget("episode-1399-2"))
        assertNull(TodayChannel.parseItemTarget("episode-1399-0-0"))
        assertNull(TodayChannel.parseItemTarget("episode-xyz-1-2"))
        assertNull(TodayChannel.parseItemTarget("unknown-603"))
    }

    @Test
    fun singleTopForTitleIntentOnlyMatchesSameTitleRouteKindAndId() {
        assertTrue(
            shouldUseSingleTopForTitleIntent(
                currentRoute = Routes.TITLE,
                currentKindPath = "movie",
                currentId = 603L,
                targetKind = TitleKind.MOVIE,
                targetId = 603L,
            ),
        )
        assertFalse(
            shouldUseSingleTopForTitleIntent(
                currentRoute = Routes.TITLE,
                currentKindPath = "movie",
                currentId = 603L,
                targetKind = TitleKind.MOVIE,
                targetId = 604L,
            ),
        )
        assertFalse(
            shouldUseSingleTopForTitleIntent(
                currentRoute = Routes.TITLE,
                currentKindPath = "movie",
                currentId = 603L,
                targetKind = TitleKind.TV,
                targetId = 603L,
            ),
        )
        assertFalse(
            shouldUseSingleTopForTitleIntent(
                currentRoute = "home",
                currentKindPath = "movie",
                currentId = 603L,
                targetKind = TitleKind.MOVIE,
                targetId = 603L,
            ),
        )
    }
}
