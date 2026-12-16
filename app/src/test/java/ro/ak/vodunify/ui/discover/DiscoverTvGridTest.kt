package ro.ak.vodunify.ui.discover

import androidx.compose.ui.unit.dp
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.ui.components.layoutSpecFor
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

class DiscoverTvGridTest {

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
    fun metricsFitExactlyTwoRowsWithoutOverflow() {
        val availableWidth = 880.dp
        val availableHeight = 362.dp
        val vPad = 12.dp
        val rowGap = 16.dp
        val m = discoverTvRowMetrics(availableWidth, availableHeight, minGap = 18.dp, rowGap = rowGap, verticalPad = vPad)

        assertTrue("Cel puțin 2 coloane", m.cols >= 2)
        val totalHeight = m.rowHeight * 2 + rowGap + vPad * 2
        assertTrue("Cele 2 rânduri + spațiere ($totalHeight) încap în $availableHeight", totalHeight <= availableHeight + 0.5.dp)
        val totalWidth = m.posterWidth * m.cols + m.horizontalGap * (m.cols - 1)
        assertTrue("Coloanele + spațiile ($totalWidth) încap în $availableWidth", totalWidth <= availableWidth + 0.5.dp)
        assertEquals(m.posterWidth.value * 1.5f, m.rowHeight.value, 0.01f)
    }

    @Test
    fun metricsHandleNarrowOrShortViewports() {
        val m = discoverTvRowMetrics(400.dp, 268.dp)
        assertTrue(m.cols >= 2)
        assertTrue(m.posterWidth >= 72.dp)
        assertTrue(m.rowHeight * 2 + 16.dp + 24.dp <= 268.5.dp)
    }

    @Test
    fun rowWindowStaysFixedWithinTwoVisibleRows() {
        assertEquals(0, discoverRowWindow(currentFirst = 0, targetRow = 0, visibleRows = 2, totalRows = 5))
        assertEquals(0, discoverRowWindow(currentFirst = 0, targetRow = 1, visibleRows = 2, totalRows = 5))
        assertEquals(1, discoverRowWindow(currentFirst = 0, targetRow = 2, visibleRows = 2, totalRows = 5))
        assertEquals(1, discoverRowWindow(currentFirst = 1, targetRow = 1, visibleRows = 2, totalRows = 5))
        assertEquals(1, discoverRowWindow(currentFirst = 1, targetRow = 2, visibleRows = 2, totalRows = 5))
        assertEquals(0, discoverRowWindow(currentFirst = 1, targetRow = 0, visibleRows = 2, totalRows = 5))
        assertEquals(3, discoverRowWindow(currentFirst = 2, targetRow = 4, visibleRows = 2, totalRows = 5))
        assertEquals(0, discoverRowWindow(currentFirst = 0, targetRow = 0, visibleRows = 2, totalRows = 1))
    }

    @Test
    fun tvFilterBarMaxWidthBudgetFitsWithin880Dp() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val usableWidth = 960.dp - tv.screenPadding * 2
        assertEquals(880.dp, usableWidth)
        assertEquals(8, DISCOVER_TV_FILTER_MAX_WIDTHS.size)

