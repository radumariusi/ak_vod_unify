package ro.ak.vodunify.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverGenreResolver
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.ui.components.CatalogError
import ro.ak.vodunify.ui.components.toCatalogError
import javax.inject.Inject

data class DiscoverRowState(
    val items: List<CatalogItem> = emptyList(),
    val page: Int = 0,
    val totalPages: Int = 0,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val error: CatalogError? = null,
    val appendError: Boolean = false,
) {
    val canLoadMore: Boolean get() = !loading && !refreshing && page in 1 until totalPages
}

data class DiscoverUiState(
    val filters: DiscoverFilters = DiscoverFilters(),
    val genres: List<Genre> = emptyList(),
    /** Serviciile din registru, fiecare în biblioteca ta (RO / US); cele instalate primele. */
    val services: List<DiscoverService> = emptyList(),
    val movies: DiscoverRowState = DiscoverRowState(),
    val shows: DiscoverRowState = DiscoverRowState(),
) {
    val refreshing: Boolean get() = movies.refreshing || shows.refreshing
}

/** Descoperă: 2 rânduri infinite (Filme și Seriale) filtrate după ordine, gen, perioadă, serviciu, notă, voturi, țară, limbă. */
@HiltViewModel
class DiscoverViewModel private constructor(
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
    playback: PlaybackPreferences,
    private val resolver: TargetResolver,
    private val snapshotStore: DiscoverSnapshotStore,
    private val discoverNavigator: DiscoverNavigator?,
    @Suppress("UNUSED_PARAMETER") sentinel: Int,
) : ViewModel() {

    @Inject
    constructor(
        catalog: CatalogRepository,
        prefs: CatalogPreferences,
        playback: PlaybackPreferences,
        resolver: TargetResolver,
        snapshotStore: DiscoverSnapshotStore,
        discoverNavigator: DiscoverNavigator,
    ) : this(catalog, prefs, playback, resolver, snapshotStore, discoverNavigator, 0)

    constructor(
        catalog: CatalogRepository,
        prefs: CatalogPreferences,
        playback: PlaybackPreferences,
        resolver: TargetResolver,
        snapshotStore: DiscoverSnapshotStore,
    ) : this(catalog, prefs, playback, resolver, snapshotStore, null, 0)

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private var settings = CatalogSettings()
    private var moviesJob: Job? = null
    private var showsJob: Job? = null
    private var pendingGenreForMatch: Genre? = null

    init {
        viewModelScope.launch {
            snapshotStore.load()?.let { saved ->
                _state.update { current ->
                    if (current.filters != DiscoverFilters()) current
                    else current.copy(
                        genres = current.genres.ifEmpty { cleanGenres(saved.genres) },
                        movies = current.movies.ifEmptyFromSnapshot(saved.movies),
                        shows = current.shows.ifEmptyFromSnapshot(saved.shows),
                    )
                }
            }
        }
        discoverNavigator?.let { nav ->
            viewModelScope.launch {
                nav.pendingGenre.filterNotNull().collect {
                    val consumed = nav.consumeGenre() ?: return@collect
                    applyPendingGenre(consumed)
                }
            }
        }
        viewModelScope.launch {
            combine(prefs.settings, playback.settings, resolver.profileVersion) { c, p, _ -> c to p }.collect { (c, p) ->
                settings = c
                val installed = withContext(Dispatchers.IO) { runCatching { resolver.profileApps().keys }.getOrDefault(emptySet()) }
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
                reload()
            }
        }
    }

    private fun applyPendingGenre(genre: Genre) {
        pendingGenreForMatch = genre
        val resolvedId = resolveGenreId(genre, _state.value.genres)
        _state.update { it.copy(filters = DiscoverFilters(genreId = resolvedId)) }
        reload()
    }

    private fun DiscoverRowState.ifEmptyFromSnapshot(saved: DiscoverFeedSnapshot?): DiscoverRowState =
        if (items.isEmpty() && saved != null && saved.items.isNotEmpty()) {
            copy(items = saved.items, page = 1, totalPages = saved.totalPages)
        } else {
            this
        }

    private fun cleanGenres(genres: List<Genre>): List<Genre> =
        genres.distinctBy { it.id }.distinctBy { it.name.trim().lowercase() }.sortedBy { it.name }

    private fun loadGenres() {
        viewModelScope.launch {
            runCatching { catalog.discoverGenres(settings) }.onSuccess { raw ->
                val g = cleanGenres(raw)
                snapshotStore.saveGenres(g)
                var shouldReload = false
                _state.update { current ->
                    val pending = pendingGenreForMatch
                    val nextFilters = if (pending != null && current.filters.genreId == pending.id) {
                        val resolvedId = resolveGenreId(pending, g)
                        if (resolvedId != current.filters.genreId) {
                            shouldReload = true
                            current.filters.copy(genreId = resolvedId)
                        } else {
                            current.filters
                        }
                    } else {
                        current.filters
                    }
                    current.copy(genres = g, filters = nextFilters)
                }
                if (shouldReload) reload()
            }
        }
    }

    fun setFilters(change: (DiscoverFilters) -> DiscoverFilters) {
        val next = change(_state.value.filters)
        if (next == _state.value.filters) return
        pendingGenreForMatch = null
        _state.update { it.copy(filters = next) }
        reload()
    }

    fun reset() = setFilters { DiscoverFilters() }

    fun reload() {
        moviesJob?.cancel()
        showsJob?.cancel()
        moviesJob = viewModelScope.launch { fetchKind(TitleKind.MOVIE, page = 1, append = false) }
        showsJob = viewModelScope.launch { fetchKind(TitleKind.TV, page = 1, append = false) }
    }

    fun loadMoreMovies() {
        val s = _state.value.movies
        if (!s.canLoadMore) return
        moviesJob?.cancel()
        moviesJob = viewModelScope.launch { fetchKind(TitleKind.MOVIE, s.page + 1, append = true) }
    }

    fun loadMoreShows() {
        val s = _state.value.shows
        if (!s.canLoadMore) return
        showsJob?.cancel()
        showsJob = viewModelScope.launch { fetchKind(TitleKind.TV, s.page + 1, append = true) }
    }

    fun retryMovies() {
        if (_state.value.movies.appendError) {
            loadMoreMovies()
        } else {
            moviesJob?.cancel()
            moviesJob = viewModelScope.launch { fetchKind(TitleKind.MOVIE, page = 1, append = false) }
        }
    }

    fun retryShows() {
        if (_state.value.shows.appendError) {
            loadMoreShows()
        } else {
            showsJob?.cancel()
            showsJob = viewModelScope.launch { fetchKind(TitleKind.TV, page = 1, append = false) }
        }
    }

    private fun rowOf(state: DiscoverUiState, kind: TitleKind): DiscoverRowState = when (kind) {
        TitleKind.MOVIE -> state.movies
        TitleKind.TV -> state.shows
    }

    private inline fun updateRow(kind: TitleKind, crossinline transform: (DiscoverRowState) -> DiscoverRowState) {
        _state.update { current ->
            when (kind) {
                TitleKind.MOVIE -> current.copy(movies = transform(current.movies))
                TitleKind.TV -> current.copy(shows = transform(current.shows))
            }
        }
    }

    private suspend fun fetchKind(kind: TitleKind, page: Int, append: Boolean) {
        val filters = _state.value.filters
        val isDefault = !append && page == 1 && filters == DiscoverFilters()
        var hasMatchingFallback = false
        if (!append && page == 1) {
            val cached = runCatching { catalog.cachedDiscoverKind(kind, filters, settings, 1) }.getOrNull()
            if (cached != null) {
                val cachedItems = cached.value.results.filterIsInstance<SearchResult.Title>().map { it.item }
                if (isDefault) snapshotStore.saveFeed(kind, cachedItems, cached.value.totalPages)
                hasMatchingFallback = true
                updateRow(kind) {
                    it.copy(
                        items = cachedItems,
                        page = cached.value.page,
                        totalPages = cached.value.totalPages,
                        loading = false,
                        refreshing = !cached.fresh,
                        error = null,
                        appendError = false,
                    )
                }
                if (cached.fresh) return
            } else {
                val saved = if (isDefault) snapshotStore.load()?.feed(kind) else null
                if (saved != null && saved.items.isNotEmpty()) {
                    hasMatchingFallback = true
                    updateRow(kind) {
                        it.copy(
                            items = saved.items,
                            page = 1,
                            totalPages = saved.totalPages,
                            loading = false,
                            refreshing = true,
                            error = null,
                            appendError = false,
                        )
                    }
                } else {
                    updateRow(kind) {
                        // Păstrăm posterele anterioare vizibile cât timp se încarcă noul filtru (fără ecran gol intermitent).
                        it.copy(
                            loading = it.items.isEmpty(),
                            refreshing = it.items.isNotEmpty(),
                            error = null,
                            appendError = false,
                        )
                    }
                }
            }
        } else {
            updateRow(kind) { it.copy(loading = true, refreshing = false, error = null, appendError = false) }
        }
        try {
            val r = catalog.discoverKind(kind, filters, settings, page)
            val items = r.results.filterIsInstance<SearchResult.Title>().map { it.item }
            if (isDefault) snapshotStore.saveFeed(kind, items, r.totalPages)
            updateRow(kind) {
                it.copy(
                    items = if (append) (it.items + items).distinctBy { i -> i.mediaKey } else items,
                    page = r.page,
                    totalPages = r.totalPages,
                    loading = false,
                    refreshing = false,
                    error = null,
                    appendError = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateRow(kind) {
                if (hasMatchingFallback) {
                    it.copy(loading = false, refreshing = false)
                } else {
                    it.copy(
                        items = if (append) it.items else emptyList(),
                        loading = false,
                        refreshing = false,
                        error = e.toCatalogError(),
                        appendError = append,
                    )
                }
            }
        }
    }

    internal companion object {
        fun resolveGenreId(genre: Genre, available: List<Genre>): Int {
            if (available.isEmpty()) return genre.id
            available.firstOrNull { it.id == genre.id }?.let { return it.id }
            available.firstOrNull { it.name.equals(genre.name, ignoreCase = true) }?.let { return it.id }
            val equivalent = DiscoverGenreResolver.equivalentIds(genre.id)
            available.firstOrNull { it.id in equivalent }?.let { return it.id }
            val lower = genre.name.lowercase()
            return available.firstOrNull {
                val n = it.name.lowercase()
                n.contains(lower) || lower.contains(n)
            }?.id ?: genre.id
        }
    }
}
