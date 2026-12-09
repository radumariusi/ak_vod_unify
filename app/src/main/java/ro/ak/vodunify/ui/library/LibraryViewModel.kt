package ro.ak.vodunify.ui.library

import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import ro.ak.vodunify.core.tracking.HiddenTitles
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import ro.ak.vodunify.core.backup.GoogleAuth
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.LibraryLayout
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.reconcile.LibraryEntry
import ro.ak.vodunify.core.sync.DriveSyncRepository
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.core.tracking.SeriesSummary
import ro.ak.vodunify.core.tracking.SyncStatus
import ro.ak.vodunify.core.tracking.TrackingRepository
import javax.inject.Inject

@kotlinx.serialization.Serializable
data class LibraryUiState(
    val loading: Boolean = true,
    val connected: Boolean = false,
    val filter: LibraryFilter = LibraryFilter(),
    val sources: List<SourceOption> = emptyList(),
    @kotlinx.serialization.Transient val counts: Map<String?, Int> = emptyMap(),
    val items: List<LibraryItem> = emptyList(),
    val total: Int = 0,
    /** Aspectul ales în Setări → Interfață. */
    val layout: LibraryLayout = LibraryLayout.ROWS,
    /** La aspectul pe rânduri: câte un rând pe categorie și tip. */
    val rows: List<LibraryRow> = emptyList(),
    val hasMore: Boolean = false,
)

/** Un rând din Lista mea (aspectul pe rânduri). */
@kotlinx.serialization.Serializable
data class LibraryRow(
    val title: String,
    val items: List<LibraryItem>,
    val hasMore: Boolean = false,
) {
    val key: String get() = title.substringBefore(" (")
}

