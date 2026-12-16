package ro.ak.vodunify.ui.search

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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleOrigin
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.ui.discover.DiscoverNavigator
import ro.ak.vodunify.ui.discover.DiscoverViewModel
import java.util.concurrent.ConcurrentHashMap

class SearchHistoryAndFiltersTest {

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

    @Before
    fun clearBefore() {
        UiPrefs.clearSearchHistory()
    }

    @After
    fun tearDown() {
        UiPrefs.clearSearchHistory()
        server.shutdown()
    }

    private fun movie(
        id: Long,
        title: String = "Titlu $id",
        rating: Double? = 7.5,
        voteCount: Int? = 200,
        year: Int? = 2024,
        genreIds: List<Int> = listOf(28),
    ) = CatalogItem(
        id = id,
        kind = TitleKind.MOVIE,
        title = title,
        year = year,
        overview = "",
        posterUrl = null,
        backdropUrl = null,
        rating = rating,
        genreIds = genreIds,
        origin = TitleOrigin(language = "en", countries = listOf("US")),
        voteCount = voteCount,
    )

    @Test
    fun searchHistoryTrimsDeduplicatesCaseInsensitivelyCapsAtTenAndClears() {
        UiPrefs.addSearchHistory("")
        UiPrefs.addSearchHistory(" ")
        UiPrefs.addSearchHistory("a")
        assertTrue(UiPrefs.searchHistory.value.isEmpty())

        for (i in 1..12) {
            UiPrefs.addSearchHistory("Query $i")
        }
        assertEquals(10, UiPrefs.searchHistory.value.size)
        assertEquals("Query 12", UiPrefs.searchHistory.value.first())
        assertEquals("Query 3", UiPrefs.searchHistory.value.last())

        // Case-insensitive deduplication moves trimmed entry to front
        UiPrefs.addSearchHistory("  query 5  ")
        assertEquals(10, UiPrefs.searchHistory.value.size)
        assertEquals("query 5", UiPrefs.searchHistory.value.first())
        assertEquals(1, UiPrefs.searchHistory.value.count { it.equals("Query 5", ignoreCase = true) })

        UiPrefs.clearSearchHistory()
        assertTrue(UiPrefs.searchHistory.value.isEmpty())
    }

    @Test
    fun matchesFiltersChecksMinVotesAndServiceAvailabilityFromDaoAndMemory() {
        val lowVotes = movie(1L, voteCount = 50)
        val noVotes = movie(2L, voteCount = null)
        val highVotes = movie(3L, voteCount = 1500)

        val minVotesFilter = DiscoverFilters(minVotes = 500)
        assertFalse(SearchFilterLogic.matchesFilters(lowVotes, minVotesFilter))
        assertFalse(SearchFilterLogic.matchesFilters(noVotes, minVotesFilter))
        assertTrue(SearchFilterLogic.matchesFilters(highVotes, minVotesFilter))

        val netflixRo = DiscoverService("Netflix", setOf(8, 175), Market.RO, owned = true, serviceId = "netflix")
        val daoEntities = listOf(
            AvailabilityEntity(
                mediaKey = highVotes.mediaKey,
                market = "RO",
                link = null,
                flatrate = "8:Netflix",
                free = "",
                rent = "",
                buy = "",
                updatedAt = 1_000L,
            ),
            AvailabilityEntity(
                mediaKey = lowVotes.mediaKey,
                market = "US",
                link = null,
                flatrate = "8:Netflix",
                free = "",
                rent = "",
                buy = "",
                updatedAt = 1_000L,
            ),
        )
        val decoded = SearchFilterLogic.decodeAvailability(daoEntities)
        val serviceFilter = DiscoverFilters(service = netflixRo)

        assertTrue(SearchFilterLogic.matchesFilters(highVotes, serviceFilter, availabilityByKey = decoded))
        // Available only in US, not RO
        assertFalse(SearchFilterLogic.matchesFilters(lowVotes, serviceFilter, availabilityByKey = decoded))
        // Not in availability map
        assertFalse(SearchFilterLogic.matchesFilters(noVotes, serviceFilter, availabilityByKey = decoded))

        // In-memory availability with free provider also matches
        val freeMap = mapOf(
            noVotes.mediaKey to listOf(
                MarketAvailability(
                    market = Market.RO,
                    link = null,
                    flatrate = emptyList(),
                    free = listOf(ProviderInfo(8, "Netflix", null)),
                    rent = emptyList(),
                    buy = emptyList(),
                ),
            ),
        )
        assertTrue(SearchFilterLogic.matchesFilters(noVotes, serviceFilter, availabilityByKey = freeMap))
    }

