package ro.ak.vodunify.playback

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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.android.OmdbAnswer
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.imdb.TitleImdbRatings
import ro.ak.vodunify.core.playback.InstalledApp
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.playback.PosterBadgeRequest
import ro.ak.vodunify.core.playback.PosterBadgeSettings
import ro.ak.vodunify.core.playback.PosterBadges
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.normalizeAvailabilityKey
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createTempDirectory

class PosterBadgesHydrationTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val tempDir: File = createTempDirectory("poster-badges-hydration-test").toFile()

    private class FakeTmdbCacheDao : TmdbCacheDao {
        private val store = ConcurrentHashMap<String, TmdbCacheEntity>()
        override suspend fun get(key: String) = store[key]
        override suspend fun put(entry: TmdbCacheEntity) { store[entry.key] = entry }
        override suspend fun window(first: String, last: String) = emptyList<TmdbCacheEntity>()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { store[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = store.clear()
    }

    private class FakeMediaDao(
        private val imdbByKey: Map<String, String?> = emptyMap(),
    ) : MediaDao {
        val imdbLookups = Collections.synchronizedList(mutableListOf<String>())
        override suspend fun upsert(items: List<MediaEntity>) = Unit
        override suspend fun get(key: String): MediaEntity? = null
        override suspend fun imdbId(key: String): String? {
            imdbLookups += key
            return imdbByKey[key]
        }
        override fun count(): Flow<Int> = flowOf(0)
    }

    private class FakeAvailabilityDao(
        private val recentRows: List<AvailabilityEntity> = emptyList(),
    ) : AvailabilityDao {
        var recentCallCount = 0
        override suspend fun upsert(items: List<AvailabilityEntity>) = Unit
        override suspend fun forMedia(mediaKey: String): List<AvailabilityEntity> = emptyList()
        override suspend fun recent(limit: Int): List<AvailabilityEntity> {
            recentCallCount++
            return recentRows.take(limit)
        }
    }

    private fun newTmdbClient(): TmdbClient {
        val http = OkHttpClient()
        return TmdbClient(http, json, FakeTmdbCacheDao()).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
    }

    private fun newCatalog(
        tmdb: TmdbClient = newTmdbClient(),
        mediaDao: MediaDao = FakeMediaDao(),
        availabilityDao: AvailabilityDao = FakeAvailabilityDao(),
    ): CatalogRepository = CatalogRepository(
        tmdb,
        mediaDao,
        availabilityDao,
        VoyoCatalogSource(OkHttpClient(), FakeTmdbCacheDao(), json),
    )

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun normalizeAvailabilityKeyValidatesPrefixesAndNumericIds() {
        assertEquals("movie:603", normalizeAvailabilityKey("movie:tmdb:603"))
        assertEquals("tv:1399", normalizeAvailabilityKey("tv:tmdb:1399"))
        assertNull(normalizeAvailabilityKey("movie:603"))
        assertNull(normalizeAvailabilityKey("person:tmdb:10"))
        assertNull(normalizeAvailabilityKey("movie:tmdb:"))
        assertNull(normalizeAvailabilityKey("movie:tmdb:abc"))
        assertNull(normalizeAvailabilityKey("tv:tmdb:-5"))
    }

    @Test
    fun warmAvailabilityNormalizesKeysDecodesProvidersAndIgnoresMalformedEntries() = runTest {
        val now = System.currentTimeMillis()
        val availabilityDao = FakeAvailabilityDao(
            listOf(
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:603",
                    market = "RO",
                    link = "https://www.themoviedb.org/movie/603/watch?locale=RO",
                    flatrate = "8:Netflix|bad_token|:MissingId|99:|337:Disney Plus",
                    free = "73:Tubi",
                    rent = "",
                    buy = "",
                    updatedAt = now - 10_000L,
                ),
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:603",
                    market = "US",
                    link = null,
                    flatrate = "1899:Max",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now - 2_000L,
                ),
                AvailabilityEntity(
                    mediaKey = "tv:tmdb:1399",
                    market = "RO",
                    link = null,
                    flatrate = "1899:Max",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now - 5_000L,
                ),
                AvailabilityEntity(
                    mediaKey = "malformed:tmdb:123",
                    market = "RO",
                    link = null,
                    flatrate = "8:Netflix",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now,
                ),
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:not_a_number",
                    market = "RO",
                    link = null,
                    flatrate = "8:Netflix",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now,
                ),
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:777",
                    market = "XX", // piață necunoscută -> ignorată
                    link = null,
                    flatrate = "8:Netflix",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now,
                ),
            ),
        )
        val badges = PosterBadges(
            catalog = newCatalog(availabilityDao = availabilityDao),
            availabilityDao = availabilityDao,
            profileAppsProvider = { emptyMap() },
            launchableAppsProvider = { emptyList() },
            profileVersionProvider = { 0 },
        )

        badges.warmAvailability()

        val movieAvail = badges.peekCachedAvailability(TitleKind.MOVIE, 603L)
        assertNotNull(movieAvail)
        assertEquals(listOf(Market.RO, Market.US), movieAvail!!.map { it.market })
        assertEquals(listOf(8 to "Netflix", 337 to "Disney Plus"), movieAvail[0].flatrate.map { it.id to it.name })
        assertEquals(listOf(73 to "Tubi"), movieAvail[0].free.map { it.id to it.name })
        assertEquals(listOf(1899 to "Max"), movieAvail[1].flatrate.map { it.id to it.name })

        val tvAvail = badges.peekCachedAvailability(TitleKind.TV, 1399L)
        assertNotNull(tvAvail)
        assertEquals(listOf(Market.RO), tvAvail!!.map { it.market })
        assertEquals(listOf(1899 to "Max"), tvAvail[0].flatrate.map { it.id to it.name })

        assertNull(badges.peekCachedAvailability(TitleKind.MOVIE, 777L))
    }

    @Test
    fun warmAvailabilityIsIdempotentAndDoesNotOverwriteFreshCacheEntry() = runTest {
        val now = System.currentTimeMillis()
        val requests = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                requests += path
                return if (path.endsWith("/movie/603/watch/providers")) {
                    MockResponse().setBody(
                        """{"id":603,"results":{"RO":{"flatrate":[{"provider_id":337,"provider_name":"Disney Plus","display_priority":1}]}}}""",
                    )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }

        val availabilityDao = FakeAvailabilityDao(
            listOf(
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:603",
                    market = "RO",
                    link = null,
                    flatrate = "8:Netflix",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now,
                ),
            ),
        )
        val badges = PosterBadges(
            catalog = newCatalog(availabilityDao = availabilityDao),
            availabilityDao = availabilityDao,
            profileAppsProvider = {
                mapOf(
                    TargetApp.NETFLIX to InstalledApp(TargetApp.NETFLIX, "com.netflix.ninja", "Netflix"),
                    TargetApp.DISNEY_PLUS to InstalledApp(TargetApp.DISNEY_PLUS, "com.disney.disneyplus", "Disney+"),
                )
            },
            launchableAppsProvider = { emptyList() },
            profileVersionProvider = { 0 },
        )

        // Populează cache-ul cu Disney+ din rețea înainte de warmAvailability().
        val initial = badges.badges(
            PosterBadgeRequest(TitleKind.MOVIE, 603L, PosterStage.UNWATCHED, activity = null),
            PlaybackSettings(),
            PosterBadgeSettings(),
        )
        assertEquals(listOf("disney"), initial.map { it.serviceId })

        // warmAvailability() nu suprascrie intrarea existentă din cache și este idempotent.
        badges.warmAvailability()
        badges.warmAvailability()
        assertEquals(1, availabilityDao.recentCallCount)

        val afterWarm = badges.peekCachedAvailability(TitleKind.MOVIE, 603L)
        assertNotNull(afterWarm)
        assertEquals(listOf(337), afterWarm!!.first { it.market == Market.RO }.flatrate.map { it.id })
        assertEquals(1, requests.size)
    }

    @Test
    fun warmInstalledHydratesAvailabilitySoPeekAndBadgesServeWithoutWatchProvidersRequest() = runTest {
        val now = System.currentTimeMillis()
        val requests = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.requestUrl?.encodedPath.orEmpty()
                return MockResponse().setResponseCode(500)
            }
        }

        val availabilityDao = FakeAvailabilityDao(
            listOf(
                AvailabilityEntity(
                    mediaKey = "movie:tmdb:603",
                    market = "RO",
                    link = null,
                    flatrate = "8:Netflix",
                    free = "",
                    rent = "",
                    buy = "",
                    updatedAt = now,
                ),
            ),
        )
        val badges = PosterBadges(
            catalog = newCatalog(availabilityDao = availabilityDao),
            availabilityDao = availabilityDao,
            profileAppsProvider = {
                mapOf(TargetApp.NETFLIX to InstalledApp(TargetApp.NETFLIX, "com.netflix.ninja", "Netflix"))
            },
            launchableAppsProvider = { listOf("com.netflix.ninja" to "Netflix") },
            profileVersionProvider = { 0 },
        )

        badges.warmInstalled()

        val request = PosterBadgeRequest(TitleKind.MOVIE, 603L, PosterStage.UNWATCHED, activity = null)
        val peeked = badges.peek(request, PlaybackSettings(), PosterBadgeSettings())
        assertNotNull(peeked)
        assertEquals(listOf("netflix"), peeked!!.map { it.serviceId })

        val resolved = badges.badges(request, PlaybackSettings(), PosterBadgeSettings())
        assertEquals(listOf("netflix"), resolved.map { it.serviceId })
        assertTrue("Nu trebuia să facă cereri /watch/providers când datele din Room sunt proaspete", requests.isEmpty())
    }

    @Test
    fun titleImdbRatingsChecksMediaDaoImdbIdWithMediaKeyBeforeTmdbExternalIds() = runTest {
        val tmdbRequests = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                tmdbRequests += path
                return when {
                    path.endsWith("/movie/999/external_ids") -> MockResponse().setBody("""{"imdb_id":"tt0999999"}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val mediaDao = FakeMediaDao(
            mapOf(
                "movie:tmdb:603" to "tt0133093",
                "tv:tmdb:1399" to "tt0944947",
                "movie:tmdb:999" to null,
            ),
        )
        val ratings = TitleImdbRatings(
            filesDir = tempDir,
            legacyPrefsProvider = { null },
            tmdb = newTmdbClient(),
            fetchImdbRating = { imdbId ->
                when (imdbId) {
                    "tt0133093" -> OmdbAnswer(8.7, answered = true)
                    "tt0944947" -> OmdbAnswer(9.2, answered = true)
                    "tt0999999" -> OmdbAnswer(7.4, answered = true)
                    else -> OmdbAnswer(null, answered = false)
                }
            },
            mediaDao = mediaDao,
        )

        assertEquals(8.7, ratings.rating(TitleKind.MOVIE, 603L) ?: 0.0, 0.001)
        assertEquals(9.2, ratings.rating(TitleKind.TV, 1399L) ?: 0.0, 0.001)
        assertEquals(listOf("movie:tmdb:603", "tv:tmdb:1399"), mediaDao.imdbLookups)
        assertTrue("Nu trebuia să ceară /external_ids când MediaDao are imdbId", tmdbRequests.isEmpty())

        // Fallback la TMDb /external_ids când MediaDao nu are imdbId.
        assertEquals(7.4, ratings.rating(TitleKind.MOVIE, 999L) ?: 0.0, 0.001)
        assertEquals(listOf("movie:tmdb:603", "tv:tmdb:1399", "movie:tmdb:999"), mediaDao.imdbLookups)
        assertEquals(1, tmdbRequests.size)
        assertTrue(tmdbRequests.single().endsWith("/movie/999/external_ids"))
    }
}
