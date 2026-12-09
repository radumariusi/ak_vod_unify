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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverKind
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.ui.components.CatalogError
import ro.ak.vodunify.ui.components.toCatalogError
import javax.inject.Inject

data class DiscoverUiState(
    val filters: DiscoverFilters = DiscoverFilters(),
    val genres: List<Genre> = emptyList(),
    /** Serviciile din registru, fiecare în biblioteca ta (RO / US); cele instalate primele. */
    val services: List<DiscoverService> = emptyList(),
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

/** Descoperă: răsfoirea catalogului TMDb cu filtre (tip, ordine, gen, perioadă, serviciu, notă, țară, limbă). */
@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
    playback: PlaybackPreferences,
    private val resolver: TargetResolver,
    private val snapshotStore: DiscoverSnapshotStore,
) : ViewModel() {

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private var settings = CatalogSettings()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            snapshotStore.load()?.feed(_state.value.filters.kind)?.let { saved ->
                _state.update { current ->
                    if (current.filters != DiscoverFilters(kind = current.filters.kind)) current
                    else current.copy(
                        genres = current.genres.ifEmpty { saved.genres },
                        items = current.items.ifEmpty { saved.items },
                        page = if (current.items.isEmpty() && saved.items.isNotEmpty()) 1 else current.page,
                        totalPages = if (current.items.isEmpty()) saved.totalPages else current.totalPages,
                    )
                }
            }
        }
        viewModelScope.launch {
            combine(prefs.settings, playback.settings, resolver.profileVersion) { c, p, _ -> c to p }.collect { (c, p) ->
                settings = c
                val installed = withContext(Dispatchers.IO) { runCatching { resolver.profileApps().keys }.getOrDefault(emptySet()) }
                val services = StreamingService.active.map { s ->
                    val app = TargetApp.byId(s.appId)
                    DiscoverService(s.displayName, s.tmdbProviderIds, p.marketOf(s), owned = app != null && app in installed)
                }.sortedBy { !it.owned }
                _state.update { it.copy(services = services) }
                loadGenres()
                reload()
            }
        }
    }

    private fun loadGenres() {
        val kind = _state.value.filters.kind
        viewModelScope.launch {
            runCatching { catalog.genresFor(kind, settings) }.onSuccess { g ->
                snapshotStore.saveGenres(kind, g)
                if (_state.value.filters.kind == kind) {
                    _state.update { it.copy(genres = g) }
                }
            }
        }
    }

    fun setKind(kind: DiscoverKind) {
        if (kind == _state.value.filters.kind) return
        // Genurile diferă între filme și seriale; afișăm genurile și instantaneul salvat dacă există.
        val saved = snapshotStore.memory?.feed(kind)
        _state.update {
            it.copy(
                filters = it.filters.copy(kind = kind, genreId = null, excludeGenreId = null),
                genres = saved?.genres.orEmpty(),
            )
        }
        loadGenres()
        reload()
    }

    fun setFilters(change: (DiscoverFilters) -> DiscoverFilters) {
        _state.update { it.copy(filters = change(it.filters)) }
        reload()
    }

    fun reset() = setFilters { DiscoverFilters(kind = it.kind) }

    fun reload() {
        job?.cancel()
        job = viewModelScope.launch { fetch(1, append = false) }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore) return
        job?.cancel()
        job = viewModelScope.launch { fetch(s.page + 1, append = true) }
    }

    private suspend fun fetch(page: Int, append: Boolean) {
        val filters = _state.value.filters
        val isDefault = !append && page == 1 && filters == DiscoverFilters(kind = filters.kind)
        var hasMatchingFallback = false
        if (!append && page == 1) {
            val cached = runCatching { catalog.cachedDiscoverTitles(filters, settings, 1) }.getOrNull()
            if (cached != null) {
                val cachedItems = cached.value.results.filterIsInstance<SearchResult.Title>().map { it.item }
                if (isDefault) snapshotStore.saveFeed(filters.kind, cachedItems, cached.value.totalPages)
                hasMatchingFallback = true
                _state.update {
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
                val saved = if (isDefault) snapshotStore.load()?.feed(filters.kind) else null
                if (saved != null && saved.items.isNotEmpty()) {
                    hasMatchingFallback = true
                    _state.update {
                        it.copy(
                            items = saved.items,
                            genres = it.genres.ifEmpty { saved.genres },
                            page = 1,
                            totalPages = saved.totalPages,
                            loading = false,
                            refreshing = true,
                            error = null,
                            appendError = false,
                        )
                    }
                } else {
                    _state.update {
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
            _state.update { it.copy(loading = true, refreshing = false, error = null, appendError = false) }
        }
        try {
            val r = catalog.discoverTitles(filters, settings, page)
            val items = r.results.filterIsInstance<SearchResult.Title>().map { it.item }
            if (isDefault) snapshotStore.saveFeed(filters.kind, items, r.totalPages)
            _state.update {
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
            _state.update {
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
}
