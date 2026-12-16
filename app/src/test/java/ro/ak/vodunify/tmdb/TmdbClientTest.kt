package ro.ak.vodunify.tmdb

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class TmdbClientTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private class FakeTmdbCacheDao : TmdbCacheDao {
        private val store = ConcurrentHashMap<String, TmdbCacheEntity>()
        var gets = 0
        override suspend fun get(key: String): TmdbCacheEntity? { gets++; return store[key] }
        override suspend fun put(entry: TmdbCacheEntity) { store[entry.key] = entry }
        override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = emptyList()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { store[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = store.clear()
    }

    private fun newClient(dao: FakeTmdbCacheDao = FakeTmdbCacheDao()) = TmdbClient(OkHttpClient(), json, dao).apply {
        overrideForTest(server.url("/").toString(), "test_key")
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `deduplicates concurrent requests for the same key`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":603}""").setBodyDelay(80, TimeUnit.MILLISECONDS))
        val client = newClient()

        val results = (1..8).map {
            async { client.getRaw("movie/603", mapOf("language" to "ro-RO")) }
        }.awaitAll()

        assertTrue(results.all { it == """{"id":603}""" })
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `retries on HTTP 429 and returns success`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setBody("""{"id":1399}"""))
        val client = newClient()

        val body = client.getRaw("tv/1399", emptyMap())

        assertEquals("""{"id":1399}""", body)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `cancelling one waiter preserves in-flight request for sibling`() = runTest {
        server.enqueue(MockResponse().setBody("""{"id":42}""").setBodyDelay(150, TimeUnit.MILLISECONDS))
        val client = newClient()

        val first = async { client.getRaw("movie/42", emptyMap()) }
        val second = async { client.getRaw("movie/42", emptyMap()) }
        delay(25)
        first.cancelAndJoin()

        assertEquals("""{"id":42}""", second.await())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `serves repeated reads from in-memory cache without querying sqlite`() = runTest {
        val dao = FakeTmdbCacheDao()
        server.enqueue(MockResponse().setBody("""{"id":100}"""))
        val client = newClient(dao)

        assertEquals("""{"id":100}""", client.getRaw("movie/100", emptyMap()))
        assertEquals(1, dao.gets)
        assertEquals("""{"id":100}""", client.getRaw("movie/100", emptyMap()))
        assertEquals(1, dao.gets)
        assertEquals(1, server.requestCount)
    }

    @Serializable
    private data class MiniPayload(val id: Long)

    @Test
    fun `getCached returns both fresh and expired disk entries without hitting network`() = runTest {
        val dao = FakeTmdbCacheDao()
        val key = TmdbClient.cacheKey("movie/505", emptyMap())
        dao.put(TmdbCacheEntity(key, """{"id":505}""", fetchedAt = 1L))
        val client = newClient(dao)

        val stale = client.getCached("movie/505", emptyMap(), MiniPayload.serializer(), ttlMillis = 1_000L)
        assertNotNull(stale)
        assertEquals(505L, stale?.value?.id)
        assertFalse(stale!!.fresh)
        assertEquals(0, server.requestCount)

        dao.clear()
        server.enqueue(MockResponse().setBody("""{"id":606}"""))
        assertEquals(606L, client.get("movie/606", emptyMap(), MiniPayload.serializer()).id)
        val fresh = client.getCached("movie/606", emptyMap(), MiniPayload.serializer())
        assertTrue(fresh?.fresh == true)
        assertEquals(606L, fresh?.value?.id)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `in-memory cache holds 640 entries before evicting least recently used`() = runTest {
        val dao = FakeTmdbCacheDao()
        val now = System.currentTimeMillis()
        for (i in 0..640) {
            val key = TmdbClient.cacheKey("movie/$i", emptyMap())
            dao.put(TmdbCacheEntity(key, """{"id":$i}""", fetchedAt = now))
        }
        val client = newClient(dao)

        for (i in 0 until 640) {
            assertEquals("""{"id":$i}""", client.getRaw("movie/$i", emptyMap()))
        }
        assertEquals(640, dao.gets)

        // All 640 entries remain in memCache without hitting SQLite again.
        for (i in 0 until 640) {
            assertEquals("""{"id":$i}""", client.getRaw("movie/$i", emptyMap()))
        }
        assertEquals(640, dao.gets)
        assertEquals(0, server.requestCount)

        // Adding entry 640 evicts the eldest entry ("movie/0").
        assertEquals("""{"id":640}""", client.getRaw("movie/640", emptyMap()))
        assertEquals(641, dao.gets)
        assertEquals("""{"id":0}""", client.getRaw("movie/0", emptyMap()))
        assertEquals(642, dao.gets)
    }
}
