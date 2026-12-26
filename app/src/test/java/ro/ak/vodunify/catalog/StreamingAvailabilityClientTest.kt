package ro.ak.vodunify.catalog

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.StreamingAvailabilityClient
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.mergeMarketAvailability
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.prefs.Market
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class StreamingAvailabilityClientTest {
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

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun parsesStreamingOptionsIgnoresAddonAndCachesFor24Hours() = runTest {
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.incrementAndGet()
                val path = request.requestUrl?.encodedPath.orEmpty()
                return if (path.endsWith("/shows/tv/123")) {
                    MockResponse().setBody(
                        """
                        {
                          "streamingOptions": {
                            "ro": [
                              {"service": {"id": "hbo", "name": "Max"}, "type": "subscription", "link": "https://play.max.com/show/hp"},
                              {"service": {"id": "skyshowtime", "name": "SkyShowtime"}, "type": "subscription", "link": "https://www.skyshowtime.com/watch/x"},
                              {"service": {"id": "prime", "name": "Prime Video"}, "type": "addon", "link": "https://prime.example/addon"},
                              {"service": {"id": "apple", "name": "Apple TV"}, "type": "rent", "link": "https://tv.apple.com/ro/show/x"}
                            ],
                            "us": [
                              {"service": {"id": "peacock", "name": "Peacock"}, "type": "free", "link": "https://www.peacocktv.com/watch/x"},
                              {"service": {"id": "netflix", "name": "Netflix"}, "type": "subscription", "link": "https://www.netflix.com/title/123"}
                            ]
                          }
                        }
                        """.trimIndent(),
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }
        val cache = MemoryCacheDao()
        var clock = 1_000_000L
        val client = StreamingAvailabilityClient(OkHttpClient(), cache, json).apply {
            overrideBaseUrl(server.url("/").toString())
            nowMs = { clock }
        }

        val first = client.fetch(TitleKind.TV, 123L, "rapid-key")
        assertNotNull(first)
        assertEquals(1, calls.get())
        val ro = first!!.first { it.market == Market.RO }
        val us = first.first { it.market == Market.US }
        assertEquals(listOf("HBO Max", "SkyShowtime"), ro.flatrate.map { it.name })
        assertEquals("https://play.max.com/show/hp", ro.flatrate.first().directUrl)
        assertEquals(listOf("Apple TV"), ro.rent.map { it.name })
        assertEquals(listOf("Peacock"), us.free.map { it.name })
        assertEquals(listOf("Netflix"), us.flatrate.map { it.name })

        // Al doilea apel în interiorul TTL-ului de 24h vine din cache (0 cereri HTTP noi)
        clock += TimeUnit.HOURS.toMillis(12)
        val second = client.fetch(TitleKind.TV, 123L, "rapid-key")
        assertEquals(1, calls.get())
        assertEquals(listOf("HBO Max", "SkyShowtime"), second!!.first { it.market == Market.RO }.flatrate.map { it.name })
    }

    @Test
    fun caches404AsEmptyAndAppliesCooldownOn429() = runTest {
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.incrementAndGet()
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path.endsWith("/shows/movie/404") -> MockResponse().setResponseCode(404)
                    path.endsWith("/shows/movie/429") -> MockResponse().setResponseCode(429)
                    else -> MockResponse().setResponseCode(200).setBody("""{"streamingOptions":{}}""")
                }
            }
        }
        val cache = MemoryCacheDao()
        var clock = 1_000_000L
        val client = StreamingAvailabilityClient(OkHttpClient(), cache, json).apply {
            overrideBaseUrl(server.url("/").toString())
            nowMs = { clock }
        }

        // 404 se cache-uiește ca EMPTY timp de 6h
        assertNull(client.fetch(TitleKind.MOVIE, 404L, "k"))
        assertNull(client.fetch(TitleKind.MOVIE, 404L, "k"))
        assertEquals(1, calls.get())

        // 429 activează cooldown de 15 minute pentru toate apelurile
        assertNull(client.fetch(TitleKind.MOVIE, 429L, "k"))
        assertEquals(2, calls.get())
        assertNull(client.fetch(TitleKind.MOVIE, 200L, "k"))
        assertEquals(2, calls.get())

        // După 16 min, cooldown-ul expiră
        clock += TimeUnit.MINUTES.toMillis(16)
        assertNotNull(client.fetch(TitleKind.MOVIE, 200L, "k"))
        assertEquals(3, calls.get())
    }

    @Test
    fun mergeMarketAvailabilityEnrichesDirectUrlAndAppendsNewProvidersWithoutDuplicates() {
        val primary = listOf(
            MarketAvailability(
                market = Market.RO,
                link = "https://tmdb.example/ro",
                flatrate = listOf(ProviderInfo(1899, "Max", "/max.png", directUrl = null)),
                free = emptyList(),
                rent = emptyList(),
                buy = emptyList(),
            ),
        )
        val supplemental = listOf(
            MarketAvailability(
                market = Market.RO,
                link = null,
                flatrate = listOf(
                    ProviderInfo(384, "HBO Max", null, directUrl = "https://play.max.com/show/1"),
                    ProviderInfo(1773, "SkyShowtime", null, directUrl = "https://skyshowtime.com/1"),
                ),
                free = emptyList(),
                rent = emptyList(),
                buy = emptyList(),
            ),
        )
        val merged = mergeMarketAvailability(primary, supplemental)
        val ro = merged.single()
        assertEquals("https://tmdb.example/ro", ro.link)
        assertEquals(2, ro.flatrate.size)
        assertEquals("https://play.max.com/show/1", ro.flatrate[0].directUrl)
        assertEquals("SkyShowtime", ro.flatrate[1].name)
    }
}
