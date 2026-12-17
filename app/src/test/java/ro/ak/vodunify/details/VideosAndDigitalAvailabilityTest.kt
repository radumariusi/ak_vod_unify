package ro.ak.vodunify.details

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleVideo
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.ui.details.DigitalProvider
import ro.ak.vodunify.ui.details.extractDigitalProviders
import java.util.concurrent.ConcurrentHashMap

class VideosAndDigitalAvailabilityTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private class FakeTmdbCacheDao : TmdbCacheDao {
        private val store = ConcurrentHashMap<String, TmdbCacheEntity>()
        override suspend fun get(key: String) = store[key]
        override suspend fun put(entry: TmdbCacheEntity) { store[entry.key] = entry }
        override suspend fun window(first: String, last: String) = emptyList<TmdbCacheEntity>()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { store[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = store.clear()
    }

    private val mediaDao = object : MediaDao {
        override suspend fun upsert(items: List<MediaEntity>) = Unit
        override suspend fun get(key: String): MediaEntity? = null
        override suspend fun imdbId(key: String): String? = null
        override fun count(): Flow<Int> = flowOf(0)
    }

    private val availabilityDao = object : AvailabilityDao {
        override suspend fun upsert(items: List<AvailabilityEntity>) = Unit
        override suspend fun forMedia(mediaKey: String): List<AvailabilityEntity> = emptyList()
        override suspend fun recent(limit: Int): List<AvailabilityEntity> = emptyList()
    }

    private fun newRepo(): CatalogRepository {
        val http = OkHttpClient()
        val cache = FakeTmdbCacheDao()
        val tmdb = TmdbClient(http, json, cache).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        return CatalogRepository(tmdb, mediaDao, availabilityDao, VoyoCatalogSource(http, cache, json))
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `filters YouTube videos sorts official trailers first and deduplicates keys`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setBody(
                """
                {
                  "id": 100,
                  "title": "Video Test",
                  "videos": {
                    "results": [
                      {"key": "vimeo1", "site": "Vimeo", "type": "Trailer", "official": true, "name": "Ignore Vimeo"},
                      {"key": "bloop1", "site": "YouTube", "type": "Bloopers", "official": true, "name": "Ignore Bloopers"},
                      {"key": "bts1", "site": "YouTube", "type": "Behind the Scenes", "official": true, "name": ""},
                      {"key": "clip1", "site": "YouTube", "type": "Clip", "official": false, "name": "Action Clip"},
                      {"key": "teaser1", "site": "YouTube", "type": "Teaser", "official": true, "name": "Official Teaser"},
                      {"key": "tr_unoff", "site": "YouTube", "type": "Trailer", "official": false, "name": "Fan Trailer"},
                      {"key": "tr_off", "site": "YouTube", "type": "Trailer", "official": true, "name": "Official Trailer"},
                      {"key": "tr_off", "site": "YouTube", "type": "Trailer", "official": false, "name": "Duplicate Key"}
                    ]
                  }
                }
                """.trimIndent(),
            )
        }

        val details = newRepo().detailsFast(TitleKind.MOVIE, 100L, CatalogSettings())
        assertEquals("tr_off", details.trailerYoutubeKey)
        assertEquals(
            listOf(
                TitleVideo("tr_off", "Official Trailer", "Trailer", official = true),
                TitleVideo("tr_unoff", "Fan Trailer", "Trailer", official = false),
                TitleVideo("teaser1", "Official Teaser", "Teaser", official = true),
                TitleVideo("clip1", "Action Clip", "Clip", official = false),
                TitleVideo("bts1", "În culise", "Behind the Scenes", official = true),
            ),
            details.videos,
        )
    }

    @Test
    fun `extractDigitalProviders orders RO before US deduplicates and caps at four`() {
        val apple = ProviderInfo(2, "Apple TV", null)
        val google = ProviderInfo(3, "Google Play Movies", null)
        val rakuten = ProviderInfo(35, "Rakuten TV", null)
        val amazon = ProviderInfo(10, "Amazon Video", null)
        val vudu = ProviderInfo(7, "Fandango At Home", null)

        val availability = listOf(
            MarketAvailability(
                market = Market.US,
                link = null,
                flatrate = emptyList(),
                free = emptyList(),
                rent = listOf(apple, amazon),
                buy = listOf(vudu),
            ),
            MarketAvailability(
                market = Market.RO,
                link = null,
                flatrate = emptyList(),
                free = emptyList(),
                rent = listOf(apple, google),
                buy = listOf(google, rakuten),
            ),
        )

        assertEquals(
            listOf(
                DigitalProvider(apple, Market.RO),
                DigitalProvider(google, Market.RO),
                DigitalProvider(rakuten, Market.RO),
                DigitalProvider(vudu, Market.US),
            ),
            extractDigitalProviders(availability, limit = 4),
        )
    }