        val filterMaxSum = DISCOVER_TV_FILTER_MAX_WIDTHS.fold(0.dp) { acc, w -> acc + w }
        val gapsSum = DISCOVER_TV_FILTER_GAP * DISCOVER_TV_FILTER_MAX_WIDTHS.size
        val worstCaseTotal = filterMaxSum + DISCOVER_TV_RESET_MAX_WIDTH + gapsSum
        assertEquals(872.dp, worstCaseTotal)
        assertTrue("Toate cele 8 filtre + Șterge ($worstCaseTotal) trebuie să încapă în $usableWidth", worstCaseTotal <= usableWidth)
    }

    @Test
    fun tvTwoDiscoverRowsAndAttributionFitWithin421DpBudget() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val rowHeight = discoverTvRowHeight(tv.posterHeight)
        assertEquals(203.dp, rowHeight)
        val twoRowsHeight = rowHeight * 2
        assertEquals(406.dp, twoRowsHeight)
        // 540 dp (1080p @ 320dpi) - 68 dp TopBar - 35 dp Filters - 16 dp AttributionNote = 421 dp
        val rowsBudget = 421.dp
        assertTrue("Cele 2 rânduri ($twoRowsHeight) trebuie să încapă în $rowsBudget", twoRowsHeight <= rowsBudget)
    }

    @Test
    fun compactFilterLabelsKeepDefaultsShortAndAbbreviateLongSelections() {
        assertEquals("Populare", discoverSortCompactLabel(DiscoverSort.POPULAR))
        assertEquals("Top note", discoverSortCompactLabel(DiscoverSort.TOP_RATED))
        assertEquals("Noi", discoverSortCompactLabel(DiscoverSort.NEWEST))
        assertEquals("Votate", discoverSortCompactLabel(DiscoverSort.MOST_VOTED))

        assertEquals("Gen", discoverGenreCompactLabel(null))
        assertEquals("Gen: Science Fiction & Fantasy", discoverGenreCompactLabel(Genre(10765, "Science Fiction & Fantasy")))

        assertEquals("Perioadă", discoverPeriodCompactLabel(DiscoverPeriod.ANY))
        val today = LocalDate.of(2026, 12, 9)
        assertEquals("Per: 3 luni", discoverPeriodCompactLabel(DiscoverPeriod("Ultimele 3 luni", today.minusMonths(3), today)))
        assertEquals("Per: <1970", discoverPeriodCompactLabel(DiscoverPeriod("Înainte de 1970", null, LocalDate.of(1969, 12, 31))))
        assertEquals("Per: 2026", discoverPeriodCompactLabel(DiscoverPeriod("2026", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))))
        assertEquals("Per: Anii 2010", discoverPeriodCompactLabel(DiscoverPeriod("Anii 2010", LocalDate.of(2010, 1, 1), LocalDate.of(2019, 12, 31))))

        assertEquals("Serviciu", discoverServiceCompactLabel(null))
        val longService = DiscoverService("Amazon Prime Video", setOf(119), Market.RO, owned = true)
        assertEquals("Pe: Amazon Prime Video (RO)", discoverServiceCompactLabel(longService))

        assertEquals("Notă", discoverRatingCompactLabel(null))
        assertEquals("Notă ≥7", discoverRatingCompactLabel(7))

        assertEquals("Voturi", discoverVotesCompactLabel(null))
        assertEquals("Vot ≥5000", discoverVotesCompactLabel(5000))

        assertEquals("Țară", discoverCountryCompactLabel(null to "Oricare"))
        assertEquals("Țară: KR", discoverCountryCompactLabel("KR" to "Coreea de Sud"))

        assertEquals("Limbă", discoverLanguageCompactLabel(null to "Oricare"))
        assertEquals("Limbă: KO", discoverLanguageCompactLabel("ko" to "Coreeană"))
    }

    @Test
    fun cachedDiscoverKindMakesZeroNetworkCallsAndDiscoverKindResolvesGenres() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath ?: return MockResponse().setResponseCode(404)
                val body = when {
                    path.endsWith("/genre/movie/list") -> """
                        {"genres":[{"id":28,"name":"acțiune"},{"id":35,"name":"comedie"}]}
                    """.trimIndent()
                    path.endsWith("/genre/tv/list") -> """
                        {"genres":[{"id":10759,"name":"Action & Adventure"},{"id":35,"name":"Comedie"},{"id":10767,"name":"Talk"}]}
                    """.trimIndent()
                    path.endsWith("/discover/movie") -> """
                        {"page":1,"total_pages":3,"results":[
                          {"id":101,"title":"Movie 101","release_date":"2025-02-01","vote_average":7.4}
                        ]}
                    """.trimIndent()
                    path.endsWith("/discover/tv") -> """
                        {"page":1,"total_pages":4,"results":[
                          {"id":202,"name":"Show 202","first_air_date":"2025-03-01","vote_average":8.1}
                        ]}
                    """.trimIndent()
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setBody(body)
            }
        }

        val repo = newRepo()
        val settings = CatalogSettings()

        // 1. Cache gol: cachedDiscoverKind trebuie să întoarcă null cu ZERO apeluri de rețea
        assertNull(repo.cachedDiscoverKind(TitleKind.MOVIE, DiscoverFilters(), settings, 1))
        assertNull(repo.cachedDiscoverKind(TitleKind.TV, DiscoverFilters(genreId = 28), settings, 1))
        assertEquals(0, server.requestCount)

        // 2. discoverGenres combină genurile de filme și seriale fără duplicate după nume lowercase
        val mergedGenres = repo.discoverGenres(settings)
        assertEquals(listOf("Action & Adventure", "Acțiune", "Comedie", "Talk"), mergedGenres.map { it.name })
        val requestsAfterGenres = server.requestCount
        assertEquals(2, requestsAfterGenres)

        // 3. Populare cache discover pentru filme și seriale (cu gen comun id=35)
        val filtersWithSharedGenre = DiscoverFilters(genreId = 35)
        val moviesPage = repo.discoverKind(TitleKind.MOVIE, filtersWithSharedGenre, settings, 1)
        val showsPage = repo.discoverKind(TitleKind.TV, filtersWithSharedGenre, settings, 1)
        assertEquals(101L, (moviesPage.results.single() as SearchResult.Title).item.id)
        assertEquals(202L, (showsPage.results.single() as SearchResult.Title).item.id)
        val requestsAfterDiscover = server.requestCount
        assertEquals(4, requestsAfterDiscover)

        // 4. cachedDiscoverKind citește din cache fără NICIUN apel HTTP nou
        val cachedMovies = repo.cachedDiscoverKind(TitleKind.MOVIE, filtersWithSharedGenre, settings, 1)
        val cachedShows = repo.cachedDiscoverKind(TitleKind.TV, filtersWithSharedGenre, settings, 1)
        assertNotNull(cachedMovies)
        assertNotNull(cachedShows)
        assertEquals(101L, (cachedMovies!!.value.results.single() as SearchResult.Title).item.id)
        assertEquals(202L, (cachedShows!!.value.results.single() as SearchResult.Title).item.id)
        assertEquals(requestsAfterDiscover, server.requestCount)

        // 5. Gen exclusiv TV (10767 Talk): cachedDiscoverKind și discoverKind pentru filme întorc pagină goală fără apel discover/movie
        val cachedEmptyMovie = repo.cachedDiscoverKind(TitleKind.MOVIE, DiscoverFilters(genreId = 10767), settings, 1)
        assertNotNull(cachedEmptyMovie)
        assertTrue(cachedEmptyMovie!!.value.results.isEmpty())
        assertEquals(requestsAfterDiscover, server.requestCount)

        val liveEmptyMovie = repo.discoverKind(TitleKind.MOVIE, DiscoverFilters(genreId = 10767), settings, 1)
        assertTrue(liveEmptyMovie.results.isEmpty())
        assertEquals(requestsAfterDiscover, server.requestCount)
    }

    @Test
    fun discoverSnapshotMigratesLegacyJsonCleanly() {
        val legacyJson = """
            {
              "all": { "items": [], "totalPages": 12, "genres": [{"id": 28, "name": "Acțiune"}] },
              "movies": { "items": [], "totalPages": 5, "genres": [{"id": 35, "name": "Comedie"}] },
              "shows": { "items": [], "totalPages": 7 }
            }
        """.trimIndent()
        val decoded = DiscoverSnapshotStore.json.decodeFromString(DiscoverSnapshot.serializer(), legacyJson)
        assertEquals(5, decoded.movies?.totalPages)
        assertEquals(7, decoded.shows?.totalPages)
        assertTrue(decoded.genres.isEmpty())
    }
}
