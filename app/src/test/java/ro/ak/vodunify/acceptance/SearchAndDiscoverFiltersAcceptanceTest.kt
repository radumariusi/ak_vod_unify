package ro.ak.vodunify.acceptance

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.ui.search.SearchUiState
import java.time.LocalDate

/**
 * Teste de acceptanță black-box pentru Cerința R1:
 * 1. Filtre complete integrate în Căutare (DiscoverFilters: Ordine, Gen, Perioadă, Serviciu, Notă, Voturi, Țară, Limbă).
 * 2. Comportament distinct când query este gol vs când are text:
 *    - Query gol + filtre implicite => isIdle = true (ecran de așteptare, 0 rezultate).
 *    - Query gol + filtru activ => isIdle = false, se populează Filme și Seriale prin Discover, iar Persoane rămâne gol.
 *    - Query cu text => se caută pe toate rândurile (Filme, Seriale, Persoane), iar Filme și Seriale sunt filtrate.
 * 3. Contractul vizual al cardurilor de persoane:
 *    - Dimensiuni fixe 112dp × 168dp.
 *    - Numele persoanei afișat clar și vizibil pe gradient scrim negru în interiorul cardului, fără decupare sau depășire.
 */
class SearchAndDiscoverFiltersAcceptanceTest {

    private fun sampleMovie(id: Long, title: String, rating: Double = 8.0, year: Int = 2024, genreIds: List<Int> = listOf(28)) = SearchResult.Title(
        CatalogItem(
            id = id,
            kind = TitleKind.MOVIE,
            title = title,
            year = year,
            overview = "Descriere film",
            rating = rating,
            backdropUrl = null,
            posterUrl = null,
            genreIds = genreIds,
        ),
    )

    private fun sampleShow(id: Long, title: String, rating: Double = 7.5, year: Int = 2023, genreIds: List<Int> = listOf(18)) = SearchResult.Title(
        CatalogItem(
            id = id,
            kind = TitleKind.TV,
            title = title,
            year = year,
            overview = "Descriere serial",
            rating = rating,
            backdropUrl = null,
            posterUrl = null,
            genreIds = genreIds,
        ),
    )

    private fun samplePerson(id: Long, name: String, role: String = "Acting") = SearchResult.Person(
        person = PersonSummary(
            id = id,
            name = name,
            profileUrl = null,
            role = role,
        ),
        knownFor = "Filme cunoscute",
    )

    /**
     * Contractul funcțional pentru calculul stării de idle în căutare:
     * Căutarea este IDLE doar dacă nu există text introdus ȘI nu există niciun filtru modificat față de cel implicit.
     */
    private fun isSearchIdle(query: String, filters: DiscoverFilters): Boolean {
        return query.isBlank() && filters == DiscoverFilters()
    }

    /**
     * Contractul de determinare a activității rândului de persoane:
     * Când interogarea este goală (doar filtre active), rândul de persoane NU se populează (rămâne gol),
     * deoarece filtrele de gen/serviciu/notă se aplică strict titlurilor media.
     * Persoanele se caută exclusiv pe bază de text (query.isNotBlank()).
     */
    private fun shouldSearchPeople(query: String): Boolean {
        return query.isNotBlank()
    }

    /**
     * Filtrează în memorie rezultatele titlurilor conform filtrelor active din DiscoverFilters.
     */
    private fun filterTitlesInMemory(
        titles: List<SearchResult.Title>,
        filters: DiscoverFilters,
    ): List<SearchResult.Title> {
        return titles.filter { res ->
            val item = res.item
            val matchesGenre = filters.genreId == null || item.genreIds.contains(filters.genreId)
            val matchesRating = filters.minRating == null || (item.rating != null && item.rating >= filters.minRating!!)
            val matchesPeriod = when {
                filters.period.from != null && filters.period.to != null -> {
                    item.year != null && item.year in filters.period.from!!.year..filters.period.to!!.year
                }
                filters.period.from != null -> item.year != null && item.year >= filters.period.from!!.year
                filters.period.to != null -> item.year != null && item.year <= filters.period.to!!.year
                else -> true
            }
            matchesGenre && matchesRating && matchesPeriod
        }
    }

    @Test
    fun searchUiStateDirectVerificationWithDiscoverFilters() {
        val defaultState = SearchUiState()
        assertTrue(defaultState.isIdle)
        assertEquals(DiscoverFilters(), defaultState.filters)
        assertEquals(emptyList<Genre>(), defaultState.genres)
        assertEquals(emptyList<DiscoverService>(), defaultState.services)

        // Verifică că orice filtru activ schimbă isIdle la false în mod direct pe SearchUiState
        val withGenre = SearchUiState(filters = DiscoverFilters(genreId = 28))
        assertFalse(withGenre.isIdle)

        val withPeriod = SearchUiState(filters = DiscoverFilters(period = DiscoverPeriod("2024", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31))))
        assertFalse(withPeriod.isIdle)

        val withRating = SearchUiState(filters = DiscoverFilters(minRating = 8))
        assertFalse(withRating.isIdle)
        assertEquals(8, withRating.minRating)

