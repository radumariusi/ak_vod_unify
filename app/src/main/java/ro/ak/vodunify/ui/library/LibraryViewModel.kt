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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.backup.GoogleAuth
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.TrackingDao
import ro.ak.vodunify.core.library.LibraryStats
import ro.ak.vodunify.core.library.LibraryStatsCalculator
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.reconcile.LibraryEntry
import ro.ak.vodunify.core.sync.DriveSyncRepository
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.core.tracking.HiddenTitles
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
    val total: Int = 0,
    /** Câte un rând pe categorie și tip. */
    val rows: List<LibraryRow> = emptyList(),
)

/** Un rând din Lista mea. */
@kotlinx.serialization.Serializable
data class LibraryRow(
    val title: String,
    val items: List<LibraryItem>,
    val hasMore: Boolean = false,
) {
    val key: String get() = title.substringBefore(" (")
}

data class SurpriseState(
    val item: LibraryItem,
    val overview: String = "",
    val year: Int? = null,
    val loadingOverview: Boolean = false,
)

/** Lista mea: tot ce știe baza locală (AK Scrobbler, importuri; plus trackerii externi când sunt activi), reconciliat. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class LibraryViewModel private constructor(
    private val tracking: TrackingRepository,
    private val catalog: CatalogRepository,
    private val prefs: CatalogPreferences,
    private val snapshots: LibrarySnapshotStore,
    private val driveSync: DriveSyncRepository,
    googleAuth: GoogleAuth,
    private val availabilityDao: AvailabilityDao?,
    private val trackingDao: TrackingDao?,
    private val playback: PlaybackPreferences?,
    private val resolver: TargetResolver?,
    @Suppress("UNUSED_PARAMETER") sentinel: Int,
) : ViewModel() {

    @Inject
    constructor(
        tracking: TrackingRepository,
        catalog: CatalogRepository,
        prefs: CatalogPreferences,
        snapshots: LibrarySnapshotStore,
        driveSync: DriveSyncRepository,
        googleAuth: GoogleAuth,
        availabilityDao: AvailabilityDao,
        trackingDao: TrackingDao,
        playback: PlaybackPreferences,
        resolver: TargetResolver,
    ) : this(
        tracking, catalog, prefs, snapshots, driveSync, googleAuth,
        availabilityDao, trackingDao, playback, resolver, 0,
    )

    constructor(
        tracking: TrackingRepository,
        catalog: CatalogRepository,
        prefs: CatalogPreferences,
        snapshots: LibrarySnapshotStore,
        driveSync: DriveSyncRepository,
        googleAuth: GoogleAuth,
    ) : this(
        tracking, catalog, prefs, snapshots, driveSync, googleAuth,
        null, null, null, null, 0,
    )

    val driveConnected: StateFlow<Boolean> = googleAuth.connected
    val driveSyncBusy: StateFlow<Boolean> = driveSync.busy

    private val filter = MutableStateFlow(LibraryFilter())
    private val rowLimits = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val manualRefreshTick = MutableStateFlow(0L)
    private val _localSyncBusy = MutableStateFlow(false)
    val localSyncBusy: StateFlow<Boolean> = _localSyncBusy.asStateFlow()
    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()
    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()
    private val _surprise = MutableStateFlow<SurpriseState?>(null)
    val surprise: StateFlow<SurpriseState?> = _surprise.asStateFlow()
    private val _stats = MutableStateFlow<LibraryStats?>(null)
    val stats: StateFlow<LibraryStats?> = _stats.asStateFlow()
    private val _statsLoading = MutableStateFlow(false)
    val statsLoading: StateFlow<Boolean> = _statsLoading.asStateFlow()
    @Volatile private var allWatchlistItems: List<LibraryItem> = emptyList()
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

    private val availableOnMyServices = filter
        .map { it.onlyOnMyServices }
        .distinctUntilChanged()
        .flatMapLatest { onlyMine ->
            if (!onlyMine) {
                flowOf<Set<String>?>(null)
            } else {
                combine(
                    playback?.settings ?: flowOf(PlaybackSettings()),
                    resolver?.profileVersion ?: flowOf(0),
                    manualRefreshTick,
                ) { pb, _, _ -> pb }.map { pb ->
                    withContext(Dispatchers.IO) {
                        val daoRows = runCatching { availabilityDao?.recent(5_000).orEmpty() }.getOrDefault(emptyList())
                        val installed = runCatching { resolver?.profileApps()?.keys.orEmpty() }.getOrDefault(emptySet())
                        val owned = StreamingService.owned(installed)
                        LibraryLogic.availableMediaKeys(daoRows, owned) { pb.marketOf(it) }
                    }
                }
            }
        }

    private val fresh = combine(
        tracking.reconciled,
        combine(filter, tracking.hiddenTitles, availableOnMyServices) { f, h, avail -> Triple(f, h, avail) },
        if (ExternalTrackers.ENABLED) tracking.anyConnected else flowOf(true),
        settingsAndRefresh,
        rowLimits,
    ) { view, fha, connected, settings, limits ->
        Input(view.library, view.series, fha.first, connected, settings, fha.second, limits, fha.third)
    }
        .debounce { if (computed) 250L else 0L }
        .transformLatest { raw ->
            if (!computed) seedArtFromSnapshot(snapshots.memory, raw.settings.apiLanguage)
            val initial = show(raw)
            val missing = if (!catalog.isConfigured) emptyList() else {
                val shown = buildList {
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
            if (state.filter == LibraryFilter() && rowLimits.value.isEmpty()) {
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
        // Câte un rând pe categorie și tip, ca în Acasă, cu încărcare progresivă pe măsură ce derulezi.
        val watchlistPool = mutableListOf<LibraryItem>()
        val rows = LibraryTab.visible.filter { it != LibraryTab.ALL }.flatMap { tab ->
            val tabFilter = LibraryFilter(
                tab = tab,
                source = null,
                onlyOnMyServices = input.filter.onlyOnMyServices,
                query = input.filter.query,
            )
            val inTab = LibraryLogic.filter(input.entries, tabFilter, input.availableKeys, titleOf)
            if (tab == LibraryTab.WATCHLIST) {
                watchlistPool += toItems(
                    LibraryLogic.filter(input.entries, LibraryFilter(tab = LibraryTab.WATCHLIST)),
                    LibraryTab.WATCHLIST,
                )
            }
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
        allWatchlistItems = watchlistPool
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
            total = input.entries.size,
            rows = rows,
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
        val hidden: Map<String, Long>,
        val rowLimits: Map<String, Int>,
        val availableKeys: Set<String>? = null,
    )

    fun selectTab(tab: LibraryTab) {
        filter.value = filter.value.copy(tab = tab)
    }

    fun selectSource(source: String?) {
        filter.value = filter.value.copy(source = source)
    }

    fun selectSort(sort: LibrarySort) {
        filter.value = filter.value.copy(sort = sort)
    }

    fun selectKind(kind: LibraryKindFilter) {
        filter.value = filter.value.copy(kind = kind)
    }

    fun toggleOnlyOnMyServices() {
        filter.update { it.copy(onlyOnMyServices = !it.onlyOnMyServices) }
    }

    fun setQuery(query: String) {
        filter.update { it.copy(query = query) }
    }

    fun resetFilters() {
        rowLimits.value = emptyMap()
        filter.value = LibraryFilter()
    }

    fun pickSurprise() {
        val pool = allWatchlistItems.ifEmpty {
            state.value.rows
                .filter { it.title.startsWith(LibraryTab.WATCHLIST.label) }
                .flatMap { it.items }
        }
        val picked = LibraryLogic.pickSurpriseItem(pool, excludeKey = _surprise.value?.item?.key)
        if (picked == null) {
            _uiMessage.value = "Lista „Vreau să văd” este goală."
            return
        }
        val tmdbId = picked.tmdbId
        _surprise.value = SurpriseState(
            item = picked,
            overview = "",
            year = null,
            loadingOverview = tmdbId != null && catalog.isConfigured,
        )
        if (tmdbId != null && catalog.isConfigured) {
            viewModelScope.launch {
                val basic = runCatching { catalog.basic(picked.kind, tmdbId, prefs.settings.first()) }.getOrNull()
                _surprise.update { current ->
                    if (current?.item?.key == picked.key) {
                        current.copy(
                            overview = basic?.overview.orEmpty(),
                            year = basic?.year,
                            loadingOverview = false,
                        )
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun dismissSurprise() {
        _surprise.value = null
    }

    fun loadStats() {
        if (_statsLoading.value) return
        viewModelScope.launch {
            _statsLoading.value = true
            try {
                val computed = withContext(Dispatchers.IO) {
                    val events = runCatching { trackingDao?.allHistory().orEmpty() }.getOrDefault(emptyList())
                    val installedLabels = runCatching {
                        resolver?.installedApps(includeServicesWithoutLauncher = true)
                            ?.values
                            ?.associate { it.packageName to it.label }
                            .orEmpty()
                    }.getOrDefault(emptyMap())
                    LibraryStatsCalculator.compute(events) { pkg ->
                        installedLabels[pkg] ?: TargetApp.byPackage(pkg)?.displayName ?: pkg
                    }
                }
                _stats.value = computed
            } finally {
                _statsLoading.value = false
            }
        }
    }

    fun dismissStats() {
        _stats.value = null
    }

    fun consumeUiMessage() {
        _uiMessage.value = null
    }

    fun loadMoreRow(rowKey: String) {
        rowLimits.update { map ->
            val current = map[rowKey] ?: ROW_ITEMS
            map + (rowKey to current + ROW_ITEMS)
        }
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
        snap.rows.flatMap { it.items }.forEach { item ->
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

        /** Câte titluri se încarcă inițial / pe pas într-un rând (infinite scroll). */
        const val ROW_ITEMS = 24
    }
}
