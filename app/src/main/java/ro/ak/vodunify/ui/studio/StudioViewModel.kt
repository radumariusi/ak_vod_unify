package ro.ak.vodunify.ui.studio

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.StudioDetails
import ro.ak.vodunify.core.catalog.StudioKind
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.loadCatching
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class StudioViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
) : ViewModel() {
    data class RowPaging(
        val items: List<CatalogItem> = emptyList(),
        val nextPage: Int = 2,
        val hasMore: Boolean = false,
        val loading: Boolean = false,
    )

    private val kind: StudioKind = StudioKind.fromPath(savedState.get<String>("kind")) ?: StudioKind.COMPANY
    private val id: Long = savedState.get<Long>("id") ?: 0L
    private val reload = MutableStateFlow(0)
    @Volatile private var currentSettings = CatalogSettings()

    private val _moviesPaging = MutableStateFlow(RowPaging())
    val moviesPaging: StateFlow<RowPaging> = _moviesPaging.asStateFlow()

    private val _showsPaging = MutableStateFlow(RowPaging())
    val showsPaging: StateFlow<RowPaging> = _showsPaging.asStateFlow()

    val state: StateFlow<LoadState<StudioDetails>> = combine(prefs.settings, reload) { s, _ -> s }
        .flatMapLatest { s ->
            currentSettings = s
            flow {
                val cached = runCatching { catalog.cachedStudio(kind, id, s) }.getOrNull()
                if (cached != null) {
                    _moviesPaging.value = RowPaging(cached.value.movies, nextPage = 2, hasMore = cached.value.moviesHasMore)
                    _showsPaging.value = RowPaging(cached.value.shows, nextPage = 2, hasMore = cached.value.showsHasMore)
                    emit(LoadState.Data(cached.value))
                    if (cached.fresh) return@flow
                } else {
                    emit(LoadState.Loading)
                }
                val loaded = loadCatching { catalog.studio(kind, id, s) }
                if (loaded is LoadState.Data) {
                    _moviesPaging.value = RowPaging(loaded.value.movies, nextPage = 2, hasMore = loaded.value.moviesHasMore)
                    _showsPaging.value = RowPaging(loaded.value.shows, nextPage = 2, hasMore = loaded.value.showsHasMore)
                    emit(loaded)
                } else if (cached == null) {
                    emit(loaded)
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    fun loadMoreMovies() = loadMore(TitleKind.MOVIE, _moviesPaging)

    fun loadMoreShows() = loadMore(TitleKind.TV, _showsPaging)

    private fun loadMore(titleKind: TitleKind, flow: MutableStateFlow<RowPaging>) {
        val current = flow.value
        if (!current.hasMore || current.loading) return
        flow.update { it.copy(loading = true) }
        val s = currentSettings
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { catalog.studioPage(kind, id, titleKind, s, current.nextPage) }
                flow.update { prev ->
                    val seen = prev.items.mapTo(HashSet()) { it.mediaKey }
                    prev.copy(
                        items = prev.items + page.items.filter { seen.add(it.mediaKey) },
                        nextPage = prev.nextPage + 1,
                        hasMore = page.hasMore,
                        loading = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                flow.update { it.copy(loading = false) }
            }
        }
    }

    fun retry() {
        reload.value++
    }
}