    @Test
    fun `extractDigitalProviders respects configured playbackSettings markets for streaming services`() {
        val apple = ProviderInfo(2, "Apple TV", null)
        val google = ProviderInfo(3, "Google Play Movies", null)
        val rakuten = ProviderInfo(35, "Rakuten TV", null)
        val amazon = ProviderInfo(10, "Amazon Video", null)
        val vudu = ProviderInfo(7, "Fandango At Home", null)

        val availability = listOf(
            MarketAvailability(
                market = Market.US,
                link = null,
                flatrate = emptyList(),
                free = emptyList(),
                rent = listOf(apple, amazon),
                buy = listOf(vudu),
            ),
            MarketAvailability(
                market = Market.RO,
                link = null,
                flatrate = emptyList(),
                free = emptyList(),
                rent = listOf(apple, google),
                buy = listOf(google, rakuten),
            ),
        )

        val usPrimeSettings = PlaybackSettings(serviceMarkets = mapOf(ro.ak.vodunify.core.playback.StreamingService.PRIME_VIDEO.id to Market.US))
        assertEquals(
            listOf(
                DigitalProvider(apple, Market.RO),
                DigitalProvider(google, Market.RO),
                DigitalProvider(rakuten, Market.RO),
                DigitalProvider(amazon, Market.US),
            ),
            extractDigitalProviders(availability, playbackSettings = usPrimeSettings, limit = 4),
        )

        val usAppleSettings = PlaybackSettings(serviceMarkets = mapOf(ro.ak.vodunify.core.playback.StreamingService.APPLE_TV.id to Market.US))
        assertEquals(
            listOf(
                DigitalProvider(google, Market.RO),
                DigitalProvider(rakuten, Market.RO),
                DigitalProvider(apple, Market.US),
                DigitalProvider(vudu, Market.US),
            ),
            extractDigitalProviders(availability, playbackSettings = usAppleSettings, limit = 4),
        )
    }

    @Test
    fun `extractDigitalProviders handles edge cases empty list zero limit unknown services and duplicates`() {
        // 1. Empty availability returns empty list
        assertEquals(emptyList<DigitalProvider>(), extractDigitalProviders(emptyList()))

        // 2. Limit <= 0 returns empty list
        val apple = ProviderInfo(2, "Apple TV", null)
        val singleAvail = listOf(
            MarketAvailability(Market.RO, null, emptyList(), emptyList(), listOf(apple), emptyList()),
        )
        assertEquals(emptyList<DigitalProvider>(), extractDigitalProviders(singleAvail, limit = 0))
        assertEquals(emptyList<DigitalProvider>(), extractDigitalProviders(singleAvail, limit = -1))

        // 3. Duplicate providers within rent + buy of same market deduplicated
        val duplicateAvail = listOf(
            MarketAvailability(
                market = Market.RO,
                link = null,
                flatrate = emptyList(),
                free = emptyList(),
                rent = listOf(apple, apple),
                buy = listOf(apple),
            ),
        )
        val deduplicated = extractDigitalProviders(duplicateAvail, limit = 4)
        assertEquals(1, deduplicated.size)
        assertEquals(DigitalProvider(apple, Market.RO), deduplicated.single())

        // 4. Unknown digital providers (not matching any StreamingService)
        val unknown1 = ProviderInfo(9991, "Cinepub", null)
        val unknown2 = ProviderInfo(9992, "Sweet.tv", null)
        val unknownAvail = listOf(
            MarketAvailability(Market.US, null, emptyList(), emptyList(), listOf(unknown1, unknown2), emptyList()),
            MarketAvailability(Market.RO, null, emptyList(), emptyList(), listOf(unknown1), emptyList()),
        )
        // RO takes precedence: unknown1 is picked in RO; unknown2 (only in US) is picked in US
        assertEquals(
            listOf(
                DigitalProvider(unknown1, Market.RO),
                DigitalProvider(unknown2, Market.US),
            ),
            extractDigitalProviders(unknownAvail, limit = 4),
        )

        // 5. Huge limit does not crash and returns all available
        val allProviders = extractDigitalProviders(unknownAvail, limit = 100)
        assertEquals(2, allProviders.size)
    }
}
