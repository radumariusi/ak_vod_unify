package ro.ak.vodunify.ui.components

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleVideo
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.playback.PlaybackRequest
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tracking.TitleTrackState
import java.io.IOException

class TitleMenuTest {

    private val movie = CatalogItem(
        id = 603L,
        kind = TitleKind.MOVIE,
        title = "The Matrix",
        year = 1999,
        overview = "Sci-fi classic",
        posterUrl = null,
        backdropUrl = null,
        rating = 8.7,
    )

    private val show = CatalogItem(
        id = 1399L,
        kind = TitleKind.TV,
        title = "Game of Thrones",
        year = 2011,
        overview = "Drama",
        posterUrl = null,
        backdropUrl = null,
        rating = 8.4,
    )

    private fun sampleDetails(
        item: CatalogItem,
        videos: List<TitleVideo> = emptyList(),
        trailerKey: String? = null,
    ) = TitleDetails(
        item = item,
        originalTitle = null,
        tagline = null,
        genres = emptyList(),
        runtimeMinutes = 136,
        seasonCount = if (item.kind == TitleKind.TV) 8 else null,
        episodeCount = if (item.kind == TitleKind.TV) 73 else null,
        status = null,
        voteCount = 1000,
        cast = emptyList(),
        crew = emptyList(),
        studios = emptyList(),
        seasons = emptyList(),
        availability = listOf(
            MarketAvailability(
                market = Market.RO,
                link = null,
                flatrate = listOf(ProviderInfo(8, "Netflix", null)),
                free = emptyList(),
                rent = emptyList(),
                buy = emptyList(),
            ),
        ),
        recommendations = emptyList(),
        imdbId = "tt0133093",
        trailerYoutubeKey = trailerKey,
        nextEpisode = null,
        videos = videos,
    )

    private fun withController(
        titleState: (String) -> Flow<TitleTrackState?> = { flowOf(null) },
        setInWatchlist: suspend (MediaRef, Boolean) -> Unit = { _, _ -> },
        setWatched: suspend (MediaRef, Boolean) -> Unit = { _, _ -> },
        removeFromContinueWatching: suspend (String) -> Unit = {},
        markSeries: suspend (CatalogItem, Boolean) -> Int = { _, _ -> 0 },
        loadDetails: suspend (TitleKind, Long) -> TitleDetails = { _, _ -> error("unused") },
        block: suspend (TitleMenuController) -> Unit,
    ) = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val controller = TitleMenuController(
            scope = scope,
            titleState = titleState,
            setInWatchlist = setInWatchlist,
            setWatched = setWatched,
            removeFromContinueWatching = removeFromContinueWatching,
            markSeries = markSeries,
            loadDetails = loadDetails,
        )
        try {
            block(controller)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun markSeriesUnwatchedRequiresConfirmationBeforeMutating() {
        var markCalls = 0
        var lastWatchedFlag: Boolean? = null
        withController(
            markSeries = { _, watched ->
                markCalls++
                lastWatchedFlag = watched
                10
            },
        ) { controller ->
            controller.open(show)
            controller.requestMarkSeriesUnwatched()
            assertEquals(show, controller.confirmUnwatchSeries.value)
            assertEquals(0, markCalls)

            controller.cancelMarkSeriesUnwatched()
            assertNull(controller.confirmUnwatchSeries.value)
            assertEquals(show, controller.item.value)
            assertEquals(0, markCalls)

            controller.requestMarkSeriesUnwatched()
            controller.confirmMarkSeriesUnwatched()
            drain()
            assertNull(controller.confirmUnwatchSeries.value)
            assertNull(controller.item.value)
            assertEquals(1, markCalls)
            assertEquals(false, lastWatchedFlag)
            assertEquals("„Game of Thrones” marcat ca nevăzut", controller.message.value)
        }
    }

    @Test
    fun chooseWhereDismissesMenuBeforeOpeningWatchChooserAndShowsToastWhenOffline() {
        val gate = CompletableDeferred<TitleDetails>()
        var failMode = false
        withController(
            loadDetails = { _, _ ->
                if (failMode) throw IOException("offline")
                gate.await()
            },
        ) { controller ->
            controller.open(movie)
            controller.chooseWhere()
            // Menu must be dismissed immediately BEFORE details finish loading.
            assertNull(controller.item.value)
            assertNull(controller.watchRequest.value)

            gate.complete(sampleDetails(movie))
            drain()
            val target = controller.watchRequest.value!!
            assertFalse(target.direct)
            assertEquals(603L, target.request.tmdbId)
            assertEquals(1, target.availability.size)
            controller.consumeWatchRequest()
            assertNull(controller.watchRequest.value)

            // Offline failure shows Romanian toast and emits no watchRequest.
            failMode = true
            controller.open(movie)
            controller.chooseWhere()
            drain()
            assertNull(controller.watchRequest.value)
            assertTrue(controller.message.value!!.contains("Verifică conexiunea"))
        }
    }

    @Test
    fun playItemEmitsDirectEpisodeOrTitleWatchTarget() {
        withController(
            loadDetails = { kind, _ ->
                sampleDetails(if (kind == TitleKind.MOVIE) movie else show)
            },
        ) { controller ->
            controller.playItem(show, season = 2, episode = 5, episodeTitle = "The Ghost of Harrenhal")
            drain()
            val epTarget = controller.watchRequest.value!!
            assertTrue(epTarget.direct)
            assertEquals(PlaybackRequest.Type.EPISODE, epTarget.request.type)
            assertEquals(2, epTarget.request.season)
            assertEquals(5, epTarget.request.episode)
            assertEquals("The Ghost of Harrenhal", epTarget.request.episodeTitle)
        }
    }

    @Test
    fun openTrailerResolvesPrimaryVideoOrShowsRomanianFallbackToast() {
        var nextDetails = sampleDetails(
            movie,
            videos = listOf(TitleVideo("abc123", "Official Trailer", "Trailer", official = true)),
        )
        var shouldThrow = false
        withController(
            loadDetails = { _, _ ->
                if (shouldThrow) throw IOException("offline")
                nextDetails
            },
        ) { controller ->
            controller.open(movie)
            controller.openTrailer()
            assertNull(controller.item.value)
            drain()
            assertEquals("https://www.youtube.com/watch?v=abc123", controller.trailerUrl.value)
            controller.consumeTrailerUrl()

            // No videos available -> Romanian toast
            nextDetails = sampleDetails(movie, videos = emptyList(), trailerKey = null)
            controller.open(movie)
            controller.openTrailer()
            drain()
            assertNull(controller.trailerUrl.value)
            assertEquals("Nu există trailer disponibil.", controller.message.value)
            controller.consumeMessage()

            // Offline -> same clear Romanian toast
            shouldThrow = true
            controller.open(movie)
            controller.openTrailer()
            drain()
            assertNull(controller.trailerUrl.value)
            assertEquals("Nu există trailer disponibil.", controller.message.value)
        }
    }

    private suspend fun drain() {
        repeat(4) { yield() }
    }
}
