package ro.ak.vodunify.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverGenreResolver
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.SearchPage
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.SearchType
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.prefs.UiPrefs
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

internal object SearchFilterLogic {
    fun isVoyo(service: DiscoverService?): Boolean =
        service != null && (
            service.serviceId == StreamingService.VOYO.id ||
                (service.name.equals("VOYO", ignoreCase = true) && service.providerIds == StreamingService.VOYO.tmdbProviderIds)
            )

    fun decodeAvailability(entities: List<AvailabilityEntity>): Map<String, List<MarketAvailability>> {
        if (entities.isEmpty()) return emptyMap()
        val grouped = LinkedHashMap<String, MutableList<MarketAvailability>>()
        for (entity in entities) {
            val market = Market.entries.firstOrNull { it.code == entity.market } ?: continue
            val availability = MarketAvailability(
                market = market,
                link = entity.link,
                flatrate = decodeProviders(entity.flatrate),
                free = decodeProviders(entity.free),
                rent = decodeProviders(entity.rent),
                buy = decodeProviders(entity.buy),
            )
            grouped.getOrPut(entity.mediaKey) { mutableListOf() }.add(availability)
        }
        return grouped
    }

    private fun decodeProviders(encoded: String): List<ProviderInfo> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split('|').mapNotNull { token ->
            val sep = token.indexOf(':')
            if (sep <= 0 || sep >= token.lastIndex) return@mapNotNull null
            val id = token.substring(0, sep).trim().toIntOrNull() ?: return@mapNotNull null
            val name = token.substring(sep + 1).trim()
            if (name.isEmpty()) return@mapNotNull null
            ProviderInfo(id = id, name = name, logoUrl = null)
        }
    }

    fun matchesService(availability: List<MarketAvailability>, service: DiscoverService): Boolean {
        val marketAvail = availability.firstOrNull { it.market == service.market } ?: return false
        val providers = marketAvail.flatrate + marketAvail.free
        return providers.any { p ->
            p.id in service.providerIds ||
                (service.serviceId != null && StreamingService.fromProvider(p.id, p.name)?.id == service.serviceId)
        }
    }

    fun matchesFilters(
        item: CatalogItem,
        filters: DiscoverFilters,
        voyoIds: Set<Long>? = null,
        availabilityByKey: Map<String, List<MarketAvailability>>? = null,
    ): Boolean {
        if (!DiscoverGenreResolver.matchesGenre(filters.genreId, item.genreIds, item.kind)) return false
        if (filters.minRating != null && (item.rating == null || item.rating < filters.minRating)) return false
        if (filters.minVotes != null && (item.voteCount == null || item.voteCount < filters.minVotes)) return false
        val y = item.year
        if (filters.period.from != null && (y == null || y < filters.period.from.year)) return false
        if (filters.period.to != null && (y == null || y > filters.period.to.year)) return false
        if (filters.country != null && (item.origin.countries.isNotEmpty() && filters.country !in item.origin.countries)) return false
        if (filters.language != null && item.origin.language != null && !item.origin.language.equals(filters.language, ignoreCase = true)) return false
        val service = filters.service
        if (service != null) {
            if (isVoyo(service)) {
                if (service.market != Market.RO) return false
                if (voyoIds == null || item.id !in voyoIds) return false
            } else if (availabilityByKey != null) {
                val avail = availabilityByKey[item.mediaKey] ?: return false
                if (!matchesService(avail, service)) return false
            }
        }
        return true
    }

    fun applySort(results: List<SearchResult>, sort: DiscoverSort): List<SearchResult> = when (sort) {
        DiscoverSort.TOP_RATED -> results.sortedByDescending { (it as? SearchResult.Title)?.item?.rating ?: 0.0 }
        DiscoverSort.NEWEST -> results.sortedByDescending { (it as? SearchResult.Title)?.item?.year ?: 0 }
        DiscoverSort.MOST_VOTED -> results.sortedByDescending { (it as? SearchResult.Title)?.item?.voteCount ?: 0 }
        DiscoverSort.POPULAR -> results
    }
}