/** Lista mea: tot ce știe baza locală (AK Scrobbler, importuri; plus trackerii externi când sunt activi), reconciliat. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val tracking: TrackingRepository,
    private val catalog: CatalogRepository,
    prefs: CatalogPreferences,
    private val snapshots: LibrarySnapshotStore,
    private val driveSync: DriveSyncRepository,
    googleAuth: GoogleAuth,
) : ViewModel() {
    val driveConnected: StateFlow<Boolean> = googleAuth.connected
    val driveSyncBusy: StateFlow<Boolean> = driveSync.busy

    private val filter = MutableStateFlow(LibraryFilter())
    private val rowLimits = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val gridLimit = MutableStateFlow(GRID_ITEMS)
    private val manualRefreshTick = MutableStateFlow(0L)
    private val _localSyncBusy = MutableStateFlow(false)
    val localSyncBusy: StateFlow<Boolean> = _localSyncBusy.asStateFlow()
    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()
    private val names = tracking.trackers.associate { it.id to it.displayName } +
        ro.ak.vodunify.core.imports.ImportSources.labels +
        (ro.ak.vodunify.core.publish.LOCAL_SOURCE to LOCAL_LABEL)

    /** S-a calculat deja starea reală (atunci instantaneul de pe disc nu mai contează). */
    @Volatile private var computed = false

    private val snapshotsToSave = MutableSharedFlow<LibraryUiState>(replay = 1)
    private val settingsAndRefresh = combine(
        prefs.settings,
        flow {
            while (true) {
                emit(System.currentTimeMillis())
                delay(30 * 60_000L)
            }
        },
        manualRefreshTick,
    ) { settings, _, _ -> settings }

    private val fresh = combine(
        tracking.reconciled,
        combine(filter, UiPrefs.libraryLayout, tracking.hiddenTitles) { f, l, h -> Triple(f, l, h) },
        if (ExternalTrackers.ENABLED) tracking.anyConnected else flowOf(true),
        settingsAndRefresh,
        combine(rowLimits, gridLimit) { r, g -> r to g },
    ) { view, flh, connected, settings, limits ->
        Input(view.library, view.series, flh.first, connected, settings, flh.second, flh.third, limits.first, limits.second)
    }
        .debounce { if (computed) 250L else 0L }
        .transformLatest { raw ->
            if (!computed) seedArtFromSnapshot(snapshots.memory, raw.settings.apiLanguage)
            val initial = show(raw)
            val missing = if (!catalog.isConfigured) emptyList() else {
                val shown = buildList {
                    if (initial.rows.isNotEmpty()) {
                        val maxHead = 10
                        for (i in 0 until maxHead) {
                            for (row in initial.rows) {
                                val item = row.items.getOrNull(i) ?: continue
                                item.tmdbId?.let { add(ArtKey(item.kind, it, raw.settings.apiLanguage)) }
                            }
                        }
                        for (row in initial.rows) {
                            row.items.drop(maxHead).forEach { item ->
                                item.tmdbId?.let { add(ArtKey(item.kind, it, raw.settings.apiLanguage)) }
                            }
                        }
                    } else {
                        initial.items.forEach { item ->
                            item.tmdbId?.let { add(ArtKey(item.kind, it, raw.settings.apiLanguage)) }
                        }
                    }
                }
                val series = raw.series.mapNotNull { (key, entry) ->
                    entry.tmdbId?.takeUnless { HiddenTitles.isHidden(raw.hidden, key, entry.lastAt) }
                        ?.let { ArtKey(TitleKind.TV, it, raw.settings.apiLanguage) }
                }
                val ratingBackfill = if (raw.filter.sort == LibrarySort.RATING) {
                    raw.entries.take(500).mapNotNull { e ->
                        e.ref.tmdbId?.takeUnless { HiddenTitles.isHidden(raw.hidden, e.titleKey, e.lastActivityAt) }
                            ?.let { ArtKey(if (e.ref.type == "MOVIE") TitleKind.MOVIE else TitleKind.TV, it, raw.settings.apiLanguage) }
                    }
                } else {
                    emptyList()
                }
                (shown + series + ratingBackfill).distinct().filterNot { artCache[it]?.isFresh() == true }
            }
            val holdingDiskSnapshot = !computed && snapshots.memory != null && missing.isNotEmpty()
            if (!holdingDiskSnapshot) {
                emit(initial)
            }
            if (catalog.isConfigured && missing.isNotEmpty()) {
                val head = missing.take(72)
                val tail = missing.drop(72)
                val headChanged = coroutineScope { head.map { key -> async { refreshArt(key, raw.settings) } }.awaitAll() }.any { it }
                if (headChanged || holdingDiskSnapshot) emit(show(raw))
                if (tail.isNotEmpty()) {
                    tail.chunked(24).forEach { batch ->
                        val changed = coroutineScope { batch.map { key -> async { refreshArt(key, raw.settings) } }.awaitAll() }.any { it }
                        if (changed) emit(show(raw))
                    }
                }
            } else if (holdingDiskSnapshot) {
                emit(initial)
            }
        }
        .distinctUntilChanged()
        .onEach { state ->
            computed = true
            if (state.filter == LibraryFilter() && rowLimits.value.isEmpty() && gridLimit.value == GRID_ITEMS) {
                snapshotsToSave.tryEmit(state)
            }
        }
        .flowOn(Dispatchers.Default)

    private fun show(raw: Input): LibraryUiState {
        val totals = raw.series.mapNotNull { (key, series) ->
            art(TitleKind.TV, series.tmdbId, raw.settings)?.episodeCount?.let { key to it }
        }.toMap()
        val input = raw.copy(
            entries = LibraryLogic.mergeSeries(raw.entries, raw.series, totals)
                .filterNot { HiddenTitles.isHidden(raw.hidden, it.titleKey, it.lastActivityAt) },
        )
        fun entryKind(e: LibraryEntry) = if (e.ref.type == "MOVIE") TitleKind.MOVIE else TitleKind.TV
        val titleOf: (LibraryEntry) -> String = { e ->
            art(entryKind(e), e.ref.tmdbId, input.settings)?.title ?: e.ref.title.ifBlank { "Titlu necunoscut" }
        }
        val ratingOf: (LibraryEntry) -> Double? = { e ->
            art(entryKind(e), e.ref.tmdbId, input.settings)?.rating
        }
        fun toItems(list: List<LibraryEntry>, tab: LibraryTab): List<LibraryItem> = list.map { e ->
            val kind = entryKind(e)
            val art = art(kind, e.ref.tmdbId, input.settings)
            val series = input.series[e.titleKey]?.takeIf { kind == TitleKind.TV && e.resume == null }
            val total = totals[e.titleKey]
            val stage = LibraryLogic.posterStage(e)
            val seriesProgress = if (series != null && total != null && total > 0) minOf(1f, series.watched.toFloat() / total) else null
            LibraryItem(
                key = e.titleKey,
                kind = kind,
                tmdbId = e.ref.tmdbId,
                title = art?.title ?: e.ref.title.ifBlank { "Titlu necunoscut" },
                subtitle = series?.let { LibraryLogic.seriesLabel(it, total, stage) } ?: LibraryLogic.subtitle(e, tab),
                posterUrl = art?.posterUrl,
                progress = seriesProgress ?: LibraryLogic.progress(e, tab),
                showsProgress = seriesProgress != null || LibraryLogic.showsProgress(e, tab),
                sources = e.sources.sorted().map { names[it] ?: it },
                posterStage = stage,
                rating = art?.rating,
                backdropUrl = art?.backdropUrl,
            )
        }
        val filtered = LibraryLogic.sort(
            LibraryLogic.filter(input.entries, input.filter),
            input.filter.sort,
            titleOf,
            ratingOf,
        )
        val rows = if (input.layout == LibraryLayout.ROWS) {
            // Câte un rând pe categorie și tip, ca în Acasă, cu încărcare progresivă pe măsură ce derulezi.
            LibraryTab.visible.filter { it != LibraryTab.ALL }.flatMap { tab ->
                val inTab = LibraryLogic.filter(input.entries, LibraryFilter(tab, null))
                listOf(TitleKind.MOVIE to "Filme", TitleKind.TV to "Seriale").mapNotNull { (kind, label) ->
                    val part = inTab.filter { (it.ref.type == "MOVIE") == (kind == TitleKind.MOVIE) }
                    if (part.isEmpty() && tab != LibraryTab.WATCHLIST) null else {
                        val sorted = LibraryLogic.sort(part, input.filter.sort, titleOf, ratingOf)
                        val title = if (tab == LibraryTab.WATCHLIST) "${tab.label} $label" else "${tab.label} · $label"
                        val limit = input.rowLimits[title] ?: ROW_ITEMS
                        LibraryRow("$title (${sorted.size})", toItems(sorted.take(limit), tab), hasMore = sorted.size > limit)
                    }
                }
            }
        } else {
            emptyList()
        }
        val items = if (input.layout == LibraryLayout.GRID) toItems(filtered.take(input.gridLimit), input.filter.tab) else emptyList()
        val present = input.entries.flatMap { it.sources }.toSet()
        return LibraryUiState(
            loading = false,
            connected = input.connected,
            filter = input.filter,
            sources = listOfNotNull(
                SourceOption(ro.ak.vodunify.core.publish.LOCAL_SOURCE, LOCAL_LABEL)
                    .takeIf { it.id in present },
            ) +
                tracking.trackers.filter { it.id in present }.map { SourceOption(it.id, it.displayName) } +
                ro.ak.vodunify.core.imports.ImportSources.labels.filterKeys { it in present }.map { (id, label) -> SourceOption(id, label) },
            counts = LibraryLogic.countsBySource(input.entries, input.filter.tab, input.filter.kind),
            items = items,
            total = if (input.layout == LibraryLayout.ROWS) input.entries.size else filtered.size,
            layout = input.layout,
            rows = rows,
            hasMore = input.layout == LibraryLayout.GRID && filtered.size > items.size,
        )
    }

    /** Pe loc ultimul ecran salvat (din memorie sau de pe disc), apoi cel calculat acum. */
    val state: StateFlow<LibraryUiState> = merge(
        flow { snapshots.load()?.let { if (!computed) emit(it) } },
        fresh,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), snapshots.memory ?: LibraryUiState())

    val syncStatus: StateFlow<SyncStatus> = tracking.status

    private data class Input(
        val entries: List<LibraryEntry>,
        val series: Map<String, SeriesSummary>,
        val filter: LibraryFilter,
        val connected: Boolean,
        val settings: CatalogSettings,
        val layout: LibraryLayout,
        val hidden: Map<String, Long>,
        val rowLimits: Map<String, Int>,
        val gridLimit: Int,
    )

    fun toggleLayout() {
        val next = if (UiPrefs.libraryLayout.value == LibraryLayout.ROWS) LibraryLayout.GRID else LibraryLayout.ROWS
        UiPrefs.setLibraryLayout(next)
    }

    fun selectTab(tab: LibraryTab) {
        gridLimit.value = GRID_ITEMS
        filter.value = filter.value.copy(tab = tab)
    }

    fun selectSource(source: String?) {
        gridLimit.value = GRID_ITEMS
        filter.value = filter.value.copy(source = source)
    }

    fun selectSort(sort: LibrarySort) {
        gridLimit.value = GRID_ITEMS
        filter.value = filter.value.copy(sort = sort)
    }

    fun selectKind(kind: LibraryKindFilter) {
        gridLimit.value = GRID_ITEMS
        filter.value = filter.value.copy(kind = kind)
    }

    fun resetFilters() {
        gridLimit.value = GRID_ITEMS
        rowLimits.value = emptyMap()
        filter.value = LibraryFilter()
    }

    fun loadMoreRow(rowKey: String) {
        rowLimits.update { map ->
            val current = map[rowKey] ?: ROW_ITEMS
            map + (rowKey to current + ROW_ITEMS)
        }
    }

    fun loadMoreGrid() {
        gridLimit.update { it + GRID_ITEMS }
    }

    val currentFilter: StateFlow<LibraryFilter> = filter.asStateFlow()

    fun syncNow() {
        if (_localSyncBusy.value || driveSync.busy.value || tracking.status.value is SyncStatus.Running) return
        viewModelScope.launch {
            _syncMessage.value = null
            when {
                ExternalTrackers.ENABLED -> tracking.sync()
                driveConnected.value -> {
                    runCatching { driveSync.syncNow() }
                        .onSuccess { _syncMessage.value = driveSync.status.value ?: "Sincronizat cu Google Drive" }
                        .onFailure { err -> _syncMessage.value = err.message ?: "Eroare la sincronizarea cu Drive" }
                }
                else -> {
                    _localSyncBusy.value = true
                    try {
                        tracking.reconcileNow()
                        manualRefreshTick.update { it + 1L }
                        _syncMessage.value = if (catalog.isConfigured) {
                            "Actualizat local · Drive neconectat"
                        } else {
                            "Actualizat local · Drive și catalogul TMDb neconectate"
                        }
                    } finally {
                        _localSyncBusy.value = false
                    }
                }
            }
        }
    }

    init {
        viewModelScope.launch { tracking.syncIfStale() }
        viewModelScope.launch { snapshotsToSave.debounce(400).collect(snapshots::save) }
    }

    private data class ArtKey(val kind: TitleKind, val id: Long, val language: String)

    private data class CachedArt(val item: CatalogItem, val loadedAt: Long) {
        fun isFresh() = System.currentTimeMillis() - loadedAt < TmdbClient.DEFAULT_TTL
    }

    private fun art(kind: TitleKind, tmdbId: Long?, settings: CatalogSettings): CatalogItem? =
        tmdbId?.let { artCache[ArtKey(kind, it, settings.apiLanguage)]?.item }

    private fun seedArtFromSnapshot(snap: LibraryUiState?, lang: String) {
        snap ?: return
        val all = snap.items + snap.rows.flatMap { it.items }
        all.forEach { item ->
            val id = item.tmdbId ?: return@forEach
            val key = ArtKey(item.kind, id, lang)
            if (artCache[key] == null && (item.posterUrl != null || item.backdropUrl != null)) {
                artCache.put(
                    key,
                    CachedArt(
                        CatalogItem(
                            id = id,
                            kind = item.kind,
                            title = item.title,
                            year = null,
                            overview = "",
                            posterUrl = item.posterUrl,
                            backdropUrl = item.backdropUrl,
                            rating = item.rating,
                        ),
                        loadedAt = 0L,
                    ),
                )
            }
        }
    }

    private suspend fun refreshArt(key: ArtKey, settings: CatalogSettings): Boolean = artGate.withPermit {
        val previous = artCache[key]
        if (previous?.isFresh() == true) return@withPermit false
        try {
            val item = catalog.basic(key.kind, key.id, settings)
            artCache.put(key, CachedArt(item, System.currentTimeMillis()))
            item != previous?.item
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        /** Pe tot procesul: o redeschidere a Listei mele nu mai cere din nou posterele. */
        val artCache = LruCache<ArtKey, CachedArt>(2_000)
        val artGate = Semaphore(6)

        const val LOCAL_LABEL = "AK Scrobbler"

        /** Câte titluri se încarcă inițial / pe pas în grilă (infinite scroll). */
        const val GRID_ITEMS = 120

        /** Câte titluri se încarcă inițial / pe pas într-un rând (infinite scroll). */
        const val ROW_ITEMS = 24
    }
}
