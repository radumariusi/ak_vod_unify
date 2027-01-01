package ro.ak.vodunify.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.EpisodeAir
import ro.ak.vodunify.core.catalog.HomeCatalog
import ro.ak.vodunify.core.catalog.Season
import ro.ak.vodunify.core.catalog.ServiceShelf
import ro.ak.vodunify.core.catalog.ServiceCatalogStatus
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.playback.AppRegistry
import ro.ak.vodunify.core.playback.InstalledApp
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.playback.WatchNextChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.MovieReleaseEvent
import ro.ak.vodunify.core.catalog.ReleaseChannel
import ro.ak.vodunify.core.calendar.android.CALENDAR_TO_SERVICE
import ro.ak.vodunify.core.calendar.android.CalendarPreferences
import ro.ak.vodunify.core.calendar.android.CalendarRepository
import ro.ak.vodunify.core.calendar.model.MovieRelease
import ro.ak.vodunify.core.calendar.model.MovieReleaseKind
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.reconcile.LibraryStatus
import ro.ak.vodunify.core.reconcile.ReconciledView
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.tracking.SeriesSummary
import java.time.LocalDate
import ro.ak.vodunify.core.db.WatchlistEntity
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.tracking.LocalUpNext
import ro.ak.vodunify.core.tracking.SyncStatus
import ro.ak.vodunify.core.tracking.TrackingRepository
import ro.ak.vodunify.core.scrobble.PlaybackSourceRecovery
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.loadCatching
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext

data class HomeRowPaging(
    val nextPage: Int,
    val hasMore: Boolean = true,
    val loading: Boolean = false,
)

