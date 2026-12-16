package ro.ak.vodunify

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.ui.focus.FocusRequester
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.model.ImdbRating
import ro.ak.vodunify.core.calendar.omdb.OmdbClient
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.playback.InstalledApp
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.playback.PosterBadgeRequest
import ro.ak.vodunify.core.playback.PosterBadgeSettings
import ro.ak.vodunify.core.playback.PosterBadges
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.ui.components.FixedFocusRowScope
import ro.ak.vodunify.ui.components.fixedFocusPendingShrinkPx
import ro.ak.vodunify.ui.components.resolveActiveUnderlay
import ro.ak.vodunify.ui.home.HomePopularityChart

class Etapa1ChallengerRegressionTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private class FakeLazyItem(
        override val index: Int,
        override val size: Int,
        override val offset: Int = 0,
        override val key: Any = index,
    ) : LazyListItemInfo

    private class FakeTmdbCacheDao : TmdbCacheDao {
        private val store = ConcurrentHashMap<String, TmdbCacheEntity>()
        override suspend fun get(key: String) = store[key]
        override suspend fun put(entry: TmdbCacheEntity) { store[entry.key] = entry }
        override suspend fun window(first: String, last: String) = emptyList<TmdbCacheEntity>()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { store[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = store.clear()
    }

    private class FakeMediaDao : MediaDao {
        override suspend fun upsert(items: List<MediaEntity>) = Unit
        override suspend fun get(key: String): MediaEntity? = null
        override suspend fun imdbId(key: String): String? = null
        override fun count(): Flow<Int> = flowOf(0)
    }

    private class ScriptedAvailabilityDao(
        private val loadRecent: suspend (Int) -> List<AvailabilityEntity>,
    ) : AvailabilityDao {
        val calls = AtomicInteger(0)
        override suspend fun upsert(items: List<AvailabilityEntity>) = Unit
        override suspend fun forMedia(mediaKey: String): List<AvailabilityEntity> = emptyList()
        override suspend fun recent(limit: Int): List<AvailabilityEntity> {
            calls.incrementAndGet()
            return loadRecent(limit)
        }
    }

    private fun newTmdbClient(): TmdbClient =
        TmdbClient(OkHttpClient(), json, FakeTmdbCacheDao()).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }

    private fun newCatalog(availabilityDao: AvailabilityDao): CatalogRepository =
        CatalogRepository(
            tmdb = newTmdbClient(),
            mediaDao = FakeMediaDao(),
            availabilityDao = availabilityDao,
            voyo = VoyoCatalogSource(OkHttpClient(), FakeTmdbCacheDao(), json),
        )

    @Test
    fun fixedFocusPendingShrinkPxHandlesOutOfWindowTargetIndices() {
        val unfocusedPx = 224f
        val visible = listOf(
            FakeLazyItem(index = 2, size = 350), // +126
            FakeLazyItem(index = 3, size = 596), // +372
            FakeLazyItem(index = 4, size = 224), // +0
        )

        // Țintă în stânga ferestrei vizibile (index 1): niciun vecin vizibil nu are index < 1 -> 0f
        assertEquals(0f, fixedFocusPendingShrinkPx(visible, targetIndex = 1, unfocusedWidthPx = unfocusedPx), 0.001f)

        // Țintă în dreapta ferestrei vizibile (index 7): toți vecinii vizibili au index < 7 -> sumă completă
        assertEquals(126f + 372f, fixedFocusPendingShrinkPx(visible, targetIndex = 7, unfocusedWidthPx = unfocusedPx), 0.001f)
    }

    @Test
    fun fixedFocusRowScopePrunesAllModifiersWhenCountDropsToZeroAndPreservesCaching() {
        val scope = FixedFocusRowScope(
            requesterLookup = { FocusRequester() },
            onItemFocused = {},
        )
        val first0 = scope.itemModifier(0)
        val first1 = scope.itemModifier(1)
        assertSame(first0, scope.itemModifier(0))

        scope.pruneItemModifiers(0)
        val afterClear0 = scope.itemModifier(0)
        val afterClear1 = scope.itemModifier(1)
        assertTrue(first0 !== afterClear0)
        assertTrue(first1 !== afterClear1)
    }

    @Test
    fun resolveActiveUnderlayCoversSuccessLandscapeFallbackAndNullUrlTransitions() {
        val prev = "https://image.tmdb.org/t/p/w500/prev.jpg"
        val current = "https://image.tmdb.org/t/p/w500/current.jpg"

        // În portrait, după confirmarea imaginii curente (currentSuccess = true), underlay-ul trebuie demontat.
        assertNull(
            resolveActiveUnderlay(
                isTargetLandscape = false,
                currentSuccess = true,
                lastSuccessModel = prev,
                underlayUrl = prev,
                currentUrl = current,
            ),
        )

        // Tranziție portrait -> landscape când titlul nu are backdrop (url == posterUrl): underlay suprimat.
        assertNull(
            resolveActiveUnderlay(
                isTargetLandscape = true,
                currentSuccess = false,
                lastSuccessModel = prev,
                underlayUrl = prev,
                currentUrl = prev,
            ),
        )

        // Dacă currentUrl este null și există underlayUrl diferit în portrait loading, nu aruncă excepție.
        assertEquals(
            prev,
            resolveActiveUnderlay(
                isTargetLandscape = false,
                currentSuccess = false,
                lastSuccessModel = null,
                underlayUrl = prev,
                currentUrl = null,
            ),
        )
    }

    @Test
    fun omdbCancellingAllRatingWaitersAllowsSubsequentRequestToSucceed() = runBlocking {
        val calls = AtomicInteger(0)
        val req1Arrived = CountDownLatch(1)
        val releaseReq1 = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (calls.incrementAndGet() == 1) {
                    req1Arrived.countDown()
                    releaseReq1.await(5, TimeUnit.SECONDS)
                    MockResponse().setBody("""{"Response":"True","imdbRating":"8.2","imdbVotes":"100"}""")
                } else {
                    MockResponse().setBody("""{"Response":"True","imdbRating":"8.3","imdbVotes":"200"}""")
                }
            }
        }
        val client = OmdbClient(OkHttpClient(), baseUrl = server.url("/").toString())

        try {
            val w1 = async(Dispatchers.Default) { client.rating("tt50", "key") }
            assertTrue(req1Arrived.await(5, TimeUnit.SECONDS))
            val w2 = async(Dispatchers.Default) { client.rating("tt50", "key") }
            Thread.sleep(40)
            assertEquals(1, server.requestCount)
            w1.cancelAndJoin()
            w2.cancelAndJoin()
            releaseReq1.countDown()

            val fresh = client.rating("tt50", "key")
            assertEquals(ImdbRating(8.3, 200), fresh)
            assertEquals(2, server.requestCount)
        } finally {
            releaseReq1.countDown()
        }
    }

    @Test
    fun omdbCancellingOneSeasonWaiterPreservesSiblingAndAllCancelledAllowsRetry() = runBlocking {
        val calls = AtomicInteger(0)
        val s1Arrived = CountDownLatch(1)
        val releaseS1 = CountDownLatch(1)
        val s2Arrived = CountDownLatch(1)
        val releaseS2 = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (calls.incrementAndGet()) {
                    1 -> {
                        s1Arrived.countDown()
                        releaseS1.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody("""{"Response":"True","Episodes":[{"Episode":"1","imdbRating":"7.8"}]}""")
                    }
                    2 -> {
                        s2Arrived.countDown()
                        releaseS2.await(5, TimeUnit.SECONDS)
                        MockResponse().setBody("""{"Response":"True","Episodes":[{"Episode":"1","imdbRating":"8.4"}]}""")
                    }
                    else -> {
                        MockResponse().setBody("""{"Response":"True","Episodes":[{"Episode":"1","imdbRating":"8.6"}]}""")
                    }
                }
            }
        }
        val client = OmdbClient(OkHttpClient(), baseUrl = server.url("/").toString())

        try {
            val s1 = async(Dispatchers.Default) { client.seasonRatings("tt60", 1, "key") }
            assertTrue(s1Arrived.await(5, TimeUnit.SECONDS))
            val s2 = async(Dispatchers.Default) { client.seasonRatings("tt60", 1, "key") }
            Thread.sleep(40)
            assertEquals(1, server.requestCount)
            s1.cancelAndJoin()
            releaseS1.countDown()
            assertEquals(mapOf(1 to 7.8), s2.await())
            assertEquals(1, server.requestCount)

            // Acum anulăm toți așteptătorii pentru sezonul 2, apoi verificăm că următoarea cerere reușește.
            val a = async(Dispatchers.Default) { client.seasonRatings("tt60", 2, "key") }
            assertTrue(s2Arrived.await(5, TimeUnit.SECONDS))
            val b = async(Dispatchers.Default) { client.seasonRatings("tt60", 2, "key") }
            Thread.sleep(40)
            assertEquals(2, server.requestCount)
            a.cancelAndJoin()
            b.cancelAndJoin()
            releaseS2.countDown()

            assertEquals(mapOf(1 to 8.6), client.seasonRatings("tt60", 2, "key"))
            assertEquals(3, server.requestCount)
        } finally {
            releaseS1.countDown()
            releaseS2.countDown()
        }
    }

    @Test
    fun omdbKeyBlockedInFlightPropagatesToCoalescedWaitersAndStopsFurtherCalls() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBodyDelay(80, TimeUnit.MILLISECONDS),
        )
        val client = OmdbClient(OkHttpClient(), baseUrl = server.url("/").toString())

        val results = (1..4).map {
            async { client.rating("tt70", "bad_key") }
        }.awaitAll()

        assertEquals(List(4) { null }, results)
        assertNull(client.rating("tt71", "bad_key"))
        assertEquals(emptyMap<Int, Double>(), client.seasonRatings("tt71", 1, "bad_key"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun warmAvailabilityParsesColonInProviderNameAndRetriesAfterTransientDaoError() = runTest {
        val now = System.currentTimeMillis()
        val attempts = AtomicInteger(0)
        val dao = ScriptedAvailabilityDao {
            if (attempts.incrementAndGet() == 1) {
                throw IllegalStateException("transient room error")
            }
            listOf(
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:808",
                    market = "RO",
                    link = null,
                    flatrate = "8:Netflix:HD|9:",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now,
                ),
            )
        }
        val badges = PosterBadges(
            catalog = newCatalog(dao),
            availabilityDao = dao,
            profileAppsProvider = { emptyMap() },
            launchableAppsProvider = { emptyList() },
            profileVersionProvider = { 0 },
        )

        // Primul apel eșuează, deci availabilityWarmed trebuie să rămână false pentru retry.
        badges.warmAvailability()
        assertNull(badges.peekCachedAvailability(TitleKind.MOVIE, 808L))

        badges.warmAvailability()
        val hydrated = badges.peekCachedAvailability(TitleKind.MOVIE, 808L)
        assertNotNull(hydrated)
        assertEquals(listOf(8 to "Netflix:HD"), hydrated!!.single { it.market == Market.RO }.flatrate.map { it.id to it.name })
        assertEquals(2, dao.calls.get())
    }

    @Test
    fun warmAvailabilityStaleEntryServesPeekAndRefreshesViaNetworkConcurrently() = runTest {
        val staleAt = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(30)
        val requests = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                requests += path
                return if (path.endsWith("/movie/603/watch/providers")) {
                    MockResponse()
                        .setBodyDelay(50, TimeUnit.MILLISECONDS)
                        .setBody("""{"id":603,"results":{"RO":{"flatrate":[{"provider_id":337,"provider_name":"Disney Plus","display_priority":1}]}}}""")
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }

        val dao = ScriptedAvailabilityDao {
            listOf(
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:603",
                    market = "RO",
                    link = null,
                    flatrate = "8:Netflix",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = staleAt,
                ),
            )
        }
        val badges = PosterBadges(
            catalog = newCatalog(dao),
            availabilityDao = dao,
            profileAppsProvider = {
                mapOf(
                    TargetApp.NETFLIX to InstalledApp(TargetApp.NETFLIX, "com.netflix.ninja", "Netflix"),
                    TargetApp.DISNEY_PLUS to InstalledApp(TargetApp.DISNEY_PLUS, "com.disney.disneyplus", "Disney+"),
                )
            },
            launchableAppsProvider = { listOf("com.netflix.ninja" to "Netflix") },
            profileVersionProvider = { 0 },
        )

        // Pre-hidratare cu intrare veche (> 15 min) + instalate încărcate.
        badges.warmInstalled()

        val request = PosterBadgeRequest(TitleKind.MOVIE, 603L, PosterStage.UNWATCHED, activity = null)
        // peek() servește instant din intrarea hidratată.
        assertEquals(listOf("netflix"), badges.peek(request, PlaybackSettings(), PosterBadgeSettings())?.map { it.serviceId })

        // Apoi badges() detectează TTL-ul expirat (30 min > 15 min) și reîmprospătează concurent cu un al doilea warmAvailability().
        val warmJob = async { badges.warmAvailability() }
        val badgeJob = async { badges.badges(request, PlaybackSettings(), PosterBadgeSettings()) }
        warmJob.await()
        val resolved = badgeJob.await()

        assertEquals(listOf("disney"), resolved.map { it.serviceId })
        assertEquals(1, requests.size)
        val cached = badges.peekCachedAvailability(TitleKind.MOVIE, 603L)
        assertEquals(listOf(337), cached!!.first { it.market == Market.RO }.flatrate.map { it.id })
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun homePopularityChartWithPrivateCompanionDecodesFromStream() {
        val raw = """{"week":"2026-12-14","titles":{"movie:test film":{"RO":2,"GB":5}}}"""
        val chart = json.decodeFromStream<HomePopularityChart>(ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)))
        assertEquals("2026-12-14", chart.week)
        assertEquals(mapOf("RO" to 2, "GB" to 5), chart.titles["movie:test film"])
    }
}
