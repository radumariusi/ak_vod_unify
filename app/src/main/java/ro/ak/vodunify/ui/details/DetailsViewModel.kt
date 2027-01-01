package ro.ak.vodunify.ui.details

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ro.ak.vodunify.core.calendar.omdb.OmdbExtras
import ro.ak.vodunify.BuildConfig
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.Episode
import ro.ak.vodunify.core.catalog.EpisodeDetails
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.TitleCollection
import ro.ak.vodunify.core.catalog.mediaKey
import ro.ak.vodunify.core.catalog.mergeMarketAvailability
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.ShowProgress
import ro.ak.vodunify.core.imdb.TitleImdbRatings
import ro.ak.vodunify.core.tracking.TitleTrackState
import ro.ak.vodunify.core.tracking.SeriesMarker
import ro.ak.vodunify.core.tracking.TrackingRepository
import ro.ak.vodunify.core.catalog.Season
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.ContentLanguage
import ro.ak.vodunify.core.prefs.effectiveStreamingAvailabilityKey
import ro.ak.vodunify.core.playback.InstalledApp
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.playback.WatchOptions
import ro.ak.vodunify.core.playback.WatchOptionsBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.loadCatching
import javax.inject.Inject
import ro.ak.vodunify.core.calendar.android.CalendarRepository

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DetailsViewModel private constructor(
    savedState: SavedStateHandle,
    private val catalog: CatalogRepository,
    private val tracking: TrackingRepository,
    prefs: CatalogPreferences,
    playbackPrefs: PlaybackPreferences,
    private val resolver: TargetResolver,
    private val calendar: CalendarRepository,
    private val seriesMarker: SeriesMarker,
    private val imdbRatings: TitleImdbRatings?,
    @Suppress("UNUSED_PARAMETER") sentinel: Int,
) : ViewModel() {

    @Inject
    constructor(
        savedState: SavedStateHandle,
        catalog: CatalogRepository,
        tracking: TrackingRepository,
        prefs: CatalogPreferences,
        playbackPrefs: PlaybackPreferences,
        resolver: TargetResolver,
        calendar: CalendarRepository,
        seriesMarker: SeriesMarker,
        imdbRatings: TitleImdbRatings,
    ) : this(savedState, catalog, tracking, prefs, playbackPrefs, resolver, calendar, seriesMarker, imdbRatings, 0)

    constructor(
        savedState: SavedStateHandle,
        catalog: CatalogRepository,
        tracking: TrackingRepository,
        prefs: CatalogPreferences,
        playbackPrefs: PlaybackPreferences,
        resolver: TargetResolver,
        calendar: CalendarRepository,
        seriesMarker: SeriesMarker,
    ) : this(savedState, catalog, tracking, prefs, playbackPrefs, resolver, calendar, seriesMarker, null, 0)

    val kind: TitleKind = TitleKind.fromPath(savedState.get<String>("kind")) ?: TitleKind.MOVIE
    private val id: Long = savedState.get<Long>("id") ?: 0L

    private val reload = MutableStateFlow(0)
    private val settings = prefs.settings
    @Volatile private var currentSettings = CatalogSettings()

    data class RecsPaging(
        val items: List<CatalogItem> = emptyList(),
        val nextPage: Int = 2,
        val hasMore: Boolean = false,
        val loading: Boolean = false,
    )

    private val _recsPaging = MutableStateFlow(RecsPaging())
    val recsPaging: StateFlow<RecsPaging> = _recsPaging.asStateFlow()

    private data class BaseState(
        val generation: Int,
        val apiLanguage: String,
        val loadState: LoadState<TitleDetails>,
    )

    private data class LoadedCollection(
        val generation: Int,
        val apiLanguage: String,
        val collection: TitleCollection,
    )

    private val loadedCollection = MutableStateFlow<LoadedCollection?>(null)
    private var collectionJob: Job? = null
    @Volatile private var loadingCollectionKey: String? = null

    private val supplementalAvailability = MutableStateFlow<Pair<Int, List<MarketAvailability>>?>(null)
    private var fallbackAvailabilityJob: Job? = null
    @Volatile private var attemptedFallbackKey: String? = null

    private val baseState = combine(settings, reload) { s, rel -> s to rel }
        .flatMapLatest { (s, rel) ->
            currentSettings = s
            fun maybeLoadCollection(d: TitleDetails) {
                val colId = d.collectionId ?: return
                val existing = loadedCollection.value
                if (existing != null && existing.generation == rel && existing.apiLanguage == s.apiLanguage && existing.collection.id == colId) return
                val key = "$rel|${s.apiLanguage}|$colId"
                if (collectionJob?.isActive == true && loadingCollectionKey == key) return
                loadingCollectionKey = key
                collectionJob?.cancel()
                collectionJob = viewModelScope.launch {
                    val col = withContext(Dispatchers.IO) { runCatching { catalog.collection(colId, s) }.getOrNull() }
                    if (col != null && reload.value == rel) {
                        loadedCollection.value = LoadedCollection(rel, s.apiLanguage, col)
                    }
                }
            }
            flow {
                val cached = runCatching { catalog.cachedDetails(kind, id, s) }.getOrNull()
                if (cached != null) {
                    _recsPaging.value = RecsPaging(
                        items = cached.value.recommendations,
                        nextPage = 2,
                        hasMore = cached.value.recommendationsHasMore,
                    )
                    maybeLoadCollection(cached.value)
                    emit(BaseState(rel, s.apiLanguage, LoadState.Data(cached.value)))
                    if (cached.fresh) return@flow
                } else {
                    emit(BaseState(rel, s.apiLanguage, LoadState.Loading))
                }
                val loaded = loadCatching { catalog.detailsFast(kind, id, s) }
                if (loaded is LoadState.Data) {
                    val d = loaded.value
                    _recsPaging.value = RecsPaging(
                        items = d.recommendations,
                        nextPage = 2,
                        hasMore = d.recommendationsHasMore,
                    )
                    maybeLoadCollection(d)
                    emit(BaseState(rel, s.apiLanguage, loaded))
                    if (s.language == ContentLanguage.ROMANIAN && d.item.overview.isBlank()) {
                        val en = catalog.englishOverview(kind, id)
                        if (!en.isNullOrBlank()) {
                            emit(BaseState(rel, s.apiLanguage, LoadState.Data(d.copy(item = d.item.copy(overview = en)))))
                        }
                    }
                } else if (cached == null) {
                    emit(BaseState(rel, s.apiLanguage, loaded))
                }
            }
        }

    val state: StateFlow<LoadState<TitleDetails>> = combine(baseState, loadedCollection, supplementalAvailability) { base, colEntry, supp ->
        val loadState = base.loadState
        if (loadState is LoadState.Data) {
            var d = loadState.value
            if (colEntry != null &&
                colEntry.generation == base.generation &&
                colEntry.apiLanguage == base.apiLanguage &&
                d.collectionId == colEntry.collection.id
            ) {
                d = d.copy(collection = colEntry.collection)
            }
            if (supp != null && supp.first == base.generation && supp.second.isNotEmpty()) {
                d = d.copy(availability = mergeMarketAvailability(d.availability, supp.second))
            }
            LoadState.Data(d)
        } else {
            loadState
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LoadState.Loading)

    val omdbExtras: StateFlow<OmdbExtras?> = state
        .map { (it as? LoadState.Data)?.value?.let { d -> Triple(d.item.kind, d.item.id, d.imdbId) } }
        .distinctUntilChanged()
        .flatMapLatest { key ->
            if (key == null || imdbRatings == null) {
                flowOf<OmdbExtras?>(null)
            } else {
                flow<OmdbExtras?> {
                    emit(withContext(Dispatchers.IO) { runCatching { imdbRatings.extras(key.first, key.second) }.getOrNull() })
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Date live OMDb (inclusiv voturi IMDb și BoxOffice), partajând cache-ul de 24h al lui OmdbClient. */
    val liveOmdbExtras: StateFlow<OmdbExtras?> = state
        .map { (it as? LoadState.Data)?.value?.imdbId?.takeIf { id -> id.isNotBlank() } }
        .distinctUntilChanged()
        .flatMapLatest { imdbId ->
            if (imdbId == null) {
                flowOf<OmdbExtras?>(null)
            } else {
                flow<OmdbExtras?> {
                    emit(withContext(Dispatchers.IO) { runCatching { calendar.titleOmdbExtras(imdbId) }.getOrNull() })
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _episodeDetails = MutableStateFlow<Pair<Episode, LoadState<EpisodeDetails>>?>(null)
    val episodeDetails: StateFlow<Pair<Episode, LoadState<EpisodeDetails>>?> = _episodeDetails.asStateFlow()
    private var episodeDetailsJob: Job? = null

    fun openEpisodeDetails(details: TitleDetails, episode: Episode) {
        episodeDetailsJob?.cancel()
        _episodeDetails.value = episode to LoadState.Loading
        val s = currentSettings
        episodeDetailsJob = viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                loadCatching { catalog.episodeDetails(details.item.id, episode.season, episode.number, s) }
            }
            if (loaded is LoadState.Data) {
                val base = loaded.value.copy(imdbRating = episode.imdbRating)
                _episodeDetails.value = episode to LoadState.Data(base)
                val omdb = withContext(Dispatchers.IO) {
                    runCatching {
                        calendar.episodeOmdbDetails(details.imdbId, base.imdbId, episode.season, episode.number)
                    }.getOrNull()
                }
                if (omdb != null) {
                    val betterOverview = when {
                        base.overview.isBlank() && !omdb.plot.isNullOrBlank() -> omdb.plot
                        base.overview.length < 80 && !omdb.plot.isNullOrBlank() && omdb.plot.length > base.overview.length + 40 ->
                            "${base.overview}\n\n${omdb.plot}"
                        else -> base.overview
                    }
                    _episodeDetails.value = episode to LoadState.Data(
                        base.copy(
                            overview = betterOverview,
                            imdbId = base.imdbId ?: omdb.imdbId,
                            imdbRating = omdb.imdbRating ?: base.imdbRating,
                            imdbVotes = if (omdb.imdbVotes > 0) omdb.imdbVotes else base.imdbVotes,
                            rated = omdb.rated ?: base.rated,
                        ),
                    )
                }
            } else {
                _episodeDetails.value = episode to loaded
            }
        }
    }

    fun closeEpisodeDetails() {
        episodeDetailsJob?.cancel()
        _episodeDetails.value = null
    }

    fun loadMoreRecommendations() {
        val current = _recsPaging.value
        if (!current.hasMore || current.loading) return
        _recsPaging.update { it.copy(loading = true) }
        val s = currentSettings
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { catalog.recommendations(kind, id, s, current.nextPage) }
                _recsPaging.update { prev ->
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
                _recsPaging.update { it.copy(loading = false) }
            }
        }
    }

    /** Aplicațiile instalate (citite la deschiderea fișei și la revenirea în aplicație). */
    private val installed = MutableStateFlow<Map<TargetApp, InstalledApp>?>(cachedInstalled())

    fun refreshInstalled() {
        viewModelScope.launch {
            val apps = withContext(Dispatchers.IO) { runCatching { resolver.profileApps() }.getOrDefault(emptyMap()) }
            lastInstalledApps = apps
            lastInstalledAt = System.currentTimeMillis()
            installed.value = apps
        }
    }

    /** Setările de redare (inclusiv bibliotecile RO/US per serviciu), pentru afișarea ofertelor digitale. */
    val playbackSettings: StateFlow<PlaybackSettings> = playbackPrefs.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaybackSettings())

    /** Sezonul selectat (null = primul sezon normal, ales automat de UI). */
    private val selectedSeason = MutableStateFlow<Int?>(null)
    val season: StateFlow<Int?> = selectedSeason

    val episodes: StateFlow<LoadState<Season>?> = combine(settings, selectedSeason) { s, n -> s to n }
        .flatMapLatest { (s, n) ->
            if (kind != TitleKind.TV || n == null) {
                flowOf<LoadState<Season>?>(null)
            } else {
                flow<LoadState<Season>?> {
                    emit(LoadState.Loading)
                    val season = loadCatching { catalog.season(id, n, s) }
                    emit(season)
                    // Apoi notele IMDb ale episoadelor (o cerere OMDb pe sezon), dacă avem cheia.
                    val data = (season as? LoadState.Data)?.value ?: return@flow
                    val imdbId = (state.value as? LoadState.Data)?.value?.imdbId ?: return@flow
                    val ratings = runCatching { calendar.episodeImdbRatings(imdbId, n) }.getOrDefault(emptyMap())
                    if (ratings.isNotEmpty()) {
                        emit(LoadState.Data(data.copy(episodes = data.episodes.map { it.copy(imdbRating = ratings[it.number]) })))
                    }
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun selectSeason(number: Int) {
        selectedSeason.value = number
    }

    fun retry() {
        reload.value++
    }

    init {
        refreshInstalled()
        viewModelScope.launch {
            combine(state, settings, playbackPrefs.settings, installed) { st, s, pb, apps ->
                val d = (st as? LoadState.Data)?.value ?: return@combine null
                if (apps == null) return@combine null
                val key = effectiveStreamingAvailabilityKey(s.streamingAvailabilityApiKey, BuildConfig.STREAMING_AVAILABILITY_API_KEY)
                if (key.isBlank()) return@combine null
                val options = WatchOptionsBuilder.build(d.availability, pb, apps.keys)
                if (options.services.isNotEmpty()) return@combine null
                val gen = reload.value
                val attemptKey = "$gen|${d.item.kind.path}|${d.item.id}|$key"
                Triple(attemptKey, gen, d to key)
            }.distinctUntilChanged { a, b -> a?.first == b?.first }.collect { entry ->
                val (attemptKey, gen, payload) = entry ?: return@collect
                val (d, key) = payload
                if (attemptedFallbackKey == attemptKey) return@collect
                attemptedFallbackKey = attemptKey
                fallbackAvailabilityJob?.cancel()
                fallbackAvailabilityJob = viewModelScope.launch {
                    val supp = withContext(Dispatchers.IO) {
                        runCatching { catalog.fallbackStreamingAvailability(d.item.kind, d.item.id, key) }.getOrNull()
                    } ?: return@launch
                    if (supp.any { !it.isEmpty } && reload.value == gen) {
                        supplementalAvailability.value = gen to supp
                        val merged = mergeMarketAvailability(d.availability, supp)
                        withContext(Dispatchers.IO) {
                            runCatching { catalog.persistAvailability(d.item.kind, d.item.id, merged) }
                        }
                    }
                }
            }
        }
    }

    // ---------- De văzut / Văzut (local; plus trackerii externi când sunt activi) ----------

    /** True când „De văzut” / „Văzut” se pot marca: mereu cu baza locală, altfel doar cu un tracker conectat. */
    val trackerConnected: StateFlow<Boolean> =
        (if (ro.ak.vodunify.core.connector.ExternalTrackers.ENABLED) tracking.anyConnected else kotlinx.coroutines.flow.flowOf(true))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), !ro.ak.vodunify.core.connector.ExternalTrackers.ENABLED)

    val trackState: StateFlow<TitleTrackState?> = tracking.titleState(mediaKey(kind, id))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val progressRefresh = MutableStateFlow(0)
    val showProgress: StateFlow<ShowProgress?> = combine(state, trackerConnected, progressRefresh) { title, connected, _ ->
        (title as? LoadState.Data)?.value?.takeIf { kind == TitleKind.TV && connected }
    }.flatMapLatest { details ->
        when {
            details == null -> flowOf(null)
            !ExternalTrackers.ENABLED -> tracking.localShowProgress(ref(details), SeriesMarker.totalCounts(details))
            else -> flow {
                try {
                    emit(tracking.showProgress(ref(details)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _message.value = "Nu am putut citi progresul: ${e.message}"
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Unde vezi titlul: serviciile tale (în biblioteca fiecăruia), altfel unde se găsește + playerele. */
    val watchOptions: StateFlow<WatchOptions?> = combine(state, playbackPrefs.settings, installed, trackState, showProgress) { st, p, apps, track, prog ->
        val d = (st as? LoadState.Data)?.value ?: return@combine null
        if (apps == null) return@combine null
        val partiallyWatched = when (kind) {
            TitleKind.MOVIE -> track != null && !track.watched && track.resume != null
            TitleKind.TV -> track != null && !track.watched && (track.resume != null || prog?.watched?.isNotEmpty() == true)
        }
        val preferredLastApp = if (partiallyWatched) {
            track?.lastAppPackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                apps.entries.firstOrNull { it.value.packageName == pkg }?.key
                    ?: TargetApp.byPackage(pkg)?.takeIf { it in apps.keys }
            }
        } else {
            null
        }
        WatchOptionsBuilder.build(d.availability, p, apps.keys, preferredLastApp = preferredLastApp)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private fun ref(details: TitleDetails) = MediaRef(
        type = if (kind == TitleKind.MOVIE) MediaType.MOVIE else MediaType.SHOW,
        ids = ExternalIds(tmdb = details.item.id, imdb = details.imdbId),
        title = details.item.title,
        year = details.item.year,
    )

    fun toggleWatchlist(details: TitleDetails) {
        val inList = trackState.value?.inMyList == true
        act(if (inList) "Scos din Lista mea" else "Adăugat în Lista mea") {
            tracking.setInWatchlist(ref(details), !inList)
        }
    }

    fun toggleWatched(details: TitleDetails) {
        val watched = trackState.value?.watched == true
        act(if (watched) "Marcat ca nevăzut" else "Marcat ca văzut") {
            tracking.setWatched(ref(details), !watched)
        }
    }

    fun toggleEpisode(details: TitleDetails, episode: Episode) {
        val number = EpisodeNumber(episode.season, episode.number)
        val show = ref(details)
        val media = show.copy(type = MediaType.EPISODE, season = episode.season, episode = episode.number, episodeTitle = episode.name)
        act {
            val latest = if (ExternalTrackers.ENABLED) showProgress.value else
                tracking.localShowProgress(show, SeriesMarker.totalCounts(details)).first()
            val watched = latest?.watched?.contains(number) == true
            tracking.setWatched(media, !watched)
            if (ExternalTrackers.ENABLED) {
                tracking.refreshUpNext(show)
                progressRefresh.value++
            }
            "S${episode.season}E${episode.number} marcat ca ${if (watched) "nevăzut" else "văzut"}"
        }
    }

    /** Marchează văzute toate episoadele apărute din sezonul episodului, de la E01 până la [episode]. */
    fun markUpToEpisode(details: TitleDetails, episode: Episode) {
        if (episode.number <= 0) return
        val loaded = (episodes.value as? LoadState.Data)?.value?.takeIf { it.number == episode.season }
        act {
            val seasonEpisodes = loaded?.episodes
                ?: runCatching { withContext(Dispatchers.IO) { catalog.season(details.item.id, episode.season, currentSettings) }.episodes }
                    .getOrNull()
            val list = if (seasonEpisodes != null) {
                airedEpisodeNumbersUpTo(seasonEpisodes, episode.season, episode.number)
            } else {
                val targetAired = episode.airDate?.let {
                    runCatching { !java.time.LocalDate.parse(it).isAfter(java.time.LocalDate.now()) }.getOrDefault(false)
                } ?: false
                if (targetAired) (1..episode.number).map { EpisodeNumber(episode.season, it) } else emptyList()
            }
            check(list.isNotEmpty()) { "Nu există episoade apărute până la E%02d.".format(episode.number) }
            val show = ref(details)
            tracking.markEpisodesWatched(show, list, wholeShow = false)
            if (ExternalTrackers.ENABLED) {
                tracking.refreshUpNext(show)
                progressRefresh.value++
            }
            "S%02d: %d episoade marcate ca văzute (până la E%02d)".format(episode.season, list.size, episode.number)
        }
    }

    /** Tot sezonul (episoadele apărute) văzut / nevăzut. */
    fun toggleSeason(details: TitleDetails, season: Int, watched: Boolean) {
        act {
            val n = seriesMarker.mark(details.item.id, details.item.title, details.item.year, details.imdbId, !watched, listOf(season), details)
            if (watched) "Sezonul $season marcat ca nevăzut" else "Sezonul $season: $n episoade marcate ca văzute"
        }
    }

    /** Tot serialul (episoadele apărute) văzut / nevăzut. */
    fun toggleSeries(details: TitleDetails, watched: Boolean) {
        act {
            val n = seriesMarker.mark(details.item.id, details.item.title, details.item.year, details.imdbId, !watched, details = details)
            if (watched) "Serialul marcat ca nevăzut" else "$n episoade din serial marcate ca văzute"
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    private fun act(success: String, block: suspend () -> Unit) = act {
        block()
        success
    }

    private fun act(block: suspend () -> String) {
        if (_busy.value) return
        _busy.value = true
        _message.value = null
        viewModelScope.launch {
            _message.value = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Eroare: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                _busy.value = false
            }
        }
    }

    private companion object {
        const val INSTALLED_TTL_MS = 30_000L
        @Volatile var lastInstalledApps: Map<TargetApp, InstalledApp>? = null
        @Volatile var lastInstalledAt: Long = 0L

        fun cachedInstalled(): Map<TargetApp, InstalledApp>? =
            lastInstalledApps?.takeIf { System.currentTimeMillis() - lastInstalledAt in 0 until INSTALLED_TTL_MS }
    }
}

internal fun airedEpisodeNumbersUpTo(
    episodes: List<Episode>,
    season: Int,
    upToNumber: Int,
    today: java.time.LocalDate = java.time.LocalDate.now(),
): List<EpisodeNumber> {
    if (upToNumber <= 0) return emptyList()
    val airedNumbers = SeriesMarker.aired(episodes, today).mapTo(HashSet()) { it.number }
    return episodes.asSequence()
        .filter { it.season == season && it.number in 1..upToNumber && it.number in airedNumbers }
        .map { EpisodeNumber(season, it.number) }
        .distinct()
        .toList()
}
