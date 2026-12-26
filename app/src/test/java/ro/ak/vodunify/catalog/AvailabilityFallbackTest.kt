package ro.ak.vodunify.catalog

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TmdbMappers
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
import ro.ak.vodunify.core.tmdb.TmdbCompany
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AvailabilityFallbackTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private class MemoryCacheDao : TmdbCacheDao {
        val store = ConcurrentHashMap<String, TmdbCacheEntity>()
        override suspend fun get(key: String) = store[key]
        override suspend fun put(entry: TmdbCacheEntity) { store[entry.key] = entry }
        override suspend fun window(first: String, last: String) = emptyList<TmdbCacheEntity>()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { store[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = store.clear()
    }

    private class NoopMediaDao : MediaDao {
        override suspend fun upsert(items: List<MediaEntity>) = Unit
        override suspend fun get(key: String): MediaEntity? = null
        override suspend fun imdbId(key: String): String? = null
        override fun count(): Flow<Int> = flowOf(0)
    }

    private class NoopAvailabilityDao : AvailabilityDao {
        override suspend fun upsert(items: List<AvailabilityEntity>) = Unit
        override suspend fun forMedia(mediaKey: String): List<AvailabilityEntity> = emptyList()
        override suspend fun recent(limit: Int): List<AvailabilityEntity> = emptyList()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun emptyAvailability() = Market.entries.map {
        MarketAvailability(it, null, emptyList(), emptyList(), emptyList(), emptyList())
    }

    @Test
    fun networkFallbackMapsGlobalPlatformsToRoAndUsAndPeacockOnlyToUs() {
        val networks = listOf(
            TmdbCompany(49, "HBO", "/hbo.png"),
            TmdbCompany(3186, "Max", "/max.png"),
            TmdbCompany(213, "Netflix", null),
            TmdbCompany(2739, "Disney+", null),
            TmdbCompany(1024, "Prime Video", null),
            TmdbCompany(2552, "Apple TV+", null),
            TmdbCompany(3353, "Peacock", null),
        )
        val merged = TmdbMappers.withNetworkFallback(emptyAvailability(), networks)
        val ro = merged.first { it.market == Market.RO }.flatrate.map { it.name }
        val us = merged.first { it.market == Market.US }.flatrate.map { it.name }

        assertEquals(listOf("HBO Max", "Netflix", "Disney+", "Prime Video", "Apple TV"), ro)
        assertEquals(listOf("HBO Max", "Netflix", "Disney+", "Prime Video", "Apple TV", "Peacock"), us)
    }

    @Test
    fun networkFallbackDoesNotOverridePopulatedTmdbFlatrate() {
        val populatedRo = MarketAvailability(
            market = Market.RO,
            link = null,
            flatrate = listOf(ProviderInfo(1773, "SkyShowtime", null)),
            free = emptyList(),
            rent = emptyList(),
            buy = emptyList(),
        )
        val emptyUs = MarketAvailability(Market.US, null, emptyList(), emptyList(), emptyList(), emptyList())
        val merged = TmdbMappers.withNetworkFallback(listOf(populatedRo, emptyUs), listOf(TmdbCompany(49, "HBO")))

        assertEquals(listOf("SkyShowtime"), merged.first { it.market == Market.RO }.flatrate.map { it.name })
        assertEquals(listOf("HBO Max"), merged.first { it.market == Market.US }.flatrate.map { it.name })
    }

    @Test
    fun watchAvailabilityRefreshesEmptyProvidersAfter30MinAndFallsBackToCachedNetworks() = runTest {
        val cache = MemoryCacheDao()
        val providerCalls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path.endsWith("/tv/999/watch/providers") -> {
                        val n = providerCalls.incrementAndGet()
                        if (n == 1) MockResponse().setBody("""{"id":999,"results":{}}""")
                        else MockResponse().setBody(
                            """{"id":999,"results":{"RO":{"flatrate":[{"provider_id":1899,"provider_name":"Max","display_priority":1}]}}}""",
                        )
                    }
                    path.endsWith("/tv/999") -> MockResponse().setBody(
                        """{"id":999,"name":"Harry Potter","networks":[{"id":49,"name":"HBO","logo_path":"/hbo.png"}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val http = OkHttpClient()
        val tmdb = TmdbClient(http, json, cache).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val repo = CatalogRepository(tmdb, NoopMediaDao(), NoopAvailabilityDao(), VoyoCatalogSource(http, cache, json))

        // Cache-uim tv/999 cu rețeaua HBO
        val detailsKey = TmdbClient.cacheKey("tv/999", mapOf("language" to "ro-RO"))
        cache.put(
            TmdbCacheEntity(
                detailsKey,
                """{"id":999,"name":"Harry Potter","networks":[{"id":49,"name":"HBO","logo_path":"/hbo.png"}]}""",
                System.currentTimeMillis(),
            ),
        )

        val first = repo.watchAvailability(TitleKind.TV, 999L)
        assertEquals(listOf("HBO Max"), first.first { it.market == Market.RO }.flatrate.map { it.name })
        assertEquals(1, providerCalls.get())

        // Îmbătrânim doar intrarea goală de watch/providers cu 35 de minute (> 30 min TTL scurt, < 6h TTL normal)
        // și folosim un client nou (memCache rece, ca la repornirea aplicației) pentru a verifica TTL-ul din Room.
        val wpKey = TmdbClient.cacheKey("tv/999/watch/providers", emptyMap())
        val existingWp = cache.store.getValue(wpKey)
        cache.put(existingWp.copy(fetchedAt = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(35)))

        val tmdb2 = TmdbClient(http, json, cache).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val repo2 = CatalogRepository(tmdb2, NoopMediaDao(), NoopAvailabilityDao(), VoyoCatalogSource(http, cache, json))
        val second = repo2.watchAvailability(TitleKind.TV, 999L)
        assertEquals(2, providerCalls.get())
        assertEquals(listOf(1899), second.first { it.market == Market.RO }.flatrate.map { it.id })
    }

    @Test
    fun posterBadgesFiltersServicesByConfiguredMarket() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return if (path.endsWith("/movie/55/watch/providers")) {
                    MockResponse().setBody(
                        """{"id":55,"results":{"RO":{"flatrate":[{"provider_id":119,"provider_name":"Amazon Prime Video","display_priority":1}]}}}""",
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        val http = OkHttpClient()
        val cache = MemoryCacheDao()
        val tmdb = TmdbClient(http, json, cache).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val repo = CatalogRepository(tmdb, NoopMediaDao(), NoopAvailabilityDao(), VoyoCatalogSource(http, cache, json))
        val badges = PosterBadges(
            catalog = repo,
            availabilityDao = NoopAvailabilityDao(),
            profileAppsProvider = {
                mapOf(TargetApp.PRIME_VIDEO to InstalledApp(TargetApp.PRIME_VIDEO, "com.amazon.amazonvideo.livingroom", "Prime Video"))
            },
            launchableAppsProvider = { emptyList() },
            profileVersionProvider = { 0 },
        )

        val request = PosterBadgeRequest(TitleKind.MOVIE, 55L, PosterStage.UNWATCHED, activity = null)
        // Prime setat pe US -> nu trebuie să arate badge pentru RO
        val usOnly = badges.badges(request, PlaybackSettings(serviceMarkets = mapOf("prime" to Market.US)), PosterBadgeSettings())
        assertTrue(usOnly.isEmpty())

        // Prime setat pe RO -> arată badge-ul Prime Video (RO)
        val ro = badges.badges(request, PlaybackSettings(serviceMarkets = mapOf("prime" to Market.RO)), PosterBadgeSettings())
        assertEquals(listOf("prime"), ro.map { it.serviceId })
    }
}