@HiltViewModel
class SearchViewModel private constructor(
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
    playback: PlaybackPreferences,
    private val resolver: TargetResolver,
    private val availabilityDao: AvailabilityDao?,
    @Suppress("UNUSED_PARAMETER") sentinel: Int,
) : ViewModel() {

    @Inject
    constructor(
        catalog: CatalogRepository,
        prefs: CatalogPreferences,
        playback: PlaybackPreferences,
        resolver: TargetResolver,
        availabilityDao: AvailabilityDao,
    ) : this(catalog, prefs, playback, resolver, availabilityDao, 0)

    constructor(
        catalog: CatalogRepository,
        prefs: CatalogPreferences,
        playback: PlaybackPreferences,
        resolver: TargetResolver,
    ) : this(catalog, prefs, playback, resolver, null, 0)

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    val history: StateFlow<List<String>> = UiPrefs.searchHistory

    private var settings = CatalogSettings()
    private var searchJob: Job? = null
    private var moviesJob: Job? = null
    private var showsJob: Job? = null
    private var peopleJob: Job? = null
    private var hydrateJob: Job? = null

    private val availabilityCache = MutableStateFlow<Map<String, List<MarketAvailability>>>(emptyMap())
    @Volatile private var daoAvailability: Map<String, List<MarketAvailability>>? = null
    private var rawMovieTitles: List<SearchResult> = emptyList()
    private var rawShowTitles: List<SearchResult> = emptyList()

    init {
        viewModelScope.launch {
            combine(prefs.settings, playback.settings, resolver.profileVersion) { c, p, _ -> c to p }.collect { (c, p) ->
                settings = c
                val installed = withContext(Dispatchers.IO) {
                    runCatching { resolver.profileApps().keys }.getOrDefault(emptySet())
                }
                val services = StreamingService.active.map { s ->
                    val app = TargetApp.byId(s.appId)
                    DiscoverService(
                        name = s.displayName,
                        providerIds = s.tmdbProviderIds,
                        market = p.marketOf(s),
                        owned = app != null && app in installed,
                        serviceId = s.id,
                    )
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

    fun selectHistoryQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        UiPrefs.addSearchHistory(trimmed)
        _state.update { it.copy(query = trimmed) }
        runSearch(debounce = false)
    }

    fun clearHistory() {
        UiPrefs.clearSearchHistory()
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
        hydrateJob?.cancel()
        rawMovieTitles = emptyList()
        rawShowTitles = emptyList()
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

    fun submit() {
        val q = _state.value.query
        if (q.isNotBlank()) UiPrefs.addSearchHistory(q)
        runSearch(debounce = false)
    }

    private suspend fun ensureDaoAvailability(): Map<String, List<MarketAvailability>> {
        daoAvailability?.let { return it }
        val loaded = withContext(Dispatchers.IO) {
            runCatching { SearchFilterLogic.decodeAvailability(availabilityDao?.recent(5_000).orEmpty()) }
                .getOrDefault(emptyMap())
        }
        daoAvailability = loaded
        return loaded
    }

    private suspend fun currentAvailabilityMap(): Map<String, List<MarketAvailability>> {
        val dao = ensureDaoAvailability()
        val mem = availabilityCache.value
        return if (mem.isEmpty()) dao else dao + mem
    }

    private suspend fun voyoIdsFor(kind: TitleKind, service: DiscoverService?): Set<Long>? {
        if (!SearchFilterLogic.isVoyo(service)) return null
        if (service?.market != Market.RO) return emptySet()
        return runCatching { catalog.voyoIds(kind, page = 1).toSet() }.getOrDefault(emptySet())
    }

    private fun scheduleAvailabilityHydration(
        querySnapshot: String,
        filtersSnapshot: DiscoverFilters,
        candidates: List<CatalogItem>,
    ) {
        val service = filtersSnapshot.service ?: return
        if (querySnapshot.isBlank() || SearchFilterLogic.isVoyo(service)) return
        hydrateJob?.cancel()
        hydrateJob = viewModelScope.launch {
            val known = currentAvailabilityMap()
            val toFetch = candidates
                .filter { it.mediaKey !in known }
                .distinctBy { it.mediaKey }
                .take(MAX_LAZY_AVAILABILITY_HYDRATE)
            if (toFetch.isEmpty()) return@launch
            val gate = Semaphore(4)
            withContext(Dispatchers.IO) {
                coroutineScope {
                    toFetch.map { item ->
                        async {
                            gate.withPermit {
                                val loaded = try {
                                    catalog.watchAvailability(item.kind, item.id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (loaded != null) {
                                    availabilityCache.update { it + (item.mediaKey to loaded) }
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
            val current = _state.value
            if (current.query != querySnapshot || current.filters != filtersSnapshot) return@launch
            val updatedAvail = currentAvailabilityMap()
            val filteredMovies = filterAndSort(rawMovieTitles, filtersSnapshot, voyoIds = null, availabilityByKey = updatedAvail)
            val filteredShows = filterAndSort(rawShowTitles, filtersSnapshot, voyoIds = null, availabilityByKey = updatedAvail)
            _state.update { cur ->
                cur.copy(
                    movies = cur.movies.copy(items = filteredMovies),
                    shows = cur.shows.copy(items = filteredShows),
                )
            }
        }
    }

    private fun filterAndSort(
        results: List<SearchResult>,
        filters: DiscoverFilters,
        voyoIds: Set<Long>?,
        availabilityByKey: Map<String, List<MarketAvailability>>?,
    ): List<SearchResult> {
        val filtered = results.filter { r ->
            when (r) {
                is SearchResult.Title -> SearchFilterLogic.matchesFilters(r.item, filters, voyoIds, availabilityByKey)
                else -> true
            }
        }
        return SearchFilterLogic.applySort(filtered, filters.sort)
    }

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
                    rawMovieTitles = (rawMovieTitles + res.results).distinctBy { resultKey(it) }
                    val voyoIds = voyoIdsFor(TitleKind.MOVIE, s.filters.service)
                    val avail = if (s.filters.service != null && voyoIds == null) currentAvailabilityMap() else null
                    val filtered = filterAndSort(rawMovieTitles, s.filters, voyoIds, avail)
                    scheduleAvailabilityHydration(
                        s.query,
                        s.filters,
                        res.results.filterIsInstance<SearchResult.Title>().map { it.item },
                    )
                    res.copy(results = filtered)
                }
                _state.update { cur ->
                    val combined = if (s.query.isBlank()) {
                        (cur.movies.items + result.results).distinctBy { resultKey(it) }
                    } else {
                        result.results
                    }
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
                    rawShowTitles = (rawShowTitles + res.results).distinctBy { resultKey(it) }
                    val voyoIds = voyoIdsFor(TitleKind.TV, s.filters.service)
                    val avail = if (s.filters.service != null && voyoIds == null) currentAvailabilityMap() else null
                    val filtered = filterAndSort(rawShowTitles, s.filters, voyoIds, avail)
                    scheduleAvailabilityHydration(
                        s.query,
                        s.filters,
                        res.results.filterIsInstance<SearchResult.Title>().map { it.item },
                    )
                    res.copy(results = filtered)
                }
                _state.update { cur ->
                    val combined = if (s.query.isBlank()) {
                        (cur.shows.items + result.results).distinctBy { resultKey(it) }
                    } else {
                        result.results
                    }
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
        hydrateJob?.cancel()

        val s = _state.value
        if (s.isIdle) {
            rawMovieTitles = emptyList()
            rawShowTitles = emptyList()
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
                val needNonVoyoService = q.isNotBlank() && filters.service != null && !SearchFilterLogic.isVoyo(filters.service)
                val availDef = if (needNonVoyoService) async { currentAvailabilityMap() } else null
                val voyoMoviesDef = if (q.isNotBlank() && SearchFilterLogic.isVoyo(filters.service)) {
                    async { voyoIdsFor(TitleKind.MOVIE, filters.service) }
                } else {
                    null
                }
                val voyoShowsDef = if (q.isNotBlank() && SearchFilterLogic.isVoyo(filters.service)) {
                    async { voyoIdsFor(TitleKind.TV, filters.service) }
                } else {
                    null
                }

                val movieDef = async {
                    runCatching {
                        if (q.isBlank()) {
                            rawMovieTitles = emptyList()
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
                            rawMovieTitles = res.results
                            val voyoIds = voyoMoviesDef?.await()
                            val avail = availDef?.await()
                            res.copy(results = filterAndSort(res.results, filters, voyoIds, avail))
                        }
                    }
                }
                val showDef = async {
                    runCatching {
                        if (q.isBlank()) {
                            rawShowTitles = emptyList()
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
                            rawShowTitles = res.results
                            val voyoIds = voyoShowsDef?.await()
                            val avail = availDef?.await()
                            res.copy(results = filterAndSort(res.results, filters, voyoIds, avail))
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

                if (q.isNotBlank() && (mPage != null || sPage != null || pPage != null)) {
                    UiPrefs.addSearchHistory(q)
                }

                _state.update { cur ->
                    cur.copy(
                        movies = mPage?.let { p ->
                            SearchRowState(
                                items = p.results,
                                page = p.page,
                                totalPages = p.totalPages,
                                loading = false,
                                canLoadMore = p.page < p.totalPages && (p.results.isNotEmpty() || rawMovieTitles.isNotEmpty()),
                            )
                        } ?: cur.movies.copy(loading = false, error = movieRes.exceptionOrNull()?.toCatalogError()),
                        shows = sPage?.let { p ->
                            SearchRowState(
                                items = p.results,
                                page = p.page,
                                totalPages = p.totalPages,
                                loading = false,
                                canLoadMore = p.page < p.totalPages && (p.results.isNotEmpty() || rawShowTitles.isNotEmpty()),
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

                if (needNonVoyoService) {
                    val candidates = (rawMovieTitles + rawShowTitles)
                        .filterIsInstance<SearchResult.Title>()
                        .map { it.item }
                    scheduleAvailabilityHydration(q, filters, candidates)
                }
            }
        }
    }

    private fun resultKey(r: SearchResult) = when (r) {
        is SearchResult.Title -> r.item.mediaKey
        is SearchResult.Person -> "person:${r.person.id}"
    }

    private companion object {
        const val MAX_LAZY_AVAILABILITY_HYDRATE = 12
    }
}
