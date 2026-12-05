package ro.ak.vodunify.scrobble

import kotlinx.coroutines.test.runTest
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
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.scrobble.ScrobbleMatcher
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class ScrobbleMatcherTest {
    private val server = MockWebServer().apply { start() }
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private class MemoryCacheDao : TmdbCacheDao {
        private val store = ConcurrentHashMap<String, TmdbCacheEntity>()
        override suspend fun get(key: String) = store[key]
        override suspend fun put(entry: TmdbCacheEntity) { store[entry.key] = entry }
        override suspend fun window(first: String, last: String) = emptyList<TmdbCacheEntity>()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { store[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = store.clear()
    }

    private fun newMatcher(): ScrobbleMatcher {
        val http = OkHttpClient()
        val client = TmdbClient(http, json, MemoryCacheDao()).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        return ScrobbleMatcher(client, http, json)
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun parseWikidataClaimsUsesCorrectTmdbPropertiesForTvAndMovie() {
        val matcher = newMatcher()
        val body = """
            {
              "entities": {
                "Q123": {
                  "claims": {
                    "P4983": [{"mainsnak":{"datavalue":{"value":"1399"}}}],
                    "P4947": [{"mainsnak":{"datavalue":{"value":"603"}}}],
                    "P345": [{"mainsnak":{"datavalue":{"value":"tt0944947"}}}]
                  }
                }
              }
            }
        """.trimIndent()

        assertEquals(1399L to "tt0944947", matcher.parseWikidataClaims(body, "Q123", isTv = true))
        assertEquals(603L to "tt0944947", matcher.parseWikidataClaims(body, "Q123", isTv = false))
    }

    @Test
    fun episodeOnlyByAirDateSkipsOldShowsAndStopsWhenAmbiguous() = runTest {
        val seasonRequests = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/discover/tv") -> MockResponse().setBody(
                        """{"page":1,"total_pages":1,"results":[{"id":1,"name":"Old Show"},{"id":2,"name":"Show A"},{"id":3,"name":"Show B"},{"id":4,"name":"Show C"}]}""",
                    )
                    path.startsWith("/tv/1?") -> MockResponse().setBody(
                        """{"id":1,"name":"Old Show","seasons":[{"season_number":1,"episode_count":10}],"last_episode_to_air":{"season_number":1,"episode_number":10,"air_date":"2020-01-01"}}""",
                    )
                    path.startsWith("/tv/2?") -> MockResponse().setBody(
                        """{"id":2,"name":"Show A","seasons":[{"season_number":1,"episode_count":10}],"last_episode_to_air":{"season_number":1,"episode_number":1,"air_date":"2026-11-29"}}""",
                    )
                    path.startsWith("/tv/3?") -> MockResponse().setBody(
                        """{"id":3,"name":"Show B","seasons":[{"season_number":1,"episode_count":10}],"last_episode_to_air":{"season_number":1,"episode_number":1,"air_date":"2026-11-29"}}""",
                    )
                    path.startsWith("/tv/4?") -> MockResponse().setBody(
                        """{"id":4,"name":"Show C","seasons":[{"season_number":1,"episode_count":10}],"last_episode_to_air":{"season_number":1,"episode_number":1,"air_date":"2026-11-29"}}""",
                    )
                    path.contains("/season/") -> {
                        seasonRequests.incrementAndGet()
                        MockResponse().setBody(
                            """{"season_number":1,"episodes":[{"id":1001,"season_number":1,"episode_number":1,"name":"Same Episode","air_date":"2026-11-29","runtime":45}]}""",
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val matcher = newMatcher()
        val result = matcher.episodeOnly(
            episodeTitle = "Same Episode",
            durationMs = 45 * 60_000L,
            providerIds = setOf(386),
            region = "US",
            airDate = LocalDate.of(2026, 11, 29),
        )
        assertNull(result)
        // Show 1 (2020) was skipped without season request; stopped right after Show A + Show B matched (never queried Show C season).
        assertEquals(2, seasonRequests.get())
    }
}
