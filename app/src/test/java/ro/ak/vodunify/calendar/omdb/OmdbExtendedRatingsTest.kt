package ro.ak.vodunify.calendar.omdb

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.calendar.omdb.OmdbClient
import ro.ak.vodunify.core.calendar.omdb.OmdbExtras
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OmdbExtendedRatingsTest {
    private val server = MockWebServer().apply { start() }
    private val client = OmdbClient(OkHttpClient(), baseUrl = server.url("/").toString())

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `rating and extras share a single OMDb HTTP call and parse RT Metacritic Rated and Awards`() = runBlocking {
        val calls = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                calls.incrementAndGet()
                return MockResponse().setBody(
                    """
                    {
                      "Response": "True",
                      "Rated": "PG-13",
                      "Metascore": "84",
                      "Awards": "Won 4 Oscars. 159 wins & 220 nominations total",
                      "Ratings": [
                        {"Source": "Internet Movie Database", "Value": "8.8/10"},
                        {"Source": "Rotten Tomatoes", "Value": "87%"},
                        {"Source": "Metacritic", "Value": "84/100"}
                      ],
                      "imdbRating": "8.8",
                      "imdbVotes": "2,500,000"
                    }
                    """.trimIndent(),
                )
            }
        }

        val rating = client.rating("tt1375666", "test_key")
        val extras = client.extras("tt1375666", "test_key")

        assertNotNull(rating)
        assertEquals(8.8, rating!!.rating, 0.0)
        assertEquals(2_500_000, rating.votes)
        assertEquals(87, rating.rottenTomatoes)
        assertEquals(84, rating.metacritic)
        assertEquals("PG-13", rating.rated)
        assertEquals("Won 4 Oscars. 159 wins & 220 nominations total", rating.awards)

        assertEquals(
            OmdbExtras(
                imdbRating = 8.8,
                imdbVotes = 2_500_000,
                rottenTomatoes = 87,
                metacritic = 84,
                rated = "PG-13",
                awards = "Won 4 Oscars. 159 wins & 220 nominations total",
            ),
            extras,
        )
        assertEquals(1, calls.get())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `falls back to Ratings Metacritic entry and filters N A or Not Rated fields`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setBody(
                """
                {
                  "Response": "True",
                  "Rated": "Not Rated",
                  "Metascore": "N/A",
                  "Awards": "N/A",
                  "Ratings": [
                    {"Source": "Rotten Tomatoes", "Value": "92%"},
                    {"Source": "Metacritic", "Value": "76/100"}
                  ],
                  "imdbRating": "N/A",
                  "imdbVotes": "N/A"
                }
                """.trimIndent(),
            )
        }

        val extras = client.extras("tt9999999", "test_key")
        val rating = client.rating("tt9999999", "test_key")

        assertNull(rating)
        assertEquals(
            OmdbExtras(
                imdbRating = null,
                imdbVotes = 0,
                rottenTomatoes = 92,
                metacritic = 76,
                rated = null,
                awards = null,
            ),
            extras,
        )
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `coalesces concurrent rating and extras requests into one HTTP call`() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                return MockResponse().setBody(
                    """
                    {
                      "Response": "True",
                      "Rated": "R",
                      "Metascore": "73",
                      "Awards": "Won 4 Oscars",
                      "Ratings": [{"Source": "Rotten Tomatoes", "Value": "88%"}],
                      "imdbRating": "8.7",
                      "imdbVotes": "2,000,000"
                    }
                    """.trimIndent(),
                )
            }
        }

        val rDeferred = async { client.rating("tt0133093", "key") }
        val eDeferred = async { client.extras("tt0133093", "key") }
        started.await(5, TimeUnit.SECONDS)
        release.countDown()

        val (r, e) = awaitAll(rDeferred, eDeferred)
        assertNotNull(r)
        assertNotNull(e)
        assertEquals(1, server.requestCount)
    }
}
