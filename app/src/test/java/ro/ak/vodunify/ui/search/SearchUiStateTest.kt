package ro.ak.vodunify.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.prefs.Market
import java.time.LocalDate

class SearchUiStateTest {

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
    fun defaultStateIsIdleWithEmptyIndependentRows() {
        val state = SearchUiState()

        assertTrue(state.isIdle)
        assertFalse(state.canLoadMore)
        assertFalse(state.loading)
        assertNull(state.error)
        assertTrue(state.results.isEmpty())
        assertNull(state.minRating)

        assertEquals(1, state.movies.page)
        assertEquals(1, state.movies.totalPages)
        assertFalse(state.movies.canLoadMore)
        assertFalse(state.movies.loading)
        assertTrue(state.movies.items.isEmpty())

        assertEquals(1, state.shows.page)
        assertEquals(1, state.shows.totalPages)
        assertFalse(state.shows.canLoadMore)
        assertTrue(state.shows.items.isEmpty())

        assertEquals(1, state.people.page)
        assertEquals(1, state.people.totalPages)
        assertFalse(state.people.canLoadMore)
        assertTrue(state.people.items.isEmpty())
    }

    @Test
    fun isIdleReturnsFalseWhenAnyFilterOrRatingOrQueryIsSet() {
        assertFalse(SearchUiState(query = "dune").isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(genreId = 28)).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(period = DiscoverPeriod("2024", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31)))).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(minRating = 7)).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(minVotes = 500)).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(sort = DiscoverSort.TOP_RATED)).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(country = "RO")).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(language = "ro")).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(service = DiscoverService("Netflix", setOf(8), Market.RO, true))).isIdle)
    }

    @Test
    fun minRatingPropertyDelegatesToFilters() {
        val state = SearchUiState(filters = DiscoverFilters(minRating = 8))
        assertEquals(8, state.minRating)
    }

    @Test
    fun independentCategoryPaginationStatesCalculateCorrectly() {
        // Categoria Filme are mai multe pagini (page 1 din 5)
        val moviesState = SearchRowState(
            items = listOf(sampleMovie(1, "Film 1")),
            page = 1,
            totalPages = 5,
            canLoadMore = true,
        )

        // Categoria Seriale a ajuns la capăt (page 2 din 2)
        val showsState = SearchRowState(
            items = listOf(sampleShow(10, "Serial 1")),
            page = 2,
            totalPages = 2,
            canLoadMore = false,
        )

        // Categoria Persoane este goală (0 rezultate)
        val peopleState = SearchRowState(
            items = emptyList(),
            page = 1,
            totalPages = 1,
            canLoadMore = false,
        )

        val state = SearchUiState(
            query = "test",
            movies = moviesState,
            shows = showsState,
            people = peopleState,
        )

        // canLoadMore global este true dacă cel puțin o categorie mai are pagini
        assertTrue(state.canLoadMore)
        assertTrue(state.movies.canLoadMore)
        assertFalse(state.shows.canLoadMore)
        assertFalse(state.people.canLoadMore)

        // Rândurile goale sunt identificate pentru ascundere pe TV
        assertTrue("Rândul de persoane fără rezultate trebuie să fie empty pentru ascundere pe TV", state.people.items.isEmpty())
        assertEquals(1, state.movies.items.size)
        assertEquals(1, state.shows.items.size)

        // results cumulează toate categoriile
        assertEquals(2, state.results.size)
    }

    @Test
    fun resultsConcatenatesItemsInDeterministicOrder() {
        val m = sampleMovie(1, "Film")
        val s = sampleShow(2, "Serial")
        val p = samplePerson(3, "Actor")

        val state = SearchUiState(
            movies = SearchRowState(items = listOf(m)),
            shows = SearchRowState(items = listOf(s)),
            people = SearchRowState(items = listOf(p)),
        )

        assertEquals(listOf(m, s, p), state.results)
    }
}