/** Ecranul principal: rânduri personale (baza locală, AK Scrobbler) + rânduri din TMDb pentru piața și limba din Setări. */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val catalog: CatalogRepository,
    private val tracking: TrackingRepository,
    private val playbackSources: PlaybackSourceRecovery,
    private val prefs: CatalogPreferences,
    playbackPrefs: PlaybackPreferences,
    private val resolver: TargetResolver,
    private val calendar: CalendarRepository,
    @ApplicationContext private val context: Context,
    private val snapshots: HomeSnapshotStore,
    private val json: Json,
    calendarPreferences: CalendarPreferences,
) : ViewModel() {

    private val reload = MutableStateFlow(0)
    private val installed = MutableStateFlow<Map<TargetApp, InstalledApp>?>(null)
    val installedServices: StateFlow<List<StreamingService>> = combine(
        installed.filterNotNull(),
        AppRegistry.version,
    ) { apps, _ ->
        StreamingService.owned(apps.keys)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private var refreshInstalled: Job? = null
    private val _rowPaging = MutableStateFlow<Map<String, HomeRowPaging>>(emptyMap())
    val rowPaging: StateFlow<Map<String, HomeRowPaging>> = _rowPaging.asStateFlow()
    private val _catalogHydrated = MutableStateFlow(false)
    private val _resumeHydrated = MutableStateFlow(false)
    val startupSettled: StateFlow<Boolean> = combine(_catalogHydrated, _resumeHydrated) { c, r -> c && r }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    @Volatile private var currentSettings = CatalogSettings()
    @Volatile private var currentShelves = emptyMap<String, ServiceShelf>()
    private var generation = 0L

    fun refreshApps(force: Boolean = true) {
        if (!force && installed.value == null && refreshInstalled?.isActive == true) return
        refreshInstalled?.cancel()
        refreshInstalled = viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) {
                runCatching { resolver.profileApps(includeServicesWithoutLauncher = true) }.getOrNull()
            }
            installed.value = apps ?: installed.value.orEmpty()
        }
    }

    fun openService(packageName: String): Boolean = resolver.launchApp(packageName)

    // Acasă apare pe loc cu ultimul ecran știut (din memorie sau de pe disc), apoi se reîmprospătează în fundal.
    // Fără „Se încarcă…” la fiecare revenire pe filă: rândurile rămân pe ecran cât se cer datele noi.
    private val _state = MutableStateFlow<LoadState<HomeCatalog>>(
        snapshots.memory?.catalog?.let { LoadState.Data(it) } ?: LoadState.Loading,
    )
    private val _personal = MutableStateFlow(snapshots.memory?.personal ?: PersonalRows(PersonalState.LOADING))
    private val _becauseRows = MutableStateFlow(snapshots.memory?.becauseRows.orEmpty())
    private val completedLocalShows = MutableStateFlow<Set<String>>(emptySet())
    private val chart = MutableStateFlow(cachedChart)
    private val contentFilter: StateFlow<HomeContentFilter?> = combine(
        calendarPreferences.settings.map { it.hiddenCategories }.distinctUntilChanged(),
        chart.filterNotNull(),
        ::HomeContentFilter,
    ).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun filtered(state: LoadState<HomeCatalog>, filter: HomeContentFilter): LoadState<HomeCatalog> =
        if (state is LoadState.Data) LoadState.Data(filter.catalog(state.value)) else state

    private fun initialCatalogState(): LoadState<HomeCatalog> {
        val snap = snapshots.memory?.catalog ?: return LoadState.Loading
        val filter = contentFilter.value ?: cachedChart?.let { HomeContentFilter(chart = it) }
        return if (filter != null) LoadState.Data(filter.catalog(snap)) else LoadState.Data(snap)
    }

    val state: StateFlow<LoadState<HomeCatalog>> = combine(_state, contentFilter.filterNotNull(), ::filtered)
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, initialCatalogState())

    private val releaseViewing = tracking.reconciled.map(::newReleaseViewing)
        .distinctUntilChanged().flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun initialPersonalState(): PersonalRows {
        val rows = _personal.value
        val filter = contentFilter.value ?: cachedChart?.let { HomeContentFilter(chart = it) }
        return filter?.personal(rows) ?: rows
    }

    private fun initialBecauseRows(): List<CatalogRow> {
        val rows = _becauseRows.value
        val filter = contentFilter.value ?: cachedChart?.let { HomeContentFilter(chart = it) }
        return filter?.rows(rows) ?: rows
    }

    val personal: StateFlow<PersonalRows> = combine(_personal, contentFilter.filterNotNull(), releaseViewing) { rows, filter, viewing ->
        filter.personal(viewing?.hideWatched(rows) ?: rows)
    }.flowOn(Dispatchers.Default).stateIn(
        viewModelScope, SharingStarted.Eagerly,
        initialPersonalState(),
    )

    val becauseRows: StateFlow<List<CatalogRow>> = combine(_becauseRows, contentFilter.filterNotNull()) { rows, filter ->
        filter.rows(rows)
    }.flowOn(Dispatchers.Default).stateIn(
        viewModelScope, SharingStarted.Eagerly,
        initialBecauseRows(),
    )

    private fun newReleaseViewing(view: ReconciledView): NewReleaseViewing {
        val movies = view.library.mapNotNull { entry ->
            entry.ref.tmdbId.takeIf { entry.ref.type == "MOVIE" && entry.currentStatus == LibraryStatus.WATCHED }
        }.toSet()
        val started = view.library.mapNotNull { it.resume?.winner?.ref }.mapNotNull { ref ->
            val id = ref.tmdbId ?: return@mapNotNull null
            val season = ref.season ?: return@mapNotNull null
            val episode = ref.episode ?: return@mapNotNull null
            id to EpisodeNumber(season, episode)
        }.toSet()
        val episodes = mutableMapOf<Long, MutableSet<EpisodeNumber>>()
        view.latestWatches.forEach { entry ->
            val id = entry.ref.tmdbId ?: return@forEach
            val season = entry.ref.season ?: return@forEach
            val episode = entry.ref.episode ?: return@forEach
            val number = EpisodeNumber(season, episode)
            if ((id to number) !in started) episodes.getOrPut(id) { mutableSetOf() }.add(number)
        }
        return NewReleaseViewing(movies, episodes)
    }

    private val configured = tracking.trackers.any { it.isConfigured }

    private suspend fun releaseRows(s: ReleaseInput, publish: suspend (PersonalRows) -> Unit): Boolean = coroutineScope {
        val followed = async { followed(s) }
        val popular = async {
            if (!catalog.isConfigured) {
                emptyList()
            } else {
                snapshots.popular(s.settings.toString()) {
                    runCatching {
                        catalog.upcomingPopular(s.settings, HomeSections.SOON_MOVIE_DAYS, POPULAR_EPISODE_DAYS, POPULAR_RECENT_DAYS)
                    }.getOrDefault(emptyList())
                }.map { FollowedTitle(it, null) }
            }
        }
        val packages = async { snapshots.packages { servicePackages() } }
        val today = LocalDate.now()
        val f = followed.await()
        val p = popular.await()
        val sessionMutex = Mutex()
        var cachedSession: CalendarRepository.MovieReleaseSession? = null
        suspend fun movieReleaseSession(): CalendarRepository.MovieReleaseSession =
            sessionMutex.withLock {
                cachedSession ?: calendar.openMovieReleaseSession().also { cachedSession = it }
            }
        // Filmele, cu lansările lor (cinema RO / US, streaming, digital) din calendar.
        val movies = withReleases(f.filter { it.releases.item.kind == TitleKind.MOVIE }, ::movieReleaseSession)
        val shows = f.filter { it.releases.item.kind == TitleKind.TV }
        val popularMovies = withReleases(p.filter { it.releases.item.kind == TitleKind.MOVIE }, ::movieReleaseSession)
        val popularShows = p.filter { it.releases.item.kind == TitleKind.TV }
        val followedIds = shows.mapTo(HashSet()) { it.releases.item.id }
        val apps = packages.await()
        fun List<PersonalItem>.withApps() = map { i ->
            val r = i.release
            val id = r?.serviceId?.takeIf { r.channel == ReleaseChannel.STREAMING }
            if (id != null) i.copy(appPackage = apps[id]) else i
        }
        // Întâi ce e din Lista mea, apoi ce e popular, ca rândurile să nu fie goale. Un titlu trece singur
        // din „În curând” în „Noutăți” la data lansării (aceleași titluri, altă fereastră de timp).
        val rows = PersonalRows(
            PersonalState.CONNECTED,
            newMovies = (HomeSections.newMovies(movies, today) + HomeSections.newMovies(popularMovies, today))
                .distinctBy { it.key }.take(ROW_LIMIT).withApps(),
            newEpisodes = (
                HomeSections.newEpisodes(shows, today) +
                    HomeSections.newEpisodes(popularShows.filterNot { it.releases.item.id in followedIds }, today, POPULAR_RECENT_EPISODE_DAYS)
                ).distinctBy { it.key }.take(ROW_LIMIT),
            soonMovies = (HomeSections.soonMovies(movies, today) + HomeSections.soonMovies(popularMovies, today))
                .distinctBy { it.key }.take(ROW_LIMIT).withApps(),
            soonEpisodes = (HomeSections.soonEpisodes(shows, today) + HomeSections.soonEpisodes(popularShows, today))
                .distinctBy { it.key }.take(ROW_LIMIT),
        )
        publish(rows)
        val showById = (popularShows + shows).associateBy { it.releases.item.id }
        val enriched = rows.newEpisodes.map { card ->
            async {
                val show = showById[card.tmdbId] ?: return@async card
                val last = show.releases.lastEpisode ?: return@async card
                val day = last.airDate ?: return@async card
                val episodes = mutableListOf(last)
                try {
                    releaseGate.withPermit {
                        var number = last.season
                        while (number >= 1) {
                            val season = catalog.season(show.releases.item.id, number, s.settings)
                            val released = season.episodes.filter { it.airDate == day }
                            episodes += released.map { EpisodeAir(it.season, it.number, it.name, it.airDate) }
                            // O lansare poate cuprinde și finalul sezonului precedent.
                            if (released.none { it.number == 1 }) break
                            number--
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Păstrăm cel puțin episodul confirmat în fișa serialului.
                }
                HomeSections.withEpisodeRange(card, episodes, lastSeen = null)
            }
        }.awaitAll()
        if (enriched != rows.newEpisodes) publish(rows.copy(newEpisodes = enriched))
        listOf(rows.newMovies, rows.newEpisodes, rows.soonMovies, rows.soonEpisodes).any { it.isNotEmpty() }
    }

    /**
     * Lista mea pentru „Noutăți” și „În curând”: titlurile din De văzut plus serialele pe care le-ai început
     * (din istoricul local), fiecare cu datele lui de lansare din TMDb.
     */
    private fun followedTitles(list: List<WatchlistEntity>, series: Map<String, SeriesSummary>): List<Pair<TitleKind, Long>> {
        val wanted = LinkedHashMap<String, Pair<TitleKind, Long>>()
        series.values.sortedByDescending { it.lastAt }.forEach { sum ->
            val id = sum.tmdbId ?: return@forEach
            wanted.getOrPut("tv:$id") { TitleKind.TV to id }
        }
        list.forEach { w ->
            val id = w.ref.tmdbId ?: return@forEach
            val kind = PersonalMapper.kind(w.ref)
            wanted.getOrPut("${kind.path}:$id") { kind to id }
        }
        return wanted.values.take(FOLLOW_LIMIT)
    }

    private suspend fun followed(s: ReleaseInput): List<FollowedTitle> {
        if (!catalog.isConfigured) return emptyList()
        return coroutineScope {
            s.followed.map { (kind, id) ->
                async {
                    snapshots.releases("${kind.path}:$id:${s.settings.apiLanguage}") {
                        releaseGate.withPermit { runCatching { catalog.releases(kind, id, s.settings) }.getOrNull() }
                    }?.let { FollowedTitle(it) }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /** Lansările fiecărui film (din calendar, păstrate în cache-ul TMDb); fără ele rămâne doar data. */
    private suspend fun withReleases(
        movies: List<FollowedTitle>,
        session: suspend () -> CalendarRepository.MovieReleaseSession,
    ): List<FollowedTitle> = coroutineScope {
        movies.take(RELEASES_LIMIT).map { f ->
            async {
                val list = snapshots.movieReleases(f.releases.item.id) {
                    releaseGate.withPermit { runCatching { session().releasesOf(f.releases.item.id) }.getOrNull() }?.map(::toEvent)
                }
                if (list.isNullOrEmpty()) f else f.copy(releases = f.releases.copy(movieReleases = list))
            }
        }.awaitAll() + movies.drop(RELEASES_LIMIT)
    }

    private fun toEvent(r: MovieRelease) = MovieReleaseEvent(
        channel = when (r.kind) {
            MovieReleaseKind.CINEMA_RO, MovieReleaseKind.CINEMA_US -> ReleaseChannel.CINEMA
            MovieReleaseKind.STREAMING -> ReleaseChannel.STREAMING
            MovieReleaseKind.DIGITAL -> ReleaseChannel.DIGITAL
        },
        region = r.region.code,
        date = r.date.toString(),
        serviceId = r.service?.id,
        serviceName = r.service?.name,
        mine = r.onMyApp,
    )

    /** Pachetul aplicației instalate pentru fiecare serviciu din calendar (ex. „netflix”), pentru siglă. */
    private suspend fun servicePackages(): Map<String, String> = withContext(Dispatchers.IO) {
        val installed = runCatching { resolver.profileApps() }.getOrDefault(emptyMap())
        CALENDAR_TO_SERVICE.mapNotNull { (calendarId, serviceId) ->
            val app = StreamingService.byId(serviceId)?.let { TargetApp.byId(it.appId) } ?: return@mapNotNull null
            installed[app]?.let { calendarId to it.packageName }
        }.toMap()
    }

    val syncStatus: StateFlow<SyncStatus> = tracking.status

    private data class ReleaseInput(
        val followed: List<Pair<TitleKind, Long>>,
        val settings: CatalogSettings,
    ) {
        val cacheKey: String get() = "$settings|${LocalDate.now()}|" + followed.joinToString(",") { (kind, id) -> "${kind.path}:$id" }
    }

    // Imagini și titluri localizate din TMDb, ținute în memorie cu limită ca să nu crească nelimitat.
    private val artCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CatalogItem>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CatalogItem>?) = size > 400
        },
    )
    private val artGate = Semaphore(6)
    private val releaseGate = Semaphore(2)
    private val upNextDetailsCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, TitleDetails>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TitleDetails>?) = size > 120
        },
    )
    private val upNextSeasonCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, Season>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Season>?) = size > 120
        },
    )
    private val becauseRecsCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, List<CatalogItem>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<CatalogItem>>?) = size > 32
        },
    )

    private fun artKey(kind: TitleKind, tmdbId: Long, settings: CatalogSettings) =
        "${kind.path}:$tmdbId:${settings.apiLanguage}"

    private fun cachedArt(item: ResumePointEntity, settings: CatalogSettings): CatalogItem? =
        item.ref.tmdbId?.let { artCache[artKey(PersonalMapper.kind(item.ref), it, settings)] }

    private suspend fun art(kind: TitleKind, tmdbId: Long?, settings: CatalogSettings): CatalogItem? {
        if (tmdbId == null || !catalog.isConfigured) return null
        val key = artKey(kind, tmdbId, settings)
        artCache[key]?.let { return it }
        return artGate.withPermit {
            artCache[key] ?: runCatching { catalog.basic(kind, tmdbId, settings) }.getOrNull()?.also { artCache[key] = it }
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private suspend fun loadChart(): HomePopularityChart {
        cachedChart?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            try {
                context.assets.open("home_popularity.json").buffered().use { stream ->
                    json.decodeFromStream<HomePopularityChart>(stream)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        if (decoded != null) {
            cachedChart = decoded
            return decoded
        }
        return HomePopularityChart()
    }

    init {
        viewModelScope.launch(Dispatchers.IO) { tracking.syncIfStale() }
    }

    private val logoCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 400
        },
    )

    @Volatile private var logoLanguage: String = "ro"

    /** Sigla titlului cu focus (hero); "" în cache = titlul nu are siglă. */
    suspend fun logo(kind: TitleKind, id: Long): String? {
        val settings = prefs.settings.first()
        logoLanguage = settings.logoLanguage
        val key = "${kind.path}:$id:${settings.logoLanguage}"
        logoCache[key]?.let { return it.ifEmpty { null } }
        val url = when (val result = loadCatching { catalog.logoUrl(kind, id, settings) }) {
            is LoadState.Data -> result.value
            else -> return null
        }
        logoCache[key] = url.orEmpty()
        return url
    }

    /** Sigla deja știută (fără așteptare): null = încă necerută, "" = titlul nu are siglă. */
    fun cachedLogo(kind: TitleKind, id: Long): String? = logoCache["${kind.path}:$id:$logoLanguage"]

    fun syncNow() {
        viewModelScope.launch { tracking.sync() }
    }

    fun retry() {
        snapshots.clearMemo()
        upNextDetailsCache.clear()
        upNextSeasonCache.clear()
        becauseRecsCache.clear()
        reload.value++
        syncNow()
    }

    init {
        viewModelScope.launch { merge(AppRegistry.version, resolver.profileVersion).collectLatest { refreshApps() } }
        val chartJob = viewModelScope.launch {
            if (chart.value == null) {
                chart.value = loadChart()
            }
        }
        val initialSnapshot = viewModelScope.launch {
            val snap = snapshots.load()
            chartJob.join()
            snap?.let {
                if (_state.value is LoadState.Loading) {
                    it.catalog?.let { cat -> _state.value = LoadState.Data(cat) }
                }
                if (_personal.value.state == PersonalState.LOADING) {
                    it.personal?.let { p -> _personal.value = p }
                }
                if (_becauseRows.value.isEmpty() && it.becauseRows.isNotEmpty()) {
                    val filter = contentFilter.value ?: cachedChart?.let { c -> HomeContentFilter(chart = c) }
                    _becauseRows.value = filter?.rows(it.becauseRows) ?: it.becauseRows
                }
            }
            if ((_state.value as? LoadState.Data)?.value?.let { it.rows.isNotEmpty() || it.hero.isNotEmpty() } == true) {
                _catalogHydrated.value = true
            }
            if (_personal.value.state != PersonalState.LOADING) {
                _resumeHydrated.value = true
            }
        }
        viewModelScope.launch {
            initialSnapshot.join()
            combine(prefs.settings, playbackPrefs.settings, installed.filterNotNull(), reload) { s, p, apps, reloadCount ->
                val shelves = StreamingService.owned(apps.keys).mapNotNull { service ->
                    val app = TargetApp.byId(service.appId)?.let(apps::get) ?: return@mapNotNull null
                    ServiceShelf(service, app.packageName, p.marketOf(service))
                }
                Triple(s, shelves, reloadCount)
            }.collectLatest { (settings, shelves, reloadCount) ->
                currentSettings = settings
                currentShelves = shelves.associateBy { it.rowId }
                val gen = ++generation
                val previous = (_state.value as? LoadState.Data)?.value
                val serviceIds = shelves.map { it.rowId }
                val previousServiceRows = previous?.rows?.filter { it.id.startsWith("service_") }.orEmpty()
                if (reloadCount == 0 && previous != null && previous.rows.isNotEmpty() &&
                    snapshots.catalogIsFresh(CATALOG_FRESH_MS) &&
                    previousServiceRows.map { it.id } == serviceIds &&
                    previousServiceRows.none { it.serviceFallback?.reason == ServiceCatalogStatus.CHECKING }
                ) {
                    val generalPaging = previous.rows
                        .filter { !it.id.startsWith("service_") }
                        .associate { it.id to HomeRowPaging(nextPage = 3, hasMore = true) }
                    val servicePaging = serviceIds.associateWith { HomeRowPaging(nextPage = 2, hasMore = true) }
                    _rowPaging.value = generalPaging + servicePaging
                    _catalogHydrated.value = true
                    return@collectLatest
                }
                val pending = (snapshots.memory?.catalog ?: previous ?: HomeCatalog(emptyList(), emptyList()))
                    .withInstalledServices(shelves, ServiceCatalogStatus.CHECKING)
                if (previous != null || pending.rows.isNotEmpty()) _state.value = LoadState.Data(pending)
                if (reloadCount == 0 && previous != null && previous.rows.isNotEmpty()) {
                    delay(if (snapshots.catalogIsFresh(CATALOG_FRESH_MS)) FRESH_REFRESH_DELAY_MS else STALE_REFRESH_DELAY_MS)
                }

                coroutineScope {
                    val homeDeferred = async(Dispatchers.IO) { loadCatching { catalog.home(settings) } }
                    val servicesDeferred = async(Dispatchers.IO) {
                        loadCatching {
                            val catalogs = catalog.streamingCatalogs(shelves.map { it.library }, settings)
                            val rows = shelves.map { shelf ->
                                val page = catalogs.getValue(shelf.library)
                                shelf.row(page.items, page.status)
                            }
                            rows to catalogs
                        }
                    }

                    val result = homeDeferred.await()
                    val general = if (result is LoadState.Data) mergeSavedCatalog(result.value, pending) else pending.withoutServiceRows()
                    val serviceRows = pending.rows.filter { it.id.startsWith("service_") }
                    if (general.rows.isNotEmpty() || general.hero.isNotEmpty()) {
                        _state.value = LoadState.Data(general.copy(rows = general.rows + serviceRows))
                    }
                    val basePaging = if (result is LoadState.Data) {
                        result.value.rows.associate { it.id to HomeRowPaging(nextPage = 3, hasMore = true) }
                    } else {
                        emptyMap()
                    }
                    _rowPaging.value = basePaging

                    val services = servicesDeferred.await()
                    val servicePaging = (services as? LoadState.Data)?.value?.second?.let { catalogs ->
                        shelves.associate { shelf ->
                            shelf.rowId to HomeRowPaging(nextPage = 2, hasMore = catalogs.getValue(shelf.library).hasMore)
                        }
                    }.orEmpty()
                    if (gen == generation) {
                        _rowPaging.value = basePaging + servicePaging
                    }
                    val visible = if (services is LoadState.Data) {
                        mergeSavedCatalog(general.copy(rows = general.rows + services.value.first), pending)
                    } else general.copy(rows = general.rows + serviceRows)
                    val complete = visible.withInstalledServices(shelves, ServiceCatalogStatus.UNAVAILABLE)
                    if (complete.rows.isNotEmpty() || complete.hero.isNotEmpty()) {
                        _state.value = LoadState.Data(complete)
                        snapshots.saveCatalog(complete)
                    } else _state.value = result
                    _catalogHydrated.value = true
                }
            }
        }
        viewModelScope.launch {
            initialSnapshot.join()
            combine(tracking.continueWatching, prefs.settings, tracking.anyConnected, ::Triple)
                .distinctUntilChanged()
                .collectLatest { (resume, settings, connected) ->
                    val status = when {
                        !ExternalTrackers.ENABLED || resume.isNotEmpty() -> PersonalState.CONNECTED
                        !configured -> PersonalState.NOT_CONFIGURED
                        !connected -> PersonalState.DISCONNECTED
                        else -> PersonalState.CONNECTED
                    }
                    val entries = playbackSources.restore(resume.take(ROW_LIMIT * 2))
                    val previous = (_personal.value.continueMovies + _personal.value.continueShows).associateBy { it.key }
                    val ready = entries.map { item ->
                        val art = cachedArt(item, settings) ?: previous["resume:${item.id}"]?.asCatalogItem()
                        PersonalMapper.resume(item, art)
                    }
                    publishResume(status, ready)
                    val enriched = withContext(Dispatchers.Default) {
                        entries.zip(ready).map { (item, fallback) ->
                            async {
                                art(PersonalMapper.kind(item.ref), item.ref.tmdbId, settings)
                                    ?.let { PersonalMapper.resume(item, it) } ?: fallback
                            }
                        }.awaitAll()
                    }
                    publishResume(status, enriched)
                    _resumeHydrated.value = true
                }
        }
        viewModelScope.launch {
            initialSnapshot.join()
            combine(tracking.watchlist, tracking.seriesSummaries, prefs.settings) { list, series, settings ->
                ReleaseInput(followedTitles(list, series), settings)
            }.flowOn(Dispatchers.Default)
                .distinctUntilChanged()
                .combine(reload) { input, generation -> input to generation }
                .collectLatest { (input, _) ->
                    val key = input.cacheKey
                    if (snapshots.releasesAreFresh(key)) return@collectLatest
                    delay(if (snapshots.memory?.personal != null) RELEASE_REFRESH_STAGGER_MS else RELEASE_REFRESH_DELAY_MS)
                    val refreshed = withContext(Dispatchers.IO) {
                        releaseRows(input) { rows ->
                            updatePersonal { current ->
                                current.copy(
                                    newMovies = rows.newMovies,
                                    newEpisodes = rows.newEpisodes,
                                    soonMovies = rows.soonMovies,
                                    soonEpisodes = rows.soonEpisodes,
                                )
                            }
                        }
                    }
                    if (refreshed) snapshots.markReleasesRefreshed(key)
                }
        }
        viewModelScope.launch {
            initialSnapshot.join()
            _resumeHydrated.first { it }
            combine(tracking.reconciled, tracking.hiddenTitles, tracking.rewatchSkips, prefs.settings, reload) { view, hidden, skips, settings, r ->
                UpNextInput(view, hidden, skips, settings, r)
            }.distinctUntilChanged().collectLatest { (view, hidden, skips, settings, _) ->
                if (!catalog.isConfigured) return@collectLatest
                val activeContinueKeys = buildSet {
                    view.localContinueWatching.forEach { add(it.ref.mediaKey) }
                    view.library.forEach { entry ->
                        if (entry.resume?.winner?.source == LOCAL_SOURCE && entry.ref.type != "MOVIE") {
                            add(entry.titleKey)
                        }
                    }
                }
                val result = LocalUpNext.computeWithCompleted(
                    seriesSummaries = view.series,
                    latestWatches = view.latestWatches,
                    activeContinueKeys = activeContinueKeys,
                    hiddenTitles = hidden,
                    rewatchSkips = skips,
                    loadDetails = { tmdbId ->
                        val key = "$tmdbId:${settings.apiLanguage}"
                        upNextDetailsCache[key] ?: runCatching {
                            catalog.detailsFast(TitleKind.TV, tmdbId, settings)
                        }.getOrNull()?.also { upNextDetailsCache[key] = it }
                    },
                    loadSeason = { tmdbId, season ->
                        val key = "$tmdbId:$season:${settings.apiLanguage}"
                        upNextSeasonCache[key] ?: runCatching {
                            catalog.season(tmdbId, season, settings)
                        }.getOrNull()?.also { upNextSeasonCache[key] = it }
                    },
                )
                completedLocalShows.value = result.completedKeys
                updatePersonal { it.copy(upNextShows = result.items) }
            }
        }
        viewModelScope.launch {
            combine(_personal, UiPrefs.watchNextEnabled) { rows, enabled ->
                when {
                    !enabled -> false to emptyList()
                    rows.state == PersonalState.LOADING -> null
                    else -> true to WatchNextChannel.buildEntries(
                        continueMovies = rows.continueMovies,
                        continueShows = rows.continueShows,
                        upNextShows = rows.upNextShows,
                    )
                }
            }.filterNotNull().distinctUntilChanged().collectLatest { (enabled, entries) ->
                withContext(Dispatchers.IO) {
                    WatchNextChannel.sync(context, entries, enabled)
                }
            }
        }
        viewModelScope.launch {
            initialSnapshot.join()
            _resumeHydrated.first { it }
            if (_becauseRows.value.isNotEmpty()) delay(BECAUSE_REFRESH_STAGGER_MS)
            combine(
                tracking.reconciled,
                tracking.hiddenTitles,
                completedLocalShows,
                prefs.settings,
                reload,
            ) { view, hidden, completed, settings, r ->
                BecauseInput(view, hidden, completed, settings, r)
            }.distinctUntilChanged().collectLatest { (view, hidden, completed, settings, _) ->
                if (!catalog.isConfigured) return@collectLatest
                val anchors = BecauseYouWatched.selectAnchors(view, hidden, completed)
                if (anchors.isEmpty()) {
                    if (_becauseRows.value.isNotEmpty()) {
                        _becauseRows.value = emptyList()
                        snapshots.saveBecauseRows(emptyList())
                    }
                    return@collectLatest
                }
                val watchedKeys = BecauseYouWatched.watchedMediaKeys(view, completed)
                val filter = contentFilter.value ?: HomeContentFilter(chart = chart.value ?: HomePopularityChart())
                val rows = withContext(Dispatchers.IO) {
                    BecauseYouWatched.buildRows(
                        anchors = anchors,
                        watchedMediaKeys = watchedKeys,
                        filter = filter,
                        resolveTitle = { anchor ->
                            art(anchor.kind, anchor.tmdbId, settings)?.title ?: anchor.title
                        },
                        loadRecommendations = { kind, tmdbId ->
                            val cacheKey = "${kind.path}:$tmdbId:${settings.apiLanguage}"
                            becauseRecsCache[cacheKey] ?: runCatching {
                                catalog.recommendations(kind, tmdbId, settings, page = 1).items
                            }.getOrDefault(emptyList()).also {
                                if (it.isNotEmpty()) becauseRecsCache[cacheKey] = it
                            }
                        },
                    )
                }
                val filteredRows = filter.rows(rows)
                if (_becauseRows.value != filteredRows) {
                    _becauseRows.value = filteredRows
                    snapshots.saveBecauseRows(filteredRows)
                }
            }
        }
    }

    private data class UpNextInput(
        val view: ReconciledView,
        val hidden: Map<String, Long>,
        val rewatchSkips: Map<String, Long>,
        val settings: CatalogSettings,
        val reloadCount: Int,
    )

    private data class BecauseInput(
        val view: ReconciledView,
        val hidden: Map<String, Long>,
        val completed: Set<String>,
        val settings: CatalogSettings,
        val reloadCount: Int,
    )

    private fun publishResume(status: PersonalState, resume: List<PersonalItem>) {
        updatePersonal { current ->
            current.copy(
                state = status,
                continueMovies = resume.filter { it.kind == TitleKind.MOVIE }.take(ROW_LIMIT),
                continueShows = resume.filter { it.kind == TitleKind.TV }.take(ROW_LIMIT),
            )
        }
    }

    private fun updatePersonal(transform: (PersonalRows) -> PersonalRows) {
        var changed = false
        val next = _personal.updateAndGet { current ->
            val candidate = transform(current)
            if (candidate != current) {
                changed = true
                candidate
            } else {
                current
            }
        }
        if (changed) snapshots.savePersonal(next)
    }

    fun loadMoreRow(rowId: String) {
        val pageState = _rowPaging.value[rowId] ?: return
        if (!pageState.hasMore || pageState.loading) return
        val gen = generation
        val settings = currentSettings
        val shelf = currentShelves[rowId]
        _rowPaging.update { it + (rowId to pageState.copy(loading = true)) }
        viewModelScope.launch {
            try {
                var next = pageState.nextPage
                var hasMore = pageState.hasMore
                val accumulated = mutableListOf<CatalogItem>()
                val currentRowItems = (_state.value as? LoadState.Data)?.value?.rows
                    ?.firstOrNull { it.id == rowId }?.items.orEmpty()
                val seen = currentRowItems.mapTo(HashSet()) { it.mediaKey }
                val filter = contentFilter.value ?: HomeContentFilter(chart = chart.value ?: HomePopularityChart())
                val isGeneral = !rowId.startsWith("service_")
                var attempts = 0
                while (hasMore && attempts < 3) {
                    attempts++
                    val loaded = withContext(Dispatchers.IO) {
                        runCatching {
                            if (shelf != null) {
                                val p = catalog.streamingCatalogPage(shelf.library, settings, next)
                                p.items to p.hasMore
                            } else {
                                val p = catalog.homeRowPage(rowId, settings, next)
                                p.items to p.hasMore
                            }
                        }.getOrNull()
                    } ?: break
                    next++
                    hasMore = loaded.second
                    val fresh = loaded.first.filter { item ->
                        seen.add(item.mediaKey) && (!isGeneral || filter.allows(item.kind, item.title, item.origin, item.genreIds))
                    }
                    accumulated += fresh
                    if (accumulated.size >= 8) break
                }
                if (gen != generation) return@launch
                if (accumulated.isNotEmpty()) {
                    _state.update { st ->
                        val existing = (st as? LoadState.Data)?.value ?: return@update st
                        val updatedRows = existing.rows.map { row ->
                            if (row.id != rowId) row else {
                                val keys = row.items.mapTo(HashSet()) { it.mediaKey }
                                row.copy(items = row.items + accumulated.filter { keys.add(it.mediaKey) })
                            }
                        }
                        LoadState.Data(existing.copy(rows = updatedRows))
                    }
                }
                _rowPaging.update { map ->
                    if (gen != generation) map else map + (rowId to HomeRowPaging(nextPage = next, hasMore = hasMore, loading = false))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _rowPaging.update { map ->
                    val prev = map[rowId] ?: return@update map
                    map + (rowId to prev.copy(loading = false))
                }
            }
        }
    }

    private companion object {
        @Volatile var cachedChart: HomePopularityChart? = null
        const val ROW_LIMIT = 100

        /** Câte titluri din Lista mea verificăm pentru noutăți (cele mai recente întâi). */
        const val FOLLOW_LIMIT = 200
        const val POPULAR_EPISODE_DAYS = 14L

        /** Titlurile populare apărute de curând („Noutăți”): filme din ultima lună, episoade din ultima săptămână. */
        const val POPULAR_RECENT_DAYS = 30L
        const val POPULAR_RECENT_EPISODE_DAYS = 7L

        /** Câte filme primesc lansările detaliate (cinema / streaming / digital). */
        const val RELEASES_LIMIT = 150

        const val RELEASE_REFRESH_DELAY_MS = 1_200L
        const val RELEASE_REFRESH_STAGGER_MS = 25_000L
        const val BECAUSE_REFRESH_STAGGER_MS = 1_500L
        val CATALOG_FRESH_MS = TimeUnit.MINUTES.toMillis(20)
        const val FRESH_REFRESH_DELAY_MS = 8_000L
        const val STALE_REFRESH_DELAY_MS = 4_000L
    }
}
