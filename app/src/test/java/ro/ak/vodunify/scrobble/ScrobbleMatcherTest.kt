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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.scrobble.MatchRules
import ro.ak.vodunify.core.scrobble.ScrobbleMatcher
import ro.ak.vodunify.core.scrobble.TitleGuess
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

    @Test
    fun pickAllExactReturnsTopExactCandidatesForMultiCandidateTvShows() {
        val candidates = listOf(
            MatchRules.Candidate(1L, listOf("Ghosts"), 2019, listOf("GB")),
            MatchRules.Candidate(2L, listOf("Ghosts"), 2021, listOf("US")),
            MatchRules.Candidate(3L, listOf("Ghosts"), 2020, listOf("AU")),
            MatchRules.Candidate(4L, listOf("Ghost"), 1990, listOf("US")),
        )
        val usPick = MatchRules.pickAllExact("Ghosts", candidates, year = 2021, country = "US", limit = 3)
        assertEquals(3, usPick.size)
        assertEquals(2L, usPick[0].id)
        assertEquals(listOf(2L, 1L, 3L), usPick.map { it.id })
    }

    @Test
    fun movieMatchingFallsBackToReleaseYearTolerancePlusMinusOne() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/movie") && path.contains("year=2024") -> {
                        MockResponse().setBody("""{"page":1,"total_pages":1,"results":[]}""")
                    }
                    path.contains("/search/movie") && !path.contains("year=") -> {
                        MockResponse().setBody(
                            """{"page":1,"total_pages":1,"results":[{"id":42,"title":"Sample Movie","original_title":"Sample Movie","release_date":"2023-11-01","adult":false}]}""",
                        )
                    }
                    path.contains("/movie/42") -> {
                        MockResponse().setBody("""{"id":42,"title":"Sample Movie","runtime":100}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val matcher = newMatcher()
        val match = matcher.match(
            listOf(TitleGuess.Movie("Sample Movie", year = 2024)),
            durationMs = 100 * 60_000L,
        )
        assertEquals(42L, match?.media?.ids?.tmdb)
        assertEquals(2023, match?.media?.year)
    }

    @Test
    fun externalMissesDoesNotCacheMissOnNetworkTimeoutOrIOException() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/movie") -> MockResponse().setBody("""{"page":1,"total_pages":1,"results":[]}""")
                    path.contains("/movie/") && path.contains("alternative_titles") -> MockResponse().setBody("""{"titles":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val failingHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val host = chain.request().url.host
                if (host.contains("wikidata.org") || host.contains("media-imdb.com")) {
                    throw java.io.IOException("Simulated external network timeout")
                }
                chain.proceed(chain.request())
            }
            .build()
        val client = TmdbClient(failingHttp, json, MemoryCacheDao()).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val matcher = ScrobbleMatcher(client, failingHttp, json)
        val match = matcher.match(
            listOf(TitleGuess.Movie("Unknown Film With Network Timeout", year = 2020)),
            durationMs = 90 * 60_000L,
        )
        assertNull(match)
        val key = "movie:unknown film with network timeout:2020"
        assertFalse(matcher.hasExternalMiss(key))
    }

    @Test
    fun externalMissesCachesMissOnClean404OrEmptyResults() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/movie") -> MockResponse().setBody("""{"page":1,"total_pages":1,"results":[]}""")
                    path.contains("/movie/") && path.contains("alternative_titles") -> MockResponse().setBody("""{"titles":[]}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val http = OkHttpClient()
        val client = TmdbClient(http, json, MemoryCacheDao()).apply {
            overrideForTest(server.url("/").toString(), "test_key")
        }
        val matcher = ScrobbleMatcher(client, http, json)
        val match = matcher.match(
            listOf(TitleGuess.Movie("Nonexistent Movie Definitely Missing", year = 2022)),
            durationMs = 90 * 60_000L,
        )
        assertNull(match)
        val key = "movie:nonexistent movie definitely missing:2022"
        org.junit.Assert.assertTrue("Miss should be cached on clean 404/empty search", matcher.hasExternalMiss(key))
    }

    @Test
    fun movieMatchingHandlesCandidateWithNullRuntimeWithoutCrashing() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/movie") -> MockResponse().setBody(
                        """{"page":1,"total_pages":1,"results":[{"id":77,"title":"Null Runtime Movie","original_title":"Null Runtime Movie","release_date":"2023-05-01","adult":false}]}""",
                    )
                    path.contains("/movie/77") -> MockResponse().setBody(
                        """{"id":77,"title":"Null Runtime Movie","runtime":null}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val matcher = newMatcher()
        val match = matcher.match(
            listOf(TitleGuess.Movie("Null Runtime Movie", year = 2023)),
            durationMs = 95 * 60_000L,
        )
        assertEquals(77L, match?.media?.ids?.tmdb)
        assertNull(match?.runtimeMs)
    }

    @Test
    fun movieMatchingHandlesTitlesWithParenthesesAndSpecialCharacters() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/movie") -> MockResponse().setBody(
                        """{"page":1,"total_pages":1,"results":[{"id":88,"title":"The Office (US)","original_title":"The Office (US)","release_date":"2020-01-01","adult":false}]}""",
                    )
                    path.contains("/movie/88") -> MockResponse().setBody(
                        """{"id":88,"title":"The Office (US)","runtime":80}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val matcher = newMatcher()
        val match = matcher.match(
            listOf(TitleGuess.Movie("The Office (US)", year = 2020)),
            durationMs = 80 * 60_000L,
        )
        assertEquals(88L, match?.media?.ids?.tmdb)
        assertEquals("The Office (US)", match?.media?.title)
    }

    @Test
    fun compatibleDurationTightensMismatchTolerance() {
        val min = 60_000L
        assertFalse(MatchRules.compatibleDuration(runtimeMs = 95 * min, reportedMs = 50 * min))
        org.junit.Assert.assertTrue(MatchRules.compatibleDuration(runtimeMs = 22 * min, reportedMs = 28 * min))
        org.junit.Assert.assertTrue(MatchRules.compatibleDuration(runtimeMs = 50 * min, reportedMs = 60 * min))
    }

    @Test
    fun episodeInShowsMatchesLocalShowInEnAndRo() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/tv/700?") -> MockResponse().setBody(
                        """{"id":700,"name":"The Twilight Zone","first_air_date":"2019-04-01","seasons":[{"season_number":1,"episode_count":10}]}""",
                    )
                    path.startsWith("/tv/700/season/1") && path.contains("language=en-US") -> MockResponse().setBody(
                        """{"season_number":1,"episodes":[{"id":1,"season_number":1,"episode_number":1,"name":"The Comedian","runtime":55}]}""",
                    )
                    path.startsWith("/tv/700/season/1") && path.contains("language=ro-RO") -> MockResponse().setBody(
                        """{"season_number":1,"episodes":[{"id":1,"season_number":1,"episode_number":1,"name":"Comediantul","runtime":55}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val matcher = newMatcher()
        val en = matcher.episodeInShows("The Comedian", 55 * 60_000L, listOf(700L), "RO")
        assertEquals(700L, en?.media?.ids?.tmdb)
        assertEquals(1, en?.media?.season)
        assertEquals(1, en?.media?.episode)

        val ro = matcher.episodeInShows("Comediantul", 55 * 60_000L, listOf(700L), "RO")
        assertEquals(700L, ro?.media?.ids?.tmdb)
    }

    @Test
    fun matchMovieOnServiceRejectsUnrelatedOldMovieAndAcceptsConfirmedServiceMovie() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/search/movie") && path.contains("The%20Comedian") -> MockResponse().setBody(
                        """{"page":1,"total_pages":1,"results":[{"id":555,"title":"The Comedian","original_title":"The Comedian","release_date":"1957-02-14","adult":false}]}""",
                    )
                    path.endsWith("/movie/555") || path.startsWith("/movie/555?") -> MockResponse().setBody(
                        """{"id":555,"title":"The Comedian","runtime":60}""",
                    )
                    path.endsWith("/movie/555/watch/providers") -> MockResponse().setBody(
                        """{"id":555,"results":{"RO":{"flatrate":[{"provider_id":8,"provider_name":"Netflix"}]}}}""",
                    )
                    path.contains("/search/movie") && path.contains("Sky%20Film") -> MockResponse().setBody(
                        """{"page":1,"total_pages":1,"results":[{"id":666,"title":"Sky Film","original_title":"Sky Film","release_date":"2024-05-01","adult":false}]}""",
                    )
                    path.endsWith("/movie/666") || path.startsWith("/movie/666?") -> MockResponse().setBody(
                        """{"id":666,"title":"Sky Film","runtime":100}""",
                    )
                    path.endsWith("/movie/666/watch/providers") -> MockResponse().setBody(
                        """{"id":666,"results":{"RO":{"flatrate":[{"provider_id":1773,"provider_name":"SkyShowtime"}]}}}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val matcher = newMatcher()
        val rejected = matcher.matchMovieOnService(
            listOf(TitleGuess.Movie("The Comedian", year = null)),
            durationMs = 55 * 60_000L,
            providerIds = setOf(1773),
            region = "RO",
        )
        assertNull(rejected)

        val accepted = matcher.matchMovieOnService(
            listOf(TitleGuess.Movie("Sky Film", year = null)),
            durationMs = 100 * 60_000L,
            providerIds = setOf(1773),
            region = "RO",
        )
        assertEquals(666L, accepted?.media?.ids?.tmdb)
    }
}
