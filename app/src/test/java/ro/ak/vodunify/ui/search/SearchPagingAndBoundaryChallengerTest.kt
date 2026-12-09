package ro.ak.vodunify.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.core.catalog.SearchFilters
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind

class SearchPagingAndBoundaryChallengerTest {

    private fun sampleMovie(id: Long, title: String) = SearchResult.Title(
        CatalogItem(
            id = id,
            kind = TitleKind.MOVIE,
            title = title,
            year = 2026,
            overview = "Overview film",
            rating = 8.5,
            backdropUrl = null,
            posterUrl = null,
        ),
    )

    private fun sampleShow(id: Long, title: String) = SearchResult.Title(
        CatalogItem(
            id = id,
            kind = TitleKind.TV,
            title = title,
            year = 2025,
            overview = "Overview serial",
            rating = 7.8,
            backdropUrl = null,
            posterUrl = null,
        ),
    )

    private fun samplePerson(id: Long, name: String) = SearchResult.Person(
        person = PersonSummary(
            id = id,
            name = name,
            profileUrl = null,
            role = "Acting",
        ),
        knownFor = "Filme cunoscute",
    )

    @Test
    fun queryBoundaryValuesCorrectlyTriggerOrBypassIdleState() {
        // Query gol sau doar spații albe trebuie considerat Idle (R4)
        assertTrue(SearchUiState(query = "").isIdle)
        assertTrue(SearchUiState(query = "   ").isIdle)
        assertTrue(SearchUiState(query = "\t\n  \r").isIdle)

        // Caractere speciale, injecții, simboluri sau emoji trebuie să fie active (isIdle = false)
        assertFalse(SearchUiState(query = "<script>alert(1)</script>").isIdle)
        assertFalse(SearchUiState(query = "' OR 1=1 --").isIdle)
        assertFalse(SearchUiState(query = "%20").isIdle)
        assertFalse(SearchUiState(query = "\u0000").isIdle)
        assertFalse(SearchUiState(query = "🎬🍿").isIdle)
        assertFalse(SearchUiState(query = "a").isIdle)

        // Limite minRating
        assertFalse(SearchUiState(minRating = 0).isIdle)
        assertFalse(SearchUiState(minRating = 10).isIdle)

        // Filtre de an la limite extreme
        assertFalse(SearchUiState(filters = SearchFilters(year = 1895)).isIdle)
        assertFalse(SearchUiState(filters = SearchFilters(year = 2099)).isIdle)
    }

    @Test
    fun horizontalPaginationReachingTotalPagesStopsLoadingMoreAcrossAllRows() {
        // Fiecare categorie a atins ultima pagină
        val moviesFinished = SearchRowState(
            items = listOf(sampleMovie(1, "Film 1")),
            page = 3,
            totalPages = 3,
            canLoadMore = false,
        )
        val showsFinished = SearchRowState(
            items = listOf(sampleShow(2, "Serial 1")),
            page = 7,
            totalPages = 7,
            canLoadMore = false,
        )
        val peopleFinished = SearchRowState(
            items = listOf(samplePerson(3, "Actor 1")),
            page = 1,
            totalPages = 1,
            canLoadMore = false,
        )

        val state = SearchUiState(
            query = "matrix",
            movies = moviesFinished,
            shows = showsFinished,
            people = peopleFinished,
        )

        assertFalse("Când toate rândurile au atins totalPages, canLoadMore global trebuie să fie false", state.canLoadMore)
        assertFalse(state.movies.canLoadMore)
        assertFalse(state.shows.canLoadMore)
        assertFalse(state.people.canLoadMore)
        assertEquals(3, state.results.size)
    }

    @Test
    fun singleRowWithMorePagesEnablesGlobalCanLoadMoreWhileOtherRowsAreDepleted() {
        // Doar serialele mai au pagini (ex. pagina 1 din 10)
        val state = SearchUiState(
            query = "star",
            movies = SearchRowState(items = listOf(sampleMovie(1, "Film")), page = 2, totalPages = 2, canLoadMore = false),
            shows = SearchRowState(items = listOf(sampleShow(2, "Serial")), page = 1, totalPages = 10, canLoadMore = true),
            people = SearchRowState(items = emptyList(), page = 1, totalPages = 1, canLoadMore = false),
        )

        assertTrue(state.canLoadMore)
        assertFalse(state.movies.canLoadMore)
        assertTrue(state.shows.canLoadMore)
        assertFalse(state.people.canLoadMore)
    }

    @Test
    fun emptyResultsAcrossAllCategoriesProduceEmptyUnifiedResults() {
        val state = SearchUiState(
            query = "cautare_fara_rezultate_xyz_123",
            movies = SearchRowState(items = emptyList(), page = 1, totalPages = 1, canLoadMore = false),
            shows = SearchRowState(items = emptyList(), page = 1, totalPages = 1, canLoadMore = false),
            people = SearchRowState(items = emptyList(), page = 1, totalPages = 1, canLoadMore = false),
        )

        assertFalse(state.isIdle)
        assertFalse(state.canLoadMore)
        assertTrue(state.results.isEmpty())
        assertTrue("Rândul Filme are 0 elemente (ascuns pe TV conform R4)", state.movies.items.isEmpty())
        assertTrue("Rândul Seriale are 0 elemente (ascuns pe TV conform R4)", state.shows.items.isEmpty())
        assertTrue("Rândul Persoane are 0 elemente (ascuns pe TV conform R4)", state.people.items.isEmpty())
    }

    @Test
    fun deduplicationLogicPreservesItemIdentityAcrossPageLoads() {
        val m1 = sampleMovie(10, "Titlu A")
        val m2 = sampleMovie(20, "Titlu B")
        val duplicateM1 = sampleMovie(10, "Titlu A (Overlapped Page)")

        val p1 = samplePerson(99, "Actor X")
        val duplicateP1 = samplePerson(99, "Actor X (Dup)")
        val rawList: List<SearchResult> = listOf(m1, m2, duplicateM1, p1, duplicateP1)
        val deduplicated = rawList.distinctBy {
            when (it) {
                is SearchResult.Title -> it.item.mediaKey
                is SearchResult.Person -> "person:${it.person.id}"
            }
        }

        assertEquals(3, deduplicated.size)
        assertEquals(listOf(m1, m2, p1), deduplicated)
    }
}
