package ro.ak.vodunify.calendar

import ro.ak.vodunify.core.calendar.model.ImdbRating
import ro.ak.vodunify.core.calendar.omdb.OmdbClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.TimeUnit

class OmdbClientTest {
    private val server = MockWebServer().apply { start() }
    private val client = OmdbClient(OkHttpClient(), baseUrl = server.url("/").toString())

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `parses rating and votes and caches them`() = runTest {
        server.enqueue(MockResponse().setBody("""{"Response":"True","imdbRating":"8.7","imdbVotes":"1,234,567"}"""))
        val first = client.rating("tt1", "key")!!
        assertEquals(8.7, first.rating, 0.0)
        assertEquals(1_234_567, first.votes)
        assertEquals(first, client.rating("tt1", "key"))
        assertEquals(1, server.requestCount)
        assertEquals("key", server.takeRequest().requestUrl!!.queryParameter("apikey"))
    }

    @Test
    fun `N A rating is null`() = runTest {
        server.enqueue(MockResponse().setBody("""{"Response":"True","imdbRating":"N/A","imdbVotes":"N/A"}"""))
        assertNull(client.rating("tt2", "key"))
    }

    @Test
    fun `stops calling after the daily limit`() = runTest {
        server.enqueue(MockResponse().setBody("""{"Response":"False","Error":"Request limit reached!"}"""))
        assertNull(client.rating("tt3", "key"))
        assertNull(client.rating("tt4", "key"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `blank key makes no request`() = runTest {
        assertNull(client.rating("tt5", ""))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `coalesces concurrent rating requests for the same key`() = runTest {
        server.enqueue(
            MockResponse()
                .setBody("""{"Response":"True","imdbRating":"8.5","imdbVotes":"1,000"}""")
                .setBodyDelay(80, TimeUnit.MILLISECONDS),
        )

        val results = (1..8).map {
            async { client.rating("tt10", "key") }
        }.awaitAll()

        assertEquals(List(8) { ImdbRating(8.5, 1_000) }, results)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `coalesces concurrent seasonRatings requests for the same key`() = runTest {
        server.enqueue(
            MockResponse()
                .setBody("""{"Response":"True","Episodes":[{"Episode":"1","imdbRating":"8.1"},{"Episode":"2","imdbRating":"8.9"}]}""")
                .setBodyDelay(80, TimeUnit.MILLISECONDS),
        )

        val results = (1..8).map {
            async { client.seasonRatings("tt20", 1, "key") }
        }.awaitAll()

        val expected = mapOf(1 to 8.1, 2 to 8.9)
        assertEquals(List(8) { expected }, results)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `cancelling one rating waiter preserves in-flight request for sibling`() = runTest {
        server.enqueue(
            MockResponse()
                .setBody("""{"Response":"True","imdbRating":"7.9","imdbVotes":"50"}""")
                .setBodyDelay(150, TimeUnit.MILLISECONDS),
        )

        val first = async { client.rating("tt30", "key") }
        val second = async { client.rating("tt30", "key") }
        delay(25)
        first.cancelAndJoin()

        assertEquals(ImdbRating(7.9, 50), second.await())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `distinct api keys do not coalesce concurrent rating requests`() = runTest {
        server.enqueue(
            MockResponse()
                .setBody("""{"Response":"True","imdbRating":"7.5","imdbVotes":"10"}""")
                .setBodyDelay(60, TimeUnit.MILLISECONDS),
        )
        server.enqueue(
            MockResponse()
                .setBody("""{"Response":"True","imdbRating":"7.5","imdbVotes":"10"}""")
                .setBodyDelay(60, TimeUnit.MILLISECONDS),
        )

        val a = async { client.rating("tt40", "keyA") }
        val b = async { client.rating("tt40", "keyB") }
        assertEquals(ImdbRating(7.5, 10), a.await())
        assertEquals(ImdbRating(7.5, 10), b.await())
        assertEquals(2, server.requestCount)
    }
}
