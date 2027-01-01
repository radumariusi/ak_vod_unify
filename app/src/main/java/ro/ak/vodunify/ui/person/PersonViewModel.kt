package ro.ak.vodunify.ui.person

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.PersonDetails
import ro.ak.vodunify.core.catalog.PersonEnrichment
import ro.ak.vodunify.core.catalog.PersonMediaEnricher
import ro.ak.vodunify.core.catalog.PersonPhoto
import ro.ak.vodunify.core.catalog.mergePersonPhotos
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.loadCatching
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PersonViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
    private val enricher: PersonMediaEnricher,
) : ViewModel() {
    private val id: Long = savedState.get<Long>("id") ?: 0L
    private val reload = MutableStateFlow(0)

    val state: StateFlow<LoadState<PersonDetails>> = combine(prefs.settings, reload) { s, _ -> s }
        .flatMapLatest { s ->
            flow {
                val cached = runCatching { catalog.cachedPerson(id, s) }.getOrNull()
                if (cached != null) {
                    emit(LoadState.Data(cached.value))
                    if (cached.fresh) return@flow
                } else {
                    emit(LoadState.Loading)
                }
                val loaded = loadCatching { catalog.person(id, s) }
                if (loaded is LoadState.Data || cached == null) emit(loaded)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    private val _enrichment = MutableStateFlow<PersonEnrichment?>(null)
    val enrichment: StateFlow<PersonEnrichment?> = _enrichment.asStateFlow()

    private val _taggedPhotos = MutableStateFlow<List<PersonPhoto>>(emptyList())
    private val _galleryLoading = MutableStateFlow(false)
    val galleryLoading: StateFlow<Boolean> = _galleryLoading.asStateFlow()

    val galleryPhotos: StateFlow<List<PersonPhoto>> = combine(state, _enrichment, _taggedPhotos) { st, enr, tagged ->
        val person = (st as? LoadState.Data)?.value ?: return@combine emptyList()
        mergePersonPhotos(
            commonsDated = enr?.datedPhotos.orEmpty(),
            tmdbProfiles = person.photos,
            tmdbTagged = tagged,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var enrichedForId: Long? = null

    init {
        viewModelScope.launch {
            state
                .map { (it as? LoadState.Data)?.value }
                .distinctUntilChanged { a, b -> a?.id == b?.id && a?.wikidataId == b?.wikidataId }
                .collect { person ->
                    if (person == null || enrichedForId == person.id) return@collect
                    enrichedForId = person.id
                    _galleryLoading.value = true
                    try {
                        val enrDeferred = async(Dispatchers.IO) {
                            runCatching { enricher.enrich(person) }.getOrDefault(PersonEnrichment())
                        }
                        val taggedDeferred = async(Dispatchers.IO) {
                            runCatching { catalog.personTaggedPhotos(person.id) }.getOrDefault(emptyList())
                        }
                        val enr = enrDeferred.await()
                        _enrichment.value = enr
                        if (enr.datedPhotos.size < 6) {
                            _taggedPhotos.value = taggedDeferred.await()
                        } else {
                            taggedDeferred.cancel()
                        }
                    } finally {
                        _galleryLoading.value = false
                    }
                }
        }
    }

    fun retry() {
        enrichedForId = null
        reload.value++
    }
}
