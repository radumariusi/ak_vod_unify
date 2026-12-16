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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.SearchFilters
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.SearchType
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class CatalogSearchTest {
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
    fun `searchAll queries movie tv and person endpoints in parallel instead of truncated multi`() = runTest {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(404)
                paths += path
                val body = when {
                    path.endsWith("/search/movie") -> """
                        {"page":1,"total_pages":5,"results":[
                          {"id":1,"title":"The Odyssey","release_date":"2026-01-01","vote_average":8.0},
                          {"id":2,"title":"The Drive","release_date":"2025-05-01","vote_average":7.5}
                        ]}
                    """.trimIndent()
                    path.endsWith("/search/tv") -> """
                        {"page":1,"total_pages":8,"results":[
                          {"id":10,"name":"The Office","first_air_date":"2005-03-24","vote_average":8.6}
                        ]}
                    """.trimIndent()
                    path.endsWith("/search/person") -> """
                        {"page":1,"total_pages":2,"results":[
                          {"id":100,"name":"Theo Rossi","known_for_department":"Acting"}
                        ]}
                    """.trimIndent()
                    else -> """{"page":1,"total_pages":1,"results":[]}"""
                }
                return MockResponse().setBody(body)
            }
        }

        val page = newRepo().search("the", SearchFilters(type = SearchType.ALL), CatalogSettings(), page = 1)
        assertTrue(paths.any { it.endsWith("/search/movie") })
        assertTrue(paths.any { it.endsWith("/search/tv") })
        assertTrue(paths.any { it.endsWith("/search/person") })
        assertFalse(paths.any { it.endsWith("/search/multi") })

        val movies = page.results.filterIsInstance<SearchResult.Title>().filter { it.item.kind == TitleKind.MOVIE }
        val shows = page.results.filterIsInstance<SearchResult.Title>().filter { it.item.kind == TitleKind.TV }
        val people = page.results.filterIsInstance<SearchResult.Person>()
        assertEquals(2, movies.size)
        assertEquals(1, shows.size)
        assertEquals(1, people.size)
        assertEquals(8, page.totalPages)
    }

    @Test
    fun `searchAll with year filter omits person endpoint and forwards native year params`() = runTest {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                requests += "${url.encodedPath}?${url.encodedQuery}"
                return MockResponse().setBody("""{"page":1,"total_pages":1,"results":[]}""")
            }
        }

        newRepo().search("the", SearchFilters(type = SearchType.ALL, year = 2024), CatalogSettings(), page = 1)
        assertTrue(requests.any { it.contains("/search/movie") && it.contains("primary_release_year=2024") })
        assertTrue(requests.any { it.contains("/search/tv") && it.contains("first_air_date_year=2024") })
        assertFalse(requests.any { it.contains("/search/person") })
    }

    @Test
    fun `searchMovies paginates independently with genre year and minRating filters`() = runTest {
        val requests = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                requests += "${url.encodedPath}?${url.encodedQuery}"
                val body = """
                    {"page":2,"total_pages":5,"results":[
                      {"id":101,"title":"Inception","release_date":"2010-07-16","vote_average":8.8,"genre_ids":[28,878]}
                    ]}
                """.trimIndent()
                return MockResponse().setBody(body)
            }
        }

        val page = newRepo().searchMovies("inc", genreId = 28, year = 2010, minRating = 8, settings = CatalogSettings(), page = 2)
        assertTrue(requests.any { it.contains("/search/movie") && it.contains("page=2") })
        assertEquals(2, page.page)
        assertEquals(5, page.totalPages)
        assertEquals(1, page.results.size)
        val title = page.results.first() as SearchResult.Title
        assertEquals("Inception", title.item.title)
    }

    @Test
    fun `searchShows and searchPeople paginate independently on their dedicated endpoints`() = runTest {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(404)
                paths += path
                val body = when {
                    path.endsWith("/search/tv") -> """
                        {"page":3,"total_pages":7,"results":[
                          {"id":201,"name":"Breaking Bad","first_air_date":"2008-01-20","vote_average":9.5}
                        ]}
                    """.trimIndent()
                    path.endsWith("/search/person") -> """
                        {"page":4,"total_pages":6,"results":[
                          {"id":301,"name":"Bryan Cranston","known_for_department":"Acting"}
                        ]}
                    """.trimIndent()
                    else -> """{"page":1,"total_pages":1,"results":[]}"""
                }
                return MockResponse().setBody(body)
            }
        }

        val repo = newRepo()
        val showPage = repo.searchShows("breaking", settings = CatalogSettings(), page = 3)
        assertEquals(3, showPage.page)
        assertEquals(7, showPage.totalPages)
        assertEquals(1, showPage.results.size)

        val peoplePage = repo.searchPeople("cranston", settings = CatalogSettings(), page = 4)
        assertEquals(4, peoplePage.page)
        assertEquals(6, peoplePage.totalPages)
        assertEquals(1, peoplePage.results.size)
    }
}
