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
        override fun count(): Flow<Int> = flowOf(0)
    }

    private val availabilityDao = object : AvailabilityDao {
        override suspend fun upsert(items: List<AvailabilityEntity>) = Unit
        override suspend fun forMedia(mediaKey: String): List<AvailabilityEntity> = emptyList()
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
}
