package ro.ak.vodunify.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchPage
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.SearchType
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.ui.components.CatalogError
import ro.ak.vodunify.ui.components.toCatalogError
import java.time.LocalDate
import javax.inject.Inject

data class SearchRowState(
    val items: List<SearchResult> = emptyList(),
    val page: Int = 1,
    val totalPages: Int = 1,
    val loading: Boolean = false,
    val canLoadMore: Boolean = false,
    val error: CatalogError? = null,
)

data class SearchUiState(
    val query: String = "",
    val filters: DiscoverFilters = DiscoverFilters(),
    val genres: List<Genre> = emptyList(),
    val services: List<DiscoverService> = emptyList(),
    val movies: SearchRowState = SearchRowState(),
    val shows: SearchRowState = SearchRowState(),
    val people: SearchRowState = SearchRowState(),
    val loading: Boolean = false,
    val error: CatalogError? = null,
) {
    val canLoadMore: Boolean get() = movies.canLoadMore || shows.canLoadMore || people.canLoadMore
    val isIdle: Boolean get() = query.isBlank() && filters == DiscoverFilters()
    val results: List<SearchResult> get() = movies.items + shows.items + people.items
    val minRating: Int? get() = filters.minRating
}

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
    playback: PlaybackPreferences,
    private val resolver: TargetResolver,
) : ViewModel() {

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var settings = CatalogSettings()
    private var searchJob: Job? = null
    private var moviesJob: Job? = null
    private var showsJob: Job? = null
    private var peopleJob: Job? = null

    init {
        viewModelScope.launch {
            combine(prefs.settings, playback.settings, resolver.profileVersion) { c, p, _ -> c to p }.collect { (c, p) ->
                settings = c
                val installed = withContext(Dispatchers.IO) {
                    runCatching { resolver.profileApps().keys }.getOrDefault(emptySet())
                }
                val services = StreamingService.active.map { s ->
                    val app = TargetApp.byId(s.appId)
                    DiscoverService(s.displayName, s.tmdbProviderIds, p.marketOf(s), owned = app != null && app in installed)
                }.sortedBy { !it.owned }
                _state.update { it.copy(services = services) }
                loadGenres()
                runSearch(debounce = false)
            }
        }
    }

    private fun loadGenres() {
        viewModelScope.launch {
            runCatching { catalog.discoverGenres(settings) }
                .onSuccess { g -> _state.update { it.copy(genres = g) } }
        }
    }

    fun onQueryChange(query: String) {
        _state.update { it.copy(query = query) }
        runSearch(debounce = true)
    }

    fun setFilters(change: (DiscoverFilters) -> DiscoverFilters) {
        val next = change(_state.value.filters)
        if (next == _state.value.filters) return
        _state.update { it.copy(filters = next) }
        runSearch(debounce = false)
    }

    fun onSortChange(sort: DiscoverSort) = setFilters { it.copy(sort = sort) }
    fun onGenreChange(genreId: Int?) = setFilters { it.copy(genreId = genreId) }
    fun onPeriodChange(period: DiscoverPeriod) = setFilters { it.copy(period = period) }
    fun onServiceChange(service: DiscoverService?) = setFilters { it.copy(service = service) }
    fun onRatingChange(rating: Int?) = setFilters { it.copy(minRating = rating) }
    fun onVotesChange(votes: Int?) = setFilters { it.copy(minVotes = votes) }
    fun onCountryChange(country: String?) = setFilters { it.copy(country = country) }
    fun onLanguageChange(language: String?) = setFilters { it.copy(language = language) }

    fun onYearChange(year: Int?) {
        val period = year?.let { y -> DiscoverPeriod("$y", LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31)) } ?: DiscoverPeriod.ANY
        setFilters { it.copy(period = period) }
    }

    @Suppress("UNUSED_PARAMETER")
    fun onTypeChange(type: SearchType) {
        // Tipul de conținut este acum organizat pe rânduri dedicate (Filme, Seriale, Persoane)
    }

    fun reset() {
        searchJob?.cancel()
        moviesJob?.cancel()
        showsJob?.cancel()
        peopleJob?.cancel()
        _state.update {
            it.copy(
                query = "",
                filters = DiscoverFilters(),
                movies = SearchRowState(),
                shows = SearchRowState(),
                people = SearchRowState(),
                loading = false,
                error = null,
            )
        }
    }

    fun submit() = runSearch(debounce = false)

    fun loadMoreMovies() {
        val s = _state.value
        if (s.movies.loading || !s.movies.canLoadMore) return
        val nextPage = s.movies.page + 1
        _state.update { it.copy(movies = it.movies.copy(loading = true, canLoadMore = false)) }
        moviesJob?.cancel()
        moviesJob = viewModelScope.launch {
            try {
                val result = if (s.query.isBlank()) {
                    catalog.discoverKind(TitleKind.MOVIE, s.filters, settings, page = nextPage)
                } else {
                    val res = catalog.searchMovies(
                        query = s.query,
                        genreId = s.filters.genreId,
                        year = s.filters.period.from?.year?.takeIf { it == s.filters.period.to?.year },
                        minRating = s.filters.minRating,
                        settings = settings,
                        page = nextPage,
                    )
                    val filtered = res.results.filter { r ->
                        when (r) {
                            is SearchResult.Title -> matchesFilters(r.item, s.filters)
                            else -> true
                        }
                    }
                    res.copy(results = applySort(filtered, s.filters.sort))
                }
                _state.update { cur ->
                    val combined = (cur.movies.items + result.results).distinctBy { resultKey(it) }
                    cur.copy(
                        movies = cur.movies.copy(
                            items = combined,
                            page = result.page,
                            totalPages = result.totalPages,
                            loading = false,
                            canLoadMore = result.page < result.totalPages && result.results.isNotEmpty(),
                            error = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { cur ->
                    cur.copy(movies = cur.movies.copy(loading = false, canLoadMore = true, error = e.toCatalogError()))
                }
            }
        }
    }

    fun loadMoreShows() {
        val s = _state.value
        if (s.shows.loading || !s.shows.canLoadMore) return
        val nextPage = s.shows.page + 1
        _state.update { it.copy(shows = it.shows.copy(loading = true, canLoadMore = false)) }
        showsJob?.cancel()
        showsJob = viewModelScope.launch {
            try {
                val result = if (s.query.isBlank()) {
                    catalog.discoverKind(TitleKind.TV, s.filters, settings, page = nextPage)
                } else {
                    val res = catalog.searchShows(
                        query = s.query,
                        genreId = s.filters.genreId,
                        year = s.filters.period.from?.year?.takeIf { it == s.filters.period.to?.year },
                        minRating = s.filters.minRating,
                        settings = settings,
                        page = nextPage,
                    )
                    val filtered = res.results.filter { r ->
                        when (r) {
                            is SearchResult.Title -> matchesFilters(r.item, s.filters)
                            else -> true
                        }
                    }
                    res.copy(results = applySort(filtered, s.filters.sort))
                }
                _state.update { cur ->
                    val combined = (cur.shows.items + result.results).distinctBy { resultKey(it) }
                    cur.copy(
                        shows = cur.shows.copy(
                            items = combined,
                            page = result.page,
                            totalPages = result.totalPages,
                            loading = false,
                            canLoadMore = result.page < result.totalPages && result.results.isNotEmpty(),
                            error = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { cur ->
                    cur.copy(shows = cur.shows.copy(loading = false, canLoadMore = true, error = e.toCatalogError()))
                }
            }
        }
    }

    fun loadMorePeople() {
        val s = _state.value
        if (s.query.isBlank() || s.people.loading || !s.people.canLoadMore) return
        val nextPage = s.people.page + 1
        _state.update { it.copy(people = it.people.copy(loading = true, canLoadMore = false)) }
        peopleJob?.cancel()
        peopleJob = viewModelScope.launch {
            try {
                val result = catalog.searchPeople(
                    query = s.query,
                    settings = settings,
                    page = nextPage,
                )
                _state.update { cur ->
                    val combined = (cur.people.items + result.results).distinctBy { resultKey(it) }
                    cur.copy(
                        people = cur.people.copy(
                            items = combined,
                            page = result.page,
                            totalPages = result.totalPages,
                            loading = false,
                            canLoadMore = result.page < result.totalPages && result.results.isNotEmpty(),
                            error = null,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { cur ->
                    cur.copy(people = cur.people.copy(loading = false, canLoadMore = true, error = e.toCatalogError()))
                }
            }
        }
    }

    fun loadMore(category: String) {
        when (category.lowercase()) {
            "movies", "filme" -> loadMoreMovies()
            "shows", "seriale" -> loadMoreShows()
            "people", "persoane" -> loadMorePeople()
        }
    }

    fun loadMore() {
        val s = _state.value
        when {
            s.movies.canLoadMore -> loadMoreMovies()
            s.shows.canLoadMore -> loadMoreShows()
            s.people.canLoadMore -> loadMorePeople()
        }
    }

    private fun runSearch(debounce: Boolean) {
        searchJob?.cancel()
        moviesJob?.cancel()
        showsJob?.cancel()
        peopleJob?.cancel()

        val s = _state.value
        if (s.isIdle) {
            _state.update {
                it.copy(
                    movies = SearchRowState(),
                    shows = SearchRowState(),
                    people = SearchRowState(),
                    loading = false,
                    error = null,
                )
            }
            return
        }

        searchJob = viewModelScope.launch {
            if (debounce) delay(450)
            _state.update {
                it.copy(
                    loading = true,
                    error = null,
                    movies = it.movies.copy(loading = true),
                    shows = it.shows.copy(loading = true),
                    people = it.people.copy(loading = true),
                )
            }

            supervisorScope {
                val q = s.query
                val filters = s.filters

                val movieDef = async {
                    runCatching {
                        if (q.isBlank()) {
                            catalog.discoverKind(TitleKind.MOVIE, filters, settings, page = 1)
                        } else {
                            val res = catalog.searchMovies(
                                query = q,
                                genreId = filters.genreId,
                                year = filters.period.from?.year?.takeIf { it == filters.period.to?.year },
                                minRating = filters.minRating,
                                settings = settings,
                                page = 1,
                            )
                            val filtered = res.results.filter { r ->
                                when (r) {
                                    is SearchResult.Title -> matchesFilters(r.item, filters)
                                    else -> true
                                }
                            }
                            res.copy(results = applySort(filtered, filters.sort))
                        }
                    }
                }
                val showDef = async {
                    runCatching {
                        if (q.isBlank()) {
                            catalog.discoverKind(TitleKind.TV, filters, settings, page = 1)
                        } else {
                            val res = catalog.searchShows(
                                query = q,
                                genreId = filters.genreId,
                                year = filters.period.from?.year?.takeIf { it == filters.period.to?.year },
                                minRating = filters.minRating,
                                settings = settings,
                                page = 1,
                            )
                            val filtered = res.results.filter { r ->
                                when (r) {
                                    is SearchResult.Title -> matchesFilters(r.item, filters)
                                    else -> true
                                }
                            }
                            res.copy(results = applySort(filtered, filters.sort))
                        }
                    }
                }
                val personDef = async {
                    if (q.isNotBlank()) {
                        runCatching { catalog.searchPeople(q, settings, page = 1) }
                    } else {
                        Result.success(SearchPage(emptyList(), 1, 1))
                    }
                }

                val movieRes = movieDef.await()
                val showRes = showDef.await()
                val personRes = personDef.await()

                val mPage = movieRes.getOrNull()
                val sPage = showRes.getOrNull()
                val pPage = personRes.getOrNull()

                val firstError = listOf(movieRes, showRes, personRes).mapNotNull { it.exceptionOrNull() }.firstOrNull()

                _state.update { cur ->
                    cur.copy(
                        movies = mPage?.let { p ->
                            SearchRowState(
                                items = p.results,
                                page = p.page,
                                totalPages = p.totalPages,
                                loading = false,
                                canLoadMore = p.page < p.totalPages && p.results.isNotEmpty(),
                            )
                        } ?: cur.movies.copy(loading = false, error = movieRes.exceptionOrNull()?.toCatalogError()),
                        shows = sPage?.let { p ->
                            SearchRowState(
                                items = p.results,
                                page = p.page,
                                totalPages = p.totalPages,
                                loading = false,
                                canLoadMore = p.page < p.totalPages && p.results.isNotEmpty(),
                            )
                        } ?: cur.shows.copy(loading = false, error = showRes.exceptionOrNull()?.toCatalogError()),
                        people = pPage?.let { p ->
                            SearchRowState(
                                items = p.results,
                                page = p.page,
                                totalPages = p.totalPages,
                                loading = false,
                                canLoadMore = p.page < p.totalPages && p.results.isNotEmpty(),
                            )
                        } ?: cur.people.copy(loading = false, error = personRes.exceptionOrNull()?.toCatalogError()),
                        loading = false,
                        error = if (mPage == null && sPage == null && pPage == null) firstError?.toCatalogError() else null,
                    )
                }
            }
        }
    }

    private fun matchesFilters(item: CatalogItem, filters: DiscoverFilters): Boolean {
        if (filters.genreId != null && filters.genreId !in item.genreIds) return false
        if (filters.minRating != null && (item.rating == null || item.rating < filters.minRating)) return false
        val y = item.year
        if (filters.period.from != null && (y == null || y < filters.period.from.year)) return false
        if (filters.period.to != null && (y == null || y > filters.period.to.year)) return false
        if (filters.country != null && (item.origin.countries.isNotEmpty() && filters.country !in item.origin.countries)) return false
        if (filters.language != null && item.origin.language != null && !item.origin.language.equals(filters.language, ignoreCase = true)) return false
        return true
    }

    private fun applySort(results: List<SearchResult>, sort: DiscoverSort): List<SearchResult> {
        return when (sort) {
            DiscoverSort.TOP_RATED -> results.sortedByDescending {
                (it as? SearchResult.Title)?.item?.rating ?: 0.0
            }
            DiscoverSort.NEWEST -> results.sortedByDescending {
                (it as? SearchResult.Title)?.item?.year ?: 0
            }
            else -> results
        }
    }

    private fun resultKey(r: SearchResult) = when (r) {
        is SearchResult.Title -> r.item.mediaKey
        is SearchResult.Person -> "person:${r.person.id}"
    }
}
