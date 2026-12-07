package ro.ak.vodunify.scrobble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.ResumePoint
import ro.ak.vodunify.core.connector.WatchEvent
import ro.ak.vodunify.core.scrobble.DebridStreamTraktRules
import java.time.Instant

class DebridStreamTraktSyncTest {
    private val movie = MediaRef(
        type = MediaType.MOVIE,
        ids = ExternalIds(tmdb = 603, imdb = "tt0133093", trakt = 481),
        title = "The Matrix",
        year = 1999,
    )

    private val episode1 = MediaRef(
        type = MediaType.EPISODE,
        ids = ExternalIds(tmdb = 250307, trakt = 2001),
        title = "MobLand",
        year = 2025,
        season = 1,
        episode = 1,
        episodeTitle = "Stick or Twist",
    )

    private val showOnly = MediaRef(
        type = MediaType.SHOW,
        ids = ExternalIds(tmdb = 250307),
        title = "MobLand",
        year = 2025,
    )

    @Test
    fun ignoresOldHistoryBeforeBaseline() {
        val baseline = 1_000_000L
        val events = listOf(
            WatchEvent(movie, Instant.ofEpochMilli(500_000L), "trakt", remoteId = 1L),
            WatchEvent(episode1, Instant.ofEpochMilli(999_999L), "trakt", remoteId = 2L),
            WatchEvent(episode1, Instant.ofEpochMilli(1_005_000L), "trakt", remoteId = 3L),
            WatchEvent(showOnly, Instant.ofEpochMilli(1_010_000L), "trakt", remoteId = 4L),
        )
        val picked = DebridStreamTraktRules.selectNewHistory(
            events = events,
            baselineMs = baseline,
            cursorMs = baseline,
            seenRemoteIds = emptySet(),
        )
        assertEquals(listOf(3L), picked.map { it.remoteId })
    }

    @Test
    fun deduplicatesSeenRemoteIdsAtSameCursorTimestamp() {
        val baseline = 1_000_000L
        val cursor = 1_200_000L
        val events = listOf(
            WatchEvent(movie, Instant.ofEpochMilli(1_200_000L), "trakt", remoteId = 10L),
            WatchEvent(episode1, Instant.ofEpochMilli(1_200_000L), "trakt", remoteId = 11L),
            WatchEvent(movie, Instant.ofEpochMilli(1_300_000L), "trakt", remoteId = 12L),
        )
        val picked = DebridStreamTraktRules.selectNewHistory(
            events = events,
            baselineMs = baseline,
            cursorMs = cursor,
            seenRemoteIds = setOf(10L),
        )
        assertEquals(listOf(11L, 12L), picked.map { it.remoteId })
    }

    @Test
    fun selectsOnlyNewPlaybackAboveThresholdAndBaseline() {
        val baseline = 1_000_000L
        val points = listOf(
            // Vechi, înainte de conectare -> ignorat
            ResumePoint(movie, 0.40f, Instant.ofEpochMilli(900_000L), "trakt", 1L),
            // Progres aproape 0 -> ignorat
            ResumePoint(movie, 0.001f, Instant.ofEpochMilli(1_100_000L), "trakt", 2L),
            // Deja importat la 1_200_000 -> ignorat
            ResumePoint(movie, 0.35f, Instant.ofEpochMilli(1_200_000L), "trakt", 3L),
            // Pauză nouă pe episod -> acceptat
            ResumePoint(episode1, 0.52f, Instant.ofEpochMilli(1_250_000L), "trakt", 4L),
            // Tip SHOW fără episod -> ignorat
            ResumePoint(showOnly, 0.50f, Instant.ofEpochMilli(1_260_000L), "trakt", 5L),
        )
        val picked = DebridStreamTraktRules.selectNewPlayback(
            points = points,
            baselineMs = baseline,
            lastImportedAt = mapOf(movie.itemKey to 1_200_000L),
        )
        assertEquals(1, picked.size)
        assertEquals(episode1.itemKey, picked.single().media.itemKey)
        assertEquals(0.52f, picked.single().progress!!, 0.0001f)
    }

    @Test
    fun acceptsNewerPauseForSameTitle() {
        val baseline = 1_000_000L
        val points = listOf(
            ResumePoint(movie, 0.65f, Instant.ofEpochMilli(1_500_000L), "trakt", 9L),
        )
        val picked = DebridStreamTraktRules.selectNewPlayback(
            points = points,
            baselineMs = baseline,
            lastImportedAt = mapOf(movie.itemKey to 1_200_000L),
        )
        assertEquals(1, picked.size)
        assertEquals(0.65f, picked.single().progress!!, 0.0001f)
    }

    @Test
    fun prunesMapsToMaxSizeKeepingNewest() {
        val big = (1..250).associate { "k$it" to it.toLong() }
        val pruned = DebridStreamTraktRules.prunePlaybackMap(big, maxSize = 200)
        assertEquals(200, pruned.size)
        assertTrue(pruned.containsKey("k250"))
        assertTrue(!pruned.containsKey("k1"))
    }
}
