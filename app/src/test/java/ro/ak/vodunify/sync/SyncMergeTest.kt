package ro.ak.vodunify.sync

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.model.ContentFilter
import ro.ak.vodunify.core.playback.BadgePriority
import ro.ak.vodunify.core.playback.PosterBadgeMode
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.prefs.HomeRowsConfig
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.sync.CalendarMarkState
import ro.ak.vodunify.core.sync.SyncMerge
import ro.ak.vodunify.core.sync.SyncSnapshot
import ro.ak.vodunify.core.sync.SyncedBadgePolicy
import ro.ak.vodunify.core.sync.SyncedCalendarMark
import ro.ak.vodunify.core.sync.SyncedCalendarState
import ro.ak.vodunify.core.sync.SyncedPosterBadges
import ro.ak.vodunify.core.sync.SyncedRef
import ro.ak.vodunify.core.sync.SyncedResumePoint
import ro.ak.vodunify.core.sync.SyncedServiceApp
import ro.ak.vodunify.core.sync.SyncedServiceProfile
import ro.ak.vodunify.core.sync.SyncedWatchEvent
import ro.ak.vodunify.core.sync.SyncedWatchlistItem

class SyncMergeTest {
    private val now = 1_700_000_000_000L

    private fun movieRef(id: Long, title: String = "Movie $id") =
        SyncedRef("movie:tmdb:$id", "MOVIE", title, tmdbId = id)

    private fun episodeRef(showId: Long, season: Int, episode: Int) =
        SyncedRef("tv:tmdb:$showId", "EPISODE", "Show $showId", season = season, episode = episode, tmdbId = showId)

    @Test
    fun `merges tv history and phone watchlist bidirectionally and propagates deletions`() {
        val tvEvent = SyncedWatchEvent("local|tv:tmdb:10:s1e1@${now - 5_000}", "local", episodeRef(10, 1, 1), now - 5_000)
        val deletedWatch = SyncedWatchEvent("local|movie:tmdb:20@${now - 10_000}", "local", movieRef(20), now - 10_000)
        val staleResume = SyncedResumePoint("local|tv:tmdb:10:s1e1", "local", episodeRef(10, 1, 1), 0.5f, now - 8_000)

        val tv = SyncSnapshot(
            updatedAt = now - 4_000,
            history = listOf(tvEvent, deletedWatch),
            resumes = listOf(staleResume),
            watchlist = listOf(SyncedWatchlistItem("local|movie:tmdb:99", "local", movieRef(99), now - 9_000)),
            serviceProfile = SyncedServiceProfile(
                updatedAt = now - 3_000,
                fromTv = true,
                services = listOf(SyncedServiceApp("netflix", "netflix", "com.netflix.ninja", "Netflix")),
                serviceMarkets = mapOf("prime" to Market.US),
                posterBadges = SyncedPosterBadges(
                    policies = mapOf(PosterStage.UNWATCHED to SyncedBadgePolicy(PosterBadgeMode.ALL, listOf(BadgePriority.STREAMING_RO))),
                ),
            ),
        )
        val phone = SyncSnapshot(
            updatedAt = now - 2_000,
            watchlist = listOf(SyncedWatchlistItem("local|movie:tmdb:50", "local", movieRef(50), now - 2_000)),
            watchlistDeletions = mapOf("movie:tmdb:99" to now - 1_000),
            historyDeletions = mapOf("movie:tmdb:20" to now - 1_500),
        )

        val tvOutcome = SyncMerge.merge(tv, phone, now)
        val merged = tvOutcome.merged
        assertTrue(tvOutcome.localNeedsUpdate)
        assertTrue(tvOutcome.remoteNeedsUpload)
        // Ep. watched on TV survives and suppresses its older resume; deleted movie:20 is gone; phone watchlist item:50 survives; movie:99 deletion propagates.
        assertEquals(listOf("tv:tmdb:10"), merged.history.map { it.ref.mediaKey })
        assertTrue(merged.resumes.isEmpty())
        assertEquals(listOf("movie:tmdb:50"), merged.watchlist.map { it.ref.mediaKey })
        assertEquals("com.netflix.ninja", merged.serviceProfile?.services?.single()?.packageName)
        assertEquals(Market.US, merged.serviceProfile?.serviceMarkets?.get("prime"))

        // Idempotent when merged again with itself:
        val second = SyncMerge.merge(merged, merged, now)
        assertFalse(second.localNeedsUpdate)
        assertFalse(second.remoteNeedsUpload)
    }

    @Test
    fun `merges calendar per-id marks preserving both devices changes and latest state`() {
        val tv = SyncSnapshot(
            updatedAt = now - 5_000,
            calendar = SyncedCalendarState(
                settingsUpdatedAt = now - 5_000,
                hiddenCategories = setOf(ContentFilter.ANIME),
                showMarks = mapOf(
                    1 to SyncedCalendarMark(1, "Show A", CalendarMarkState.FOLLOWED, now - 10_000),
                ),
            ),
        )
        val phone = SyncSnapshot(
            updatedAt = now - 1_000,
            calendar = SyncedCalendarState(
                settingsUpdatedAt = now - 1_000,
                hiddenCategories = setOf(ContentFilter.ANIME, ContentFilter.REALITY),
                showMarks = mapOf(
                    1 to SyncedCalendarMark(1, "Show A", CalendarMarkState.HIDDEN, now - 1_000),
                    2 to SyncedCalendarMark(2, "Show B", CalendarMarkState.FOLLOWED, now - 1_000),
                ),
            ),
        )

        val merged = SyncMerge.merge(tv, phone, now).merged.calendar!!
        assertEquals(CalendarMarkState.HIDDEN, merged.showMarks[1]?.state)
        assertEquals(CalendarMarkState.FOLLOWED, merged.showMarks[2]?.state)
        assertTrue(ContentFilter.REALITY in merged.hiddenCategories)
    }

    @Test
    fun `merges homeRows bidirectionally using LWW and deserializes legacy snapshot without homeRows`() {
        val oldJson = """{"version":1,"updatedAt":1700000000000}"""
        val legacy = Json { ignoreUnknownKeys = true }.decodeFromString(SyncSnapshot.serializer(), oldJson)
        assertNull(legacy.homeRows)

        val tv = SyncSnapshot(
            updatedAt = now - 5_000,
            homeRows = HomeRowsConfig(
                order = listOf(HomeRowsConfig.ROW_CONTINUE_MOVIES, HomeRowsConfig.ROW_POPULAR),
                hidden = setOf(HomeRowsConfig.ROW_SOON),
                updatedAt = now - 5_000,
            ),
        )
        val phone = SyncSnapshot(
            updatedAt = now - 1_000,
            homeRows = HomeRowsConfig(
                order = listOf(HomeRowsConfig.ROW_UP_NEXT, HomeRowsConfig.ROW_CONTINUE_MOVIES),
                hidden = setOf(HomeRowsConfig.ROW_TRENDING),
                updatedAt = now - 1_000,
            ),
        )

        val outcome = SyncMerge.merge(tv, phone, now)
        assertEquals(phone.homeRows?.order, outcome.merged.homeRows?.order)
        assertEquals(phone.homeRows?.hidden, outcome.merged.homeRows?.hidden)
        assertTrue(outcome.localNeedsUpdate)

        // When one side is null (legacy remote), non-null homeRows is preserved and pushed.
        val legacyMerge = SyncMerge.merge(phone, legacy, now)
        assertEquals(phone.homeRows?.order, legacyMerge.merged.homeRows?.order)
        assertTrue(legacyMerge.remoteNeedsUpload)
        assertFalse(legacyMerge.localNeedsUpdate)
    }
}
