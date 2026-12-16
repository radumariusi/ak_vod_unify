package ro.ak.vodunify.playback

import org.junit.Assert.assertEquals
import org.junit.Test
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.playback.WatchNextChannel
import ro.ak.vodunify.ui.home.PersonalItem

class WatchNextChannelTest {

    private fun movieItem(id: Long, watchedAt: Long? = 1_000L) = PersonalItem(
        key = "resume:movie:$id",
        kind = TitleKind.MOVIE,
        tmdbId = id,
        title = "Movie $id",
        subtitle = "42%",
        backdropUrl = null,
        posterUrl = null,
        progress = 0.42f,
        showsProgress = true,
        watchedAt = watchedAt,
    )

    private fun showItem(
        id: Long,
        prefix: String,
        season: Int? = 1,
        episode: Int? = 2,
        watchedAt: Long? = 1_000L,
    ) = PersonalItem(
        key = "$prefix:$id",
        kind = TitleKind.TV,
        tmdbId = id,
        title = "Show $id",
        subtitle = "S01E02",
        backdropUrl = null,
        posterUrl = null,
        progress = if (prefix == "resume") 0.3f else null,
        showsProgress = prefix == "resume",
        watchedAt = watchedAt,
        season = season,
        episode = episode,
    )

    @Test
    fun prioritizesContinueWatchingSortedByWatchedAtThenUpNextAndDeduplicatesByMediaKey() {
        val m1 = movieItem(603L, watchedAt = 5_000L)
        val s1Continue = showItem(1399L, prefix = "resume", season = 2, episode = 4, watchedAt = 8_000L)
        val s1UpNextDuplicate = showItem(1399L, prefix = "upnext", season = 2, episode = 5, watchedAt = 9_000L)
        val s2UpNext = showItem(70523L, prefix = "upnext", season = 1, episode = 3, watchedAt = 7_000L)
        val missingId = movieItem(1L).copy(tmdbId = null)

        val entries = WatchNextChannel.buildEntries(
            continueMovies = listOf(m1, missingId),
            continueShows = listOf(s1Continue),
            upNextShows = listOf(s1UpNextDuplicate, s2UpNext),
        )

        assertEquals(3, entries.size)
        assertEquals(listOf("tv:tmdb:1399", "movie:tmdb:603", "tv:tmdb:70523"), entries.map { it.mediaKey })
        assertEquals(
            listOf(
                WatchNextChannel.WATCH_NEXT_TYPE_CONTINUE,
                WatchNextChannel.WATCH_NEXT_TYPE_CONTINUE,
                WatchNextChannel.WATCH_NEXT_TYPE_NEXT,
            ),
            entries.map { it.watchNextType },
        )
        assertEquals("episode-1399-2-4", entries[0].targetItem)
        assertEquals("movie-603", entries[1].targetItem)
        assertEquals("episode-70523-1-3", entries[2].targetItem)
    }

    @Test
    fun capsEntriesAtFifteen() {
        val movies = (1L..10L).map { movieItem(it, watchedAt = 100L + it) }
        val shows = (101L..110L).map { showItem(it, prefix = "upnext", season = 1, episode = 1, watchedAt = it) }

        val entries = WatchNextChannel.buildEntries(
            continueMovies = movies,
            continueShows = emptyList(),
            upNextShows = shows,
        )

        assertEquals(WatchNextChannel.MAX_PROGRAMS, entries.size)
        // All 10 continue movies + first 5 upNext shows
        assertEquals(10, entries.count { it.watchNextType == WatchNextChannel.WATCH_NEXT_TYPE_CONTINUE })
        assertEquals(5, entries.count { it.watchNextType == WatchNextChannel.WATCH_NEXT_TYPE_NEXT })
    }
}
