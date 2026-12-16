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
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.Genre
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

class CollectionsAndGenresTest {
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
    fun `detailsFast maps belongs_to_collection and capitalized genreItems`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(404)
                return when {
                    path.endsWith("/movie/603") -> MockResponse().setBody(
                        """
                        {
                          "id": 603,
                          "title": "The Matrix",
                          "original_title": "The Matrix",
                          "overview": "Neo discovers reality.",
                          "release_date": "1999-03-31",
                          "vote_average": 8.2,
                          "genres": [
                            {"id": 28, "name": "acțiune"},
                            {"id": 878, "name": "science Fiction"}
                          ],
                          "belongs_to_collection": {
                            "id": 2344,
                            "name": "The Matrix Collection",
                            "poster_path": "/matrix_col.jpg"
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val details = newRepo().detailsFast(TitleKind.MOVIE, 603L, CatalogSettings())
        assertEquals(2344L, details.collectionId)
        assertEquals("The Matrix Collection", details.collectionName)
        assertNull(details.collection)
        assertEquals(
            listOf(Genre(28, "Acțiune"), Genre(878, "Science Fiction")),
            details.genreItems,
        )
    }

    @Test
    fun `collection sorts parts chronologically with blank or missing releaseDate last`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(404)
                return when {
                    path.endsWith("/collection/2344") -> MockResponse().setBody(
                        """
                        {
                          "id": 2344,
                          "name": "Colecția Matrix",
                          "parts": [
                            {"id": 605, "title": "The Matrix Revolutions", "release_date": "2003-11-05"},
                            {"id": 999, "title": "The Matrix 5", "release_date": ""},
                            {"id": 603, "title": "The Matrix", "release_date": "1999-03-31"},
                            {"id": 604, "title": "The Matrix Reloaded", "release_date": "2003-05-15"},
                            {"id": 1000, "title": "Viitor necunoscut"}
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val col = newRepo().collection(2344L, CatalogSettings())
        assertEquals(2344L, col.id)
        assertEquals("Colecția Matrix", col.name)
        assertEquals(listOf(603L, 604L, 605L), col.parts.take(3).map { it.id })
        assertEquals(setOf(999L, 1000L), col.parts.drop(3).map { it.id }.toSet())
        assertEquals(listOf(TitleKind.MOVIE), col.parts.map { it.kind }.distinct())
    }
}
