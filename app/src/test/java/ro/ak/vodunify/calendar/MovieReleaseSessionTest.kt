package ro.ak.vodunify.calendar

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import ro.ak.vodunify.core.calendar.android.CalendarRepository
import ro.ak.vodunify.core.calendar.cinema.RoCinemaProgram
import ro.ak.vodunify.core.calendar.cinema.RoCinemaRelease
import ro.ak.vodunify.core.calendar.cinema.RoCinemaSource
import ro.ak.vodunify.core.calendar.engine.MovieCalendarRepository
import ro.ak.vodunify.core.calendar.model.CalendarSettings
import ro.ak.vodunify.core.calendar.model.MovieReleaseKind
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

class MovieReleaseSessionTest {
    private val server = MockWebServer()
    private val day = LocalDate.of(2026, 12, 16)

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                val body = when {
                    path.endsWith("/movie/10") -> movieJson(10, "Film Zece", "2026-12-23")
                    path.endsWith("/movie/20") -> movieJson(20, "Film Douazeci", "2026-12-30")
                    path.endsWith("/movie/30") -> movieJson(30, "Film Treizeci", "2027-01-05")
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body).setHeader("Content-Type", "application/json")
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun movieReleaseSessionLoadsRoCinemaProgramOnlyOnceAcrossMultipleMovies() = runTest {
        val loadCount = AtomicInteger(0)
        val roCinema = RoCinemaProgram(
            sources = listOf(
                object : RoCinemaSource {
                    override val name = "Cinema City"
                    override suspend fun releases(today: LocalDate): List<RoCinemaRelease> {
                        loadCount.incrementAndGet()
                        return listOf(
                            RoCinemaRelease(title = "Film Zece", year = 2026, date = day.plusDays(2), source = "Cinema City"),
                            RoCinemaRelease(title = "Film Douazeci", year = 2026, date = day.plusDays(4), source = "Orange Film"),
                        )
                    }
                },
            ),
            // TTL 0 forțează sursa să numere fiecare apel ne-deduplicat către roCinema.load().
            ttlMillis = 0L,
        )
        val repo = MovieCalendarRepository(
            apiFactory = { key -> testTmdbApi(server.url("/3/").toString(), key) },
            today = { day },
            roCinema = roCinema,
        )
        val settings = CalendarSettings()

        // Deschidem sesiunea o singură dată (modelând CalendarRepository.openMovieReleaseSession()).
        val program = roCinema.load(day)
        val session = CalendarRepository.MovieReleaseSession(repo, settings, program)

        val r10 = session.releasesOf(10L)
        val r20 = session.releasesOf(20L)
        val r30 = session.releasesOf(30L)

        assertEquals("roCinema.load() trebuie apelat o singură dată pentru întreaga sesiune", 1, loadCount.get())

        val cinemaRo10 = r10.first { it.kind == MovieReleaseKind.CINEMA_RO }
        assertEquals(day.plusDays(2), cinemaRo10.date)
        assertEquals("Cinema City", cinemaRo10.source)

        val cinemaRo20 = r20.first { it.kind == MovieReleaseKind.CINEMA_RO }
        assertEquals(day.plusDays(4), cinemaRo20.date)
        assertEquals("Orange Film", cinemaRo20.source)

        val cinemaRo30 = r30.first { it.kind == MovieReleaseKind.CINEMA_RO }
        assertEquals(LocalDate.of(2027, 1, 5), cinemaRo30.date)
        assertEquals(null, cinemaRo30.source)
    }

    @Test
    fun releasesOfWithExplicitProgramSkipsRoCinemaLoadWhileNullProgramFallsBack() = runTest {
        val loadCount = AtomicInteger(0)
        val roCinema = RoCinemaProgram(
            sources = listOf(
                object : RoCinemaSource {
                    override val name = "Cinema City"
                    override suspend fun releases(today: LocalDate): List<RoCinemaRelease> {
                        loadCount.incrementAndGet()
                        return listOf(RoCinemaRelease("Film Zece", year = 2026, date = day.plusDays(1), source = "Cinema City"))
                    }
                },
            ),
            ttlMillis = 0L,
        )
        val repo = MovieCalendarRepository(
            apiFactory = { key -> testTmdbApi(server.url("/3/").toString(), key) },
            today = { day },
            roCinema = roCinema,
        )
        val settings = CalendarSettings()

        // Cu program explicit (chiar și gol), roCinema.load() NU se apelează.
        val explicitEmpty = repo.releasesOf(10, settings, program = emptyList())
        assertEquals(0, loadCount.get())
        assertTrue(explicitEmpty.any { it.kind == MovieReleaseKind.CINEMA_RO && it.date == LocalDate.of(2026, 12, 23) })

        // Fără argument program (compatibilitate retroactivă), roCinema.load() se apelează normal.
        val legacyCall = repo.releasesOf(10, settings)
        assertEquals(1, loadCount.get())
        assertEquals(day.plusDays(1), legacyCall.first { it.kind == MovieReleaseKind.CINEMA_RO }.date)
    }

    private fun movieJson(id: Int, title: String, roDate: String): String = """
        {
          "id": $id,
          "title": "$title",
          "original_title": "$title",
          "original_language": "en",
          "origin_country": ["US"],
          "genres": [{"id": 18, "name": "Drama"}],
          "release_date": "2026-12-01",
          "vote_average": 7.5,
          "vote_count": 500,
          "popularity": 50.0,
          "release_dates": {
            "results": [
              {
                "iso_3166_1": "RO",
                "release_dates": [{"type": 3, "release_date": "${roDate}T00:00:00.000Z", "note": ""}]
              }
            ]
          }
        }
    """.trimIndent()
}
