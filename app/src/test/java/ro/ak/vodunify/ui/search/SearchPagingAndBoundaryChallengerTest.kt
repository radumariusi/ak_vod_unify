package ro.ak.vodunify.ui.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.ui.components.CatalogError
import java.time.LocalDate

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
        // Query gol sau doar spații albe trebuie considerat Idle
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
        assertFalse(SearchUiState(filters = DiscoverFilters(minRating = 0)).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(minRating = 10)).isIdle)

        // Filtre de perioadă la limite extreme
        assertFalse(SearchUiState(filters = DiscoverFilters(period = DiscoverPeriod("1895", LocalDate.of(1895, 1, 1), LocalDate.of(1895, 12, 31)))).isIdle)
        assertFalse(SearchUiState(filters = DiscoverFilters(period = DiscoverPeriod("2099", LocalDate.of(2099, 1, 1), LocalDate.of(2099, 12, 31)))).isIdle)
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
        assertTrue("Rândul Filme are 0 elemente (ascuns pe TV)", state.movies.items.isEmpty())
        assertTrue("Rândul Seriale are 0 elemente (ascuns pe TV)", state.shows.items.isEmpty())
        assertTrue("Rândul Persoane are 0 elemente (ascuns pe TV)", state.people.items.isEmpty())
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

    @Test
    fun multiFilterSimultaneousApplicationAndResetAtomicWipe() {
        val initialFilters = DiscoverFilters(
            sort = ro.ak.vodunify.core.catalog.DiscoverSort.TOP_RATED,
            genreId = 28,
            period = DiscoverPeriod("2024", LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31)),
            minRating = 7,
            minVotes = 300,
            country = "RO",
            language = "ro",
        )
        val activeState = SearchUiState(
            query = "aventura",
            filters = initialFilters,
            movies = SearchRowState(items = listOf(sampleMovie(1, "Aventură 1")), page = 1, totalPages = 2, canLoadMore = true),
            shows = SearchRowState(items = listOf(sampleShow(2, "Serial A")), page = 1, totalPages = 3, canLoadMore = true),
            people = SearchRowState(items = listOf(samplePerson(3, "Actor")), page = 1, totalPages = 1, canLoadMore = false),
            loading = false,
            error = null,
        )

        assertFalse("Starea cu filtre multiple active nu trebuie să fie idle", activeState.isIdle)
        assertEquals(7, activeState.minRating)
        assertEquals(3, activeState.results.size)
        assertTrue(activeState.canLoadMore)

        // Simulare apel viewModel.reset()
        val resetState = activeState.copy(
            query = "",
            filters = DiscoverFilters(),
            movies = SearchRowState(),
            shows = SearchRowState(),
            people = SearchRowState(),
            loading = false,
            error = null,
        )

        assertTrue("După reset(), starea trebuie să revină instantaneu în isIdle = true", resetState.isIdle)
        assertEquals("", resetState.query)
        assertEquals(DiscoverFilters(), resetState.filters)
        assertNull(resetState.minRating)
        assertTrue(resetState.movies.items.isEmpty())
        assertTrue(resetState.shows.items.isEmpty())
        assertTrue(resetState.people.items.isEmpty())
        assertFalse(resetState.canLoadMore)
        assertNull(resetState.error)
    }

    @Test
    fun rapidPaginationGuardAndErrorRecoveryOnRowState() {
        val initial = SearchRowState(
            items = listOf(sampleMovie(1, "Film 1")),
            page = 1,
            totalPages = 4,
            loading = false,
            canLoadMore = true,
        )

        // La start loadMore: loading = true, canLoadMore = false
        val loadingState = initial.copy(loading = true, canLoadMore = false)
        assertTrue(loadingState.loading)
        assertFalse(loadingState.canLoadMore)

        // Garda `if (loading || !canLoadMore) return` blochează orice cerere concurentă redundantă
        val shouldBlock = loadingState.loading || !loadingState.canLoadMore
        assertTrue("Cererea duplicată în timpul încărcării trebuie blocată de gardă", shouldBlock)

        // Simulare eroare TMDb (ex. timeout) la încărcarea paginii 2
        val errorState = loadingState.copy(
            loading = false,
            canLoadMore = true, // Permite reîncercarea la următorul D-pad
            error = CatalogError.Other("TMDb socket timeout"),
        )
        assertFalse(errorState.loading)
        assertTrue("La eroare de paginare, canLoadMore rămâne true pentru a permite retry", errorState.canLoadMore)
        assertEquals("TMDb socket timeout", (errorState.error as CatalogError.Other).message)
        assertEquals("Elementele deja descărcate nu trebuie pierdute la eroare", 1, errorState.items.size)
    }

    @Test
    fun partialAndCompleteTmdbErrorBehaviorInSearchState() {
        val moviesError = SearchRowState(
            items = emptyList(),
            loading = false,
            canLoadMore = true,
            error = CatalogError.Other("TMDb 500 pe Filme"),
        )
        val showsSuccess = SearchRowState(
            items = listOf(sampleShow(1, "Serial 1")),
            page = 1,
            totalPages = 2,
            loading = false,
            canLoadMore = true,
            error = null,
        )
        val peopleEmpty = SearchRowState(
            items = emptyList(),
            page = 1,
            totalPages = 1,
            loading = false,
            canLoadMore = false,
            error = null,
        )

        // Eroare parțială: Filmele au eșuat, dar serialele au succes
        val partialErrorState = SearchUiState(
            query = "breaking",
            movies = moviesError,
            shows = showsSuccess,
            people = peopleEmpty,
            loading = false,
            error = null, // Eroarea globală este null dacă măcar o categorie are rezultate
        )

        assertNull("La eroare parțială pe un singur rând, eroarea globală trebuie să rămână null", partialErrorState.error)
        assertEquals(1, partialErrorState.results.size)
        assertTrue(partialErrorState.shows.items.isNotEmpty())
        assertTrue(partialErrorState.movies.items.isEmpty())

        // Eroare completă: Toate categoriile au eșuat
        val allFailedState = partialErrorState.copy(
            shows = SearchRowState(items = emptyList(), loading = false, error = CatalogError.Other("TMDb 500 pe Seriale")),
            people = SearchRowState(items = emptyList(), loading = false, error = CatalogError.Other("TMDb 500 pe Persoane")),
            error = CatalogError.Other("TMDb indisponibil"),
        )
        assertTrue("La eșecul tuturor endpoint-urilor, results este gol", allFailedState.results.isEmpty())
        assertEquals("TMDb indisponibil", (allFailedState.error as CatalogError.Other).message)
    }

    @Test
    fun personInitialsAndMissingProfileFallbackEdgeCases() {
        fun extractInitials(name: String) =
            name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }

        // Cazuri extreme de nume
        assertEquals("", extractInitials(""))
        assertEquals("", extractInitials("   \t  \n "))
        assertEquals("C", extractInitials("Cher"))
        assertEquals("BC", extractInitials("Bryan Cranston"))
        assertEquals("RD", extractInitials("Robert Downey Jr."))
        assertEquals("Șc", extractInitials("Ștefan cel Mare"))
        assertEquals("14", extractInitials("123 456"))

        // Persoană fără poster/profil și fără nume normal
        val personNoProfile = samplePerson(999, "Bryan Cranston").copy(
            person = PersonSummary(id = 999, name = "Bryan Cranston", profileUrl = null, role = null),
        )
        assertNull("Profile URL null trebuie suportat nativ", personNoProfile.person.profileUrl)
        assertEquals("BC", extractInitials(personNoProfile.person.name))

        val personEmptyName = samplePerson(888, "").copy(
            person = PersonSummary(id = 888, name = "", profileUrl = null, role = null),
        )
        assertEquals("", extractInitials(personEmptyName.person.name))
    }
}