    @Test
    fun matchesFiltersHandlesVoyoRoAndRejectsNonRoMarket() {
        val voyoRo = DiscoverService("VOYO", StreamingService.VOYO.tmdbProviderIds, Market.RO, owned = true, serviceId = "voyo")
        val voyoUs = voyoRo.copy(market = Market.US)
        val m1 = movie(101L)
        val m2 = movie(102L)

        assertTrue(SearchFilterLogic.matchesFilters(m1, DiscoverFilters(service = voyoRo), voyoIds = setOf(101L)))
        assertFalse(SearchFilterLogic.matchesFilters(m2, DiscoverFilters(service = voyoRo), voyoIds = setOf(101L)))
        assertFalse(SearchFilterLogic.matchesFilters(m1, DiscoverFilters(service = voyoUs), voyoIds = setOf(101L)))
    }

    @Test
    fun applySortOrdersTopRatedNewestAndMostVoted() {
        val r1 = SearchResult.Title(movie(1L, rating = 7.0, year = 2020, voteCount = 100))
        val r2 = SearchResult.Title(movie(2L, rating = 9.0, year = 2018, voteCount = 5000))
        val r3 = SearchResult.Title(movie(3L, rating = 8.0, year = 2025, voteCount = 300))

        assertEquals(listOf(2L, 3L, 1L), SearchFilterLogic.applySort(listOf(r1, r2, r3), DiscoverSort.TOP_RATED).map { (it as SearchResult.Title).item.id })
        assertEquals(listOf(3L, 1L, 2L), SearchFilterLogic.applySort(listOf(r1, r2, r3), DiscoverSort.NEWEST).map { (it as SearchResult.Title).item.id })
        assertEquals(listOf(2L, 3L, 1L), SearchFilterLogic.applySort(listOf(r1, r2, r3), DiscoverSort.MOST_VOTED).map { (it as SearchResult.Title).item.id })
    }

    @Test
    fun discoverNavigatorAndGenreResolutionWorkAcrossMovieAndTvIds() {
        val navigator = DiscoverNavigator()
        assertNull(navigator.pendingGenre.value)
        navigator.openGenre(Genre(10759, "Acțiune"))
        assertEquals(Genre(10759, "Acțiune"), navigator.consumeGenre())
        assertNull(navigator.consumeGenre())

        val discoverGenres = listOf(Genre(28, "Acțiune"), Genre(35, "Comedie"))
        assertEquals(28, DiscoverViewModel.resolveGenreId(Genre(10759, "acțiune"), discoverGenres))
        assertEquals(35, DiscoverViewModel.resolveGenreId(Genre(35, "Comedy"), discoverGenres))
    }

    @Test
    fun catalogRepositoryDiscoverKindFiltersVoyoWithCachedIdsAndMinVotes() = runTest {
        val cache = FakeTmdbCacheDao()
        cache.put(
            TmdbCacheEntity(
                key = "whattowatch:voyo:RO:movie:1",
                body = "[101,102]",
                fetchedAt = System.currentTimeMillis(),
            ),
        )
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(404)
                val body = when {
                    path.endsWith("/movie/101") -> """
                        {"id":101,"title":"Film VOYO Popular","release_date":"2024-05-01","vote_average":8.2,"vote_count":1200,"genres":[{"id":28,"name":"Acțiune"}],"origin_country":["RO"],"original_language":"ro"}
                    """.trimIndent()
                    path.endsWith("/movie/102") -> """
                        {"id":102,"title":"Film VOYO Mic","release_date":"2023-01-01","vote_average":6.0,"vote_count":40,"genres":[{"id":28,"name":"Acțiune"}],"origin_country":["RO"],"original_language":"ro"}
                    """.trimIndent()
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }
        val http = OkHttpClient()
        val tmdb = TmdbClient(http, json, cache).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val repo = CatalogRepository(tmdb, mediaDao, availabilityDao, VoyoCatalogSource(http, cache, json))

        assertEquals(listOf(101L, 102L), repo.voyoIds(TitleKind.MOVIE, 1))

        val voyoRo = DiscoverService("VOYO", StreamingService.VOYO.tmdbProviderIds, Market.RO, owned = true, serviceId = "voyo")
        val page = repo.discoverKind(
            TitleKind.MOVIE,
            DiscoverFilters(service = voyoRo, minVotes = 500),
            CatalogSettings(),
            page = 1,
        )
        assertEquals(listOf(101L), page.results.map { (it as SearchResult.Title).item.id })

        val voyoUs = voyoRo.copy(market = Market.US)
        val usPage = repo.discoverKind(
            TitleKind.MOVIE,
            DiscoverFilters(service = voyoUs),
            CatalogSettings(),
            page = 1,
        )
        assertTrue(usPage.results.isEmpty())
    }
}
