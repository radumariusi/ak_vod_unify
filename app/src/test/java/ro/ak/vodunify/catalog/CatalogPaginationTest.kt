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
import ro.ak.vodunify.core.catalog.StudioKind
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
import java.util.concurrent.ConcurrentHashMap

class CatalogPaginationTest {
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
    fun `home loads two pages initially and homeRowPage loads subsequent pages`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val page = url.queryParameter("page")?.toIntOrNull() ?: 1
                val path = url.encodedPath
                val body = when {
                    path.endsWith("/movie/popular") || path.endsWith("/trending/movie/week") -> """
                        {"page":$page,"total_pages":3,"results":[
                          {"id":${page * 10 + 1},"title":"Movie $page A","release_date":"2024-01-01","vote_average":7.0},
                          {"id":${page * 10 + 2},"title":"Movie $page B","release_date":"2024-02-01","vote_average":7.5}
                        ]}
                    """.trimIndent()
                    path.endsWith("/tv/popular") || path.endsWith("/trending/tv/week") -> """
                        {"page":$page,"total_pages":3,"results":[
                          {"id":${page * 100 + 1},"name":"Show $page A","first_air_date":"2024-01-01","vote_average":8.0}
                        ]}
                    """.trimIndent()
                    else -> """{"page":1,"total_pages":1,"results":[]}"""
                }
                return MockResponse().setBody(body)
            }
        }

        val repo = newRepo()
        val settings = CatalogSettings()
        val home = repo.home(settings)
        val moviesRow = home.rows.first { it.id == "movies" }
        assertEquals(listOf(11L, 12L, 21L, 22L), moviesRow.items.map { it.id })

        val page3 = repo.homeRowPage("movies", settings, 3)
        assertEquals(listOf(31L, 32L), page3.items.map { it.id })
        assertFalse(page3.hasMore)
    }

    @Test
    fun `recommendations and studioPage return next page and hasMore`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val page = url.queryParameter("page")?.toIntOrNull() ?: 1
                return MockResponse().setBody(
                    """
                    {"page":$page,"total_pages":4,"results":[
                      {"id":${500 + page},"title":"Title $page","name":"Show $page","vote_average":7.2}
                    ]}
                    """.trimIndent(),
                )
            }
        }

        val repo = newRepo()
        val settings = CatalogSettings()
        val recs = repo.recommendations(TitleKind.MOVIE, 603L, settings, page = 2)
        assertEquals(listOf(502L), recs.items.map { it.id })
        assertTrue(recs.hasMore)

        val studioMovies = repo.studioPage(StudioKind.COMPANY, 10L, TitleKind.MOVIE, settings, page = 4)
        assertEquals(listOf(504L), studioMovies.items.map { it.id })
        assertFalse(studioMovies.hasMore)
    }
}
