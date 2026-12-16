package ro.ak.vodunify.catalog

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class UpcomingPopularThrottleTest {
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

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : Any> stubDao(): T =
        Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.util.List::class.java -> emptyList<Any>()
                else -> null
            }
        } as T

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `upcomingPopular throttles concurrent TV release detail requests to at most 4`() = runTest {
        val inFlightTv = AtomicInteger(0)
        val maxInFlightTv = AtomicInteger(0)
        val tvDetailRequests = AtomicInteger(0)
        val showResults = (1..16).joinToString(",") { id ->
            """{"id":$id,"name":"Show $id","first_air_date":"2024-01-01"}"""
        }

        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path.endsWith("/discover/movie") ->
                        MockResponse().setBody("""{"page":1,"total_pages":1,"results":[]}""")
                    path.endsWith("/discover/tv") ->
                        MockResponse().setBody("""{"page":1,"total_pages":1,"results":[$showResults]}""")
                    path.matches(Regex(".*/tv/\\d+$")) -> {
                        val current = inFlightTv.incrementAndGet()
                        maxInFlightTv.updateAndGet { maxOf(it, current) }
                        tvDetailRequests.incrementAndGet()
                        try {
                            Thread.sleep(60)
                        } finally {
                            inFlightTv.decrementAndGet()
                        }
                        val id = path.substringAfterLast('/')
                        MockResponse().setBody("""{"id":$id,"name":"Show $id"}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val http = OkHttpClient.Builder()
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 32
                    maxRequestsPerHost = 32
                },
            )
            .build()
        val cache = FakeTmdbCacheDao()
        val tmdb = TmdbClient(http, json, cache).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val repo = CatalogRepository(
            tmdb = tmdb,
            mediaDao = stubDao<MediaDao>(),
            availabilityDao = stubDao<AvailabilityDao>(),
            voyo = VoyoCatalogSource(http, cache, json),
        )

        val result = repo.upcomingPopular(CatalogSettings(), movieDays = 7, tvDays = 7, recentDays = 3)

        assertEquals(16, tvDetailRequests.get())
        assertEquals(16, result.size)
        assertTrue("Expected concurrent TV requests >= 1, got ${maxInFlightTv.get()}", maxInFlightTv.get() >= 1)
        assertTrue("Expected concurrent TV requests <= 4, got ${maxInFlightTv.get()}", maxInFlightTv.get() <= 4)
    }
}