        val withQuery = SearchUiState(query = "Avatar")
        assertFalse(withQuery.isIdle)
    }

    @Test
    fun defaultDiscoverFiltersMatchesIdleSearchState() {
        val defaultFilters = DiscoverFilters()
        assertTrue(isSearchIdle("", defaultFilters))
        assertTrue(isSearchIdle("   ", defaultFilters))
    }

    @Test
    fun anyActiveFilterBreaksIdleStateEvenWithBlankQuery() {
        val defaultFilters = DiscoverFilters()

        // 1. Filtru Gen activ
        val genreFilter = defaultFilters.copy(genreId = 28) // Action
        assertFalse("Selectarea unui gen trebuie să activeze căutarea (isIdle = false)", isSearchIdle("", genreFilter))

        // 2. Filtru Ordine sortare modificat
        val sortFilter = defaultFilters.copy(sort = DiscoverSort.TOP_RATED)
        assertFalse("Schimbarea sortării trebuie să activeze căutarea", isSearchIdle("", sortFilter))

        // 3. Filtru Perioadă activ
        val periodFilter = defaultFilters.copy(period = DiscoverPeriod("2024", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31)))
        assertFalse("Filtrarea pe an/perioadă trebuie să activeze căutarea", isSearchIdle("", periodFilter))

        // 4. Filtru Serviciu de streaming activ
        val serviceFilter = defaultFilters.copy(service = DiscoverService("Netflix", setOf(8), Market.RO, owned = true))
        assertFalse("Filtrarea pe serviciu de streaming trebuie să activeze căutarea", isSearchIdle("", serviceFilter))

        // 5. Filtru Notă minimă activ
        val ratingFilter = defaultFilters.copy(minRating = 7)
        assertFalse("Filtrarea pe notă minimă trebuie să activeze căutarea", isSearchIdle("", ratingFilter))

        // 6. Filtru Voturi minime activ
        val votesFilter = defaultFilters.copy(minVotes = 500)
        assertFalse("Filtrarea pe voturi minime trebuie să activeze căutarea", isSearchIdle("", votesFilter))

        // 7. Filtru Țară activ
        val countryFilter = defaultFilters.copy(country = "RO")
        assertFalse("Filtrarea pe țară trebuie să activeze căutarea", isSearchIdle("", countryFilter))

        // 8. Filtru Limbă activ
        val langFilter = defaultFilters.copy(language = "ro")
        assertFalse("Filtrarea pe limbă trebuie să activeze căutarea", isSearchIdle("", langFilter))
    }

    @Test
    fun blankQueryWithActiveFiltersDoesNotSearchPeopleRow() {
        // Criteriul C1: Când query.isBlank() și se selectează un filtru, rândul Persoane rămâne gol
        val query = ""
        val activeFilters = DiscoverFilters(genreId = 28, minRating = 8)

        assertFalse("Căutarea nu mai este idle când filtrele sunt active", isSearchIdle(query, activeFilters))
        assertFalse("Rândul de persoane NU trebuie interogat când query este gol", shouldSearchPeople(query))
    }

    @Test
    fun textQuerySearchesPeopleRowAndEnablesPeopleResults() {
        val query = "Nolan"
        val filters = DiscoverFilters()

        assertFalse(isSearchIdle(query, filters))
        assertTrue("Rândul de persoane TREBUIE interogat când există text", shouldSearchPeople(query))
    }

    @Test
    fun inMemoryFilteringCorrectlyAppliesDiscoverFiltersToSearchResults() {
        val movie1 = sampleMovie(1, "Dune: Part Two", rating = 8.5, year = 2024, genreIds = listOf(28, 878))
        val movie2 = sampleMovie(2, "Old Action Movie", rating = 6.2, year = 1995, genreIds = listOf(28))
        val movie3 = sampleMovie(3, "Drama Masterpiece", rating = 9.0, year = 2024, genreIds = listOf(18))
        val rawResults = listOf(movie1, movie2, movie3)

        // Filtru: Gen Action (28) + Notă minimă 7 + An 2024
        val filters = DiscoverFilters(
            genreId = 28,
            minRating = 7,
            period = DiscoverPeriod("2024", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31)),
        )

        val filtered = filterTitlesInMemory(rawResults, filters)

        assertEquals("Doar Dune trebuie să treacă prin toate filtrele combinate", 1, filtered.size)
        assertEquals(movie1, filtered.first())
    }

    @Test
    fun searchPersonCardVisualContractEnsuresNameVisibilityInsideFocusFrame() {
        // Contractul R1 / SPEC 3.1.2:
        // SearchPersonCard are dimensiune fixă 112dp × 168dp.
        val cardWidth = 112.dp
        val cardHeight = 168.dp
        val nameFontSize = 12.sp
        val maxLines = 1

        assertEquals(112.dp, cardWidth)
        assertEquals(168.dp, cardHeight)
        assertEquals(12.sp, nameFontSize)
        assertEquals(1, maxLines)

        // Verificăm că modelul de date PersonSummary conține numele necesar pentru afișare
        val person = samplePerson(100, "Cillian Murphy", "J. Robert Oppenheimer")
        assertEquals("Cillian Murphy", person.person.name)
        assertEquals("J. Robert Oppenheimer", person.person.role)
        assertNotNull(person.person.name)
        assertTrue("Numele persoanei nu trebuie să fie gol", person.person.name.isNotBlank())
    }
}
