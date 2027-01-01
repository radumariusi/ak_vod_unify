package ro.ak.vodunify.core.catalog

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.supervisorScope
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.ContentLanguage
import ro.ak.vodunify.core.tmdb.CachedValue
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.core.tmdb.TmdbCollectionDetails
import ro.ak.vodunify.core.tmdb.TmdbEpisodeDetails
import ro.ak.vodunify.core.tmdb.TmdbGenreList
import ro.ak.vodunify.core.tmdb.TmdbImages
import ro.ak.vodunify.core.tmdb.TmdbListItem
import ro.ak.vodunify.core.tmdb.TmdbNotConfiguredException
import ro.ak.vodunify.core.tmdb.TmdbPage
import ro.ak.vodunify.core.tmdb.TmdbPersonDetails
import ro.ak.vodunify.core.tmdb.TmdbProviderList
import ro.ak.vodunify.core.tmdb.TmdbImageList
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbSeasonDetails
import ro.ak.vodunify.core.tmdb.TmdbStudioDetails
import ro.ak.vodunify.core.tmdb.TmdbTaggedImagePage
import ro.ak.vodunify.core.tmdb.TmdbTitleDetails
import ro.ak.vodunify.core.tmdb.TmdbWatchProviders
import ro.ak.vodunify.core.tmdb.TmdbUnauthorizedException
import ro.ak.vodunify.core.tracking.SeriesMarker
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Catalogul aplicației, construit peste TMDb + cache Room. */
@Singleton
class CatalogRepository @Inject constructor(
    private val tmdb: TmdbClient,
    private val mediaDao: MediaDao,
    private val availabilityDao: AvailabilityDao,
    private val voyo: VoyoCatalogSource,
    private val streamingAvailability: StreamingAvailabilityClient?,
) {
    constructor(
        tmdb: TmdbClient,
        mediaDao: MediaDao,
        availabilityDao: AvailabilityDao,
        voyo: VoyoCatalogSource,
    ) : this(tmdb, mediaDao, availabilityDao, voyo, null)

    val isConfigured: Boolean get() = tmdb.isConfigured

    private val pageSerializer = TmdbPage.serializer(TmdbListItem.serializer())

    private suspend fun list(path: String, params: Map<String, String?>, ttl: Long = TmdbClient.DEFAULT_TTL) =
        tmdb.get(path, params + ("include_adult" to "false"), pageSerializer, ttl)

    // ---------- Acasă ----------

    /** Rândurile generale, disponibile independent de cataloagele serviciilor instalate. */
    suspend fun home(settings: CatalogSettings): HomeCatalog = supervisorScope {
        val lang = settings.apiLanguage
        val l = settings.language
        val region = Market.RO.code

        val moviesP1 = async { list("movie/popular", mapOf("language" to lang, "region" to region)) }
        val moviesP2 = async { list("movie/popular", mapOf("language" to lang, "region" to region, "page" to "2")) }
        val showsP1 = async { list("tv/popular", mapOf("language" to lang)) }
        val showsP2 = async { list("tv/popular", mapOf("language" to lang, "page" to "2")) }
        val trendingMoviesP1 = async { list("trending/movie/week", mapOf("language" to lang)) }
        val trendingMoviesP2 = async { list("trending/movie/week", mapOf("language" to lang, "page" to "2")) }
        val trendingShowsP1 = async { list("trending/tv/week", mapOf("language" to lang)) }
        val trendingShowsP2 = async { list("trending/tv/week", mapOf("language" to lang, "page" to "2")) }

        val errors = mutableListOf<Throwable>()
        suspend fun <T> safe(block: suspend () -> T): T? = try {
            block()
        } catch (e: TmdbNotConfiguredException) {
            throw e
        } catch (e: TmdbUnauthorizedException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors += e
            null
        }
        fun mergePages(p1: TmdbPage<TmdbListItem>?, p2: TmdbPage<TmdbListItem>?): List<TmdbListItem>? {
            if (p1 == null && p2 == null) return null
            return (p1?.results.orEmpty() + p2?.results.orEmpty()).distinctBy { it.id }
        }

        val rows = mutableListOf<CatalogRow>()
        val popularMovies = safe {
            val raw = mergePages(moviesP1.await(), runCatching { moviesP2.await() }.getOrNull()) ?: return@safe null
            TmdbMappers.items(raw, l, TitleKind.MOVIE)
        }
        val popularShows = safe {
            val raw = mergePages(showsP1.await(), runCatching { showsP2.await() }.getOrNull()) ?: return@safe null
            TmdbMappers.items(raw, l, TitleKind.TV)
        }
        popularMovies?.let { rows += CatalogRow("movies", "Filme populare", it) }
        popularShows?.let { rows += CatalogRow("shows", "Seriale populare", it) }
        val today = ro.ak.vodunify.core.calendar.time.RomaniaTime.today().toString()
        safe {
            val raw = mergePages(trendingMoviesP1.await(), runCatching { trendingMoviesP2.await() }.getOrNull()) ?: return@safe null
            TmdbMappers.items(raw.filter { !it.adult && isReleased(it.releaseDate, today) }, l, TitleKind.MOVIE)
        }?.let { rows += CatalogRow("trending_movies", "Filme în tendințe", it) }
        safe {
            val raw = mergePages(trendingShowsP1.await(), runCatching { trendingShowsP2.await() }.getOrNull()) ?: return@safe null
            TmdbMappers.items(raw.filter { !it.adult && isReleased(it.firstAirDate, today) }, l, TitleKind.TV)
        }?.let { rows += CatalogRow("trending_shows", "Seriale în tendințe", it) }

        val nonEmpty = rows.filter { it.items.isNotEmpty() }
        if (nonEmpty.isEmpty() && errors.isNotEmpty()) throw errors.first()
        HomeCatalog(
            hero = TmdbMappers.interleave(popularMovies.orEmpty(), popularShows.orEmpty()).filter { it.backdropUrl != null }.take(6),
            rows = nonEmpty,
        )
    }

    /** Încarcă pagina următoare pentru un rând general din Acasă (infinite scroll). */
    suspend fun homeRowPage(rowId: String, settings: CatalogSettings, page: Int): CatalogRowPage {
        require(page >= 1)
        val lang = settings.apiLanguage
        val l = settings.language
        val pageStr = page.toString()
        val today = ro.ak.vodunify.core.calendar.time.RomaniaTime.today().toString()
        return when (rowId) {
            "movies" -> {
                val r = list("movie/popular", mapOf("language" to lang, "region" to Market.RO.code, "page" to pageStr))
                CatalogRowPage(TmdbMappers.items(r.results, l, TitleKind.MOVIE), page < minOf(r.totalPages, MAX_ROW_PAGES))
            }
            "shows" -> {
                val r = list("tv/popular", mapOf("language" to lang, "page" to pageStr))
                CatalogRowPage(TmdbMappers.items(r.results, l, TitleKind.TV), page < minOf(r.totalPages, MAX_ROW_PAGES))
            }
            "trending_movies" -> {
                val r = list("trending/movie/week", mapOf("language" to lang, "page" to pageStr))
                val items = TmdbMappers.items(r.results.filter { !it.adult && isReleased(it.releaseDate, today) }, l, TitleKind.MOVIE)
                CatalogRowPage(items, page < minOf(r.totalPages, MAX_ROW_PAGES))
            }
            "trending_shows" -> {
                val r = list("trending/tv/week", mapOf("language" to lang, "page" to pageStr))
                val items = TmdbMappers.items(r.results.filter { !it.adult && isReleased(it.firstAirDate, today) }, l, TitleKind.TV)
                CatalogRowPage(items, page < minOf(r.totalPages, MAX_ROW_PAGES))
            }
            else -> CatalogRowPage(emptyList(), hasMore = false)
        }
    }

    private fun isReleased(date: String?, today: String): Boolean = date != null && date.length == 10 && date <= today

    /** Can load any configured service. Home supplies only installed services. */
    suspend fun streamingCatalogs(
        libraries: List<ServiceLibrary>,
        settings: CatalogSettings,
        page: Int = 1,
    ): Map<ServiceLibrary, ServiceCatalogPage> = coroutineScope {
        require(page > 0)
        val gate = Semaphore(6)
        suspend fun <T> fetch(block: suspend () -> T): T? = try {
            gate.withPermit { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        val directories = libraries.filter { it.service != StreamingService.VOYO }.map { it.region }.distinct()
            .associateWith { region ->
                TitleKind.entries.associateWith { kind -> async { fetch { serviceDirectory(region, kind) } } }
            }
        libraries.distinct().map { library ->
            async {
                val (movies, shows) = TitleKind.entries.map { kind ->
                    async part@{
                        if (library.service == StreamingService.VOYO) {
                            if (library.region != "RO") return@part ServiceCatalogPage(emptyList(), ServiceCatalogStatus.NO_PROVIDER)
                            val ids = fetch { voyo.ids(kind, page) }
                                ?: return@part ServiceCatalogPage(emptyList(), ServiceCatalogStatus.UNAVAILABLE)
                            val items = ids.map { id -> async { fetch { basic(kind, id, settings) } } }
                                .awaitAll().filterNotNull()
                            val status = when {
                                items.isNotEmpty() -> null
                                ids.isNotEmpty() -> ServiceCatalogStatus.UNAVAILABLE
                                else -> ServiceCatalogStatus.NO_TITLES
                            }
                            return@part ServiceCatalogPage(items, status, hasMore = items.isNotEmpty() && page < MAX_ROW_PAGES)
                        }
                        val directory = directories.getValue(library.region).getValue(kind).await()
                        val ids = homeProviderIds(library.service, directory)
                        val result = if (ids.isEmpty()) null else fetch {
                            serviceCatalog(library.region, kind, ids, settings, page)
                        }
                        val items = result?.items
                        val status = when {
                            !items.isNullOrEmpty() -> null
                            items == null || ids.isEmpty() && directory == null -> ServiceCatalogStatus.UNAVAILABLE
                            ids.isEmpty() -> ServiceCatalogStatus.NO_PROVIDER
                            else -> ServiceCatalogStatus.NO_TITLES
                        }
                        ServiceCatalogPage(items.orEmpty(), status, hasMore = result?.hasMore == true)
                    }
                }.awaitAll()
                val items = TmdbMappers.interleave(movies.items, shows.items)
                val status = when {
                    items.isNotEmpty() -> null
                    ServiceCatalogStatus.UNAVAILABLE in listOf(movies.status, shows.status) -> ServiceCatalogStatus.UNAVAILABLE
                    ServiceCatalogStatus.NO_TITLES in listOf(movies.status, shows.status) -> ServiceCatalogStatus.NO_TITLES
                    else -> ServiceCatalogStatus.NO_PROVIDER
                }
                library to ServiceCatalogPage(items, status, hasMore = movies.hasMore || shows.hasMore)
            }
        }.awaitAll().toMap()
    }

    /** Încarcă pagina următoare pentru un serviciu de streaming din Acasă (infinite scroll). */
    suspend fun streamingCatalogPage(
        library: ServiceLibrary,
        settings: CatalogSettings,
        page: Int,
    ): ServiceCatalogPage = streamingCatalogs(listOf(library), settings, page).getValue(library)

    private suspend fun serviceDirectory(region: String, kind: TitleKind): List<ProviderInfo> =
        tmdb.get(
            "watch/providers/${kind.path}", mapOf("watch_region" to region),
            TmdbProviderList.serializer(), TmdbClient.LONG_TTL,
        ).results.map(TmdbMappers::provider)

    private suspend fun serviceCatalog(
        region: String,
        kind: TitleKind,
        ids: Set<Int>,
        settings: CatalogSettings,
        page: Int,
    ): CatalogRowPage {
        val params = mapOf(
            "language" to settings.apiLanguage,
            "watch_region" to region,
            "with_watch_providers" to ids.sorted().joinToString("|"),
            "with_watch_monetization_types" to "flatrate|free|ads",
            "sort_by" to "popularity.desc",
            "page" to page.takeIf { it > 1 }?.toString(),
        )
        val r = list("discover/${kind.path}", params)
        val items = TmdbMappers.items(r.results, settings.language, kind)
        return CatalogRowPage(items, page < minOf(r.totalPages, MAX_ROW_PAGES))
    }

    /**
     * Date minime (titlu în limba aleasă, poster, fundal) pentru un titlu după id-ul TMDb.
     * Folosit pentru rândurile personale (Trakt); cache 7 zile.
     */
    suspend fun basic(kind: TitleKind, id: Long, settings: CatalogSettings): CatalogItem {
        val isMovie = kind == TitleKind.MOVIE
        val ttl = if (isMovie) TmdbClient.LONG_TTL else TmdbClient.DEFAULT_TTL
        val dto = tmdb.get("${kind.path}/$id", mapOf("language" to settings.apiLanguage), TmdbTitleDetails.serializer(), ttl)
        return CatalogItem(
            id = dto.id,
            kind = kind,
            title = TmdbMappers.displayTitle(
                if (isMovie) dto.title else dto.name,
                if (isMovie) dto.originalTitle else dto.originalName,
                settings.language,
            ),
            year = TmdbMappers.year(if (isMovie) dto.releaseDate else dto.firstAirDate),
            overview = TmdbMappers.cleanOverview(dto.overview).orEmpty(),
            posterUrl = TmdbImages.poster(dto.posterPath),
            backdropUrl = TmdbImages.backdrop(dto.backdropPath),
            rating = dto.voteAverage?.takeIf { it > 0 },
            genreIds = dto.genres.map { it.id },
            episodeCount = if (isMovie) null else totalEpisodeCount(dto),
            origin = TmdbMappers.origin(dto, kind),
            voteCount = dto.voteCount,
        )
    }

    private fun isEmptyStreaming(wp: TmdbWatchProviders?): Boolean =
        Market.entries.all { m ->
            val r = wp?.results?.get(m.code)
            r == null || (r.flatrate.isEmpty() && r.free.isEmpty() && r.ads.isEmpty())
        }

    /** Unde e titlul (RO și US), cu TTL scurt când lista de streaming e goală și fallback pe `networks` la seriale. */
    suspend fun watchAvailability(kind: TitleKind, id: Long): List<MarketAvailability> {
        val path = "${kind.path}/$id/watch/providers"
        val cached = tmdb.getCached(path, emptyMap(), TmdbWatchProviders.serializer(), TmdbClient.DEFAULT_TTL)
        val ttl = if (cached != null && isEmptyStreaming(cached.value)) EMPTY_PROVIDERS_TTL else TmdbClient.DEFAULT_TTL
        val providers = tmdb.get(path, emptyMap(), TmdbWatchProviders.serializer(), ttl)
        val base = Market.entries.map { TmdbMappers.availability(it, providers.results[it.code]) }
        if (kind == TitleKind.TV && base.any { it.flatrate.isEmpty() && it.free.isEmpty() }) {
            val tvDetails = tmdb.getCached("tv/$id", mapOf("language" to "ro-RO"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)?.value
                ?: tmdb.getCached("tv/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)?.value
                ?: runCatching {
                    tmdb.get("tv/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.DEFAULT_TTL)
                }.getOrNull()
            val networks = tvDetails?.networks.orEmpty()
            if (networks.isNotEmpty()) return TmdbMappers.withNetworkFallback(base, networks)
        }
        return base
    }

    /** Fallback opțional prin Streaming Availability API (RO & US). */
    suspend fun fallbackStreamingAvailability(kind: TitleKind, id: Long, apiKey: String): List<MarketAvailability>? =
        streamingAvailability?.fetch(kind, id, apiKey)

    /**
     * Titlurile populare pentru „În curând” și „Noutăți”: filme care apar în următoarele [movieDays] zile sau au
     * apărut în ultimele [recentDays], seriale cu un episod între acum [recentDays] zile și peste [tvDays].
     */
    suspend fun upcomingPopular(settings: CatalogSettings, movieDays: Long, tvDays: Long, recentDays: Long = 0): List<TitleReleases> = supervisorScope {
        val today = java.time.LocalDate.now()
        val lang = settings.apiLanguage
        suspend fun movies(from: java.time.LocalDate, to: java.time.LocalDate): List<TitleReleases> {
            val r = list(
                "discover/movie",
                mapOf(
                    "language" to lang,
                    "primary_release_date.gte" to from.toString(),
                    "primary_release_date.lte" to to.toString(),
                    "sort_by" to "popularity.desc",
                ),
            )
            val dates = r.results.associate { it.id to it.releaseDate }
            return TmdbMappers.items(r.results, settings.language, TitleKind.MOVIE).map {
                TitleReleases(item = it, releaseDate = dates[it.id]?.takeIf { d -> d.isNotBlank() }, lastEpisode = null, nextEpisode = null)
            }
        }
        val upcoming = async { movies(today.plusDays(1), today.plusDays(movieDays)) }
        val recent = async { if (recentDays > 0) movies(today.minusDays(recentDays), today) else emptyList() }
        val shows = async {
            val r = list(
                "discover/tv",
                mapOf(
                    "language" to lang,
                    "air_date.gte" to today.minusDays(recentDays).toString(),
                    "air_date.lte" to today.plusDays(tvDays).toString(),
                    "sort_by" to "popularity.desc",
                ),
            )
            // Episodul următor vine din detaliile serialului (păstrate în cache).
            val gate = Semaphore(4)
            TmdbMappers.items(r.results, settings.language, TitleKind.TV).take(20).map { item ->
                async {
                    gate.withPermit {
                        runCatching { releases(TitleKind.TV, item.id, settings) }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val m = runCatching { upcoming.await() }.getOrDefault(emptyList()) + runCatching { recent.await() }.getOrDefault(emptyList())
        val t = runCatching { shows.await() }.getOrDefault(emptyList())
        m + t
    }

    /** Titlul cu datele de lansare (pentru „Noutăți” și „În curând” din Acasă); se reîmprospătează la 6 ore. */
    suspend fun releases(kind: TitleKind, id: Long, settings: CatalogSettings): TitleReleases {
        val dto = tmdb.get("${kind.path}/$id", mapOf("language" to settings.apiLanguage), TmdbTitleDetails.serializer(), TmdbClient.DEFAULT_TTL)
        val isMovie = kind == TitleKind.MOVIE
        val item = CatalogItem(
            id = dto.id,
            kind = kind,
            title = TmdbMappers.displayTitle(
                if (isMovie) dto.title else dto.name,
                if (isMovie) dto.originalTitle else dto.originalName,
                settings.language,
            ),
            year = TmdbMappers.year(if (isMovie) dto.releaseDate else dto.firstAirDate),
            overview = TmdbMappers.cleanOverview(dto.overview).orEmpty(),
            posterUrl = TmdbImages.poster(dto.posterPath),
            backdropUrl = TmdbImages.backdrop(dto.backdropPath),
            rating = dto.voteAverage?.takeIf { it > 0 },
            genreIds = dto.genres.map { it.id },
            episodeCount = dto.numberOfEpisodes,
            origin = TmdbMappers.origin(dto, kind),
            voteCount = dto.voteCount,
        )
        fun air(e: ro.ak.vodunify.core.tmdb.TmdbEpisodeRef?) = e?.let { EpisodeAir(it.seasonNumber, it.episodeNumber, it.name, it.airDate) }
        return TitleReleases(
            item = item,
            releaseDate = if (isMovie) dto.releaseDate?.takeIf { it.isNotBlank() } else null,
            lastEpisode = air(dto.lastEpisodeToAir),
            nextEpisode = air(dto.nextEpisodeToAir),
        )
    }

    // ---------- Detalii ----------

    private fun detailsParams(settings: CatalogSettings): Map<String, String?> {
        val append = buildList {
            add("credits"); add("watch/providers"); add("recommendations"); add("external_ids"); add("videos"); add("images"); add("keywords")
        }.joinToString(",")
        return mapOf(
            "language" to settings.apiLanguage,
            "append_to_response" to append,
            "include_video_language" to "ro,en,null",
            "include_image_language" to logoLanguages(settings),
        )
    }

    /** Detaliile din cache-ul local (inclusiv expirate), pentru afișare instantanee înainte de reîmprospătare. */
    suspend fun cachedDetails(kind: TitleKind, id: Long, settings: CatalogSettings): CachedValue<TitleDetails>? {
        val params = detailsParams(settings)
        val cached = tmdb.getCached("${kind.path}/$id", params, TmdbTitleDetails.serializer())
            ?: return null
        val dto = cached.value
        val fresh = if (cached.fresh && isEmptyStreaming(dto.watchProviders)) {
            tmdb.getCached("${kind.path}/$id", params, TmdbTitleDetails.serializer(), EMPTY_PROVIDERS_TTL)?.fresh ?: false
        } else {
            cached.fresh
        }
        val overview = TmdbMappers.cleanOverview(dto.overview) ?: if (settings.language == ContentLanguage.ROMANIAN) {
            tmdb.getCached("${kind.path}/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer())
                ?.value?.overview?.let(TmdbMappers::cleanOverview).orEmpty()
        } else {
            ""
        }
        return CachedValue(mapDetails(kind, dto, overview, settings), fresh)
    }

    suspend fun details(kind: TitleKind, id: Long, settings: CatalogSettings): TitleDetails {
        val params = detailsParams(settings)
        val cached = tmdb.getCached("${kind.path}/$id", params, TmdbTitleDetails.serializer())
        val ttl = if (cached != null && isEmptyStreaming(cached.value.watchProviders)) EMPTY_PROVIDERS_TTL else TmdbClient.DEFAULT_TTL
        val dto = tmdb.get("${kind.path}/$id", params, TmdbTitleDetails.serializer(), ttl)
        // Multe titluri nu au descriere în română: cădem pe engleză.
        val overview = TmdbMappers.cleanOverview(dto.overview) ?: if (settings.language == ContentLanguage.ROMANIAN) {
            runCatching {
                tmdb.get("${kind.path}/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer()).overview.let(TmdbMappers::cleanOverview)
            }.getOrNull().orEmpty()
        } else {
            ""
        }

        val details = mapDetails(kind, dto, overview, settings)
        runCatching { persist(details) } // cache-ul local nu trebuie să blocheze afișarea
        return details
    }

    /** Detalii după un singur apel TMDb (descrierea de rezervă în engleză se poate aduce separat, fără a bloca ecranul). */
    suspend fun detailsFast(kind: TitleKind, id: Long, settings: CatalogSettings): TitleDetails {
        val params = detailsParams(settings)
        val cached = tmdb.getCached("${kind.path}/$id", params, TmdbTitleDetails.serializer())
        val ttl = if (cached != null && isEmptyStreaming(cached.value.watchProviders)) EMPTY_PROVIDERS_TTL else TmdbClient.DEFAULT_TTL
        val dto = tmdb.get("${kind.path}/$id", params, TmdbTitleDetails.serializer(), ttl)
        val overview = TmdbMappers.cleanOverview(dto.overview) ?: if (settings.language == ContentLanguage.ROMANIAN) {
            tmdb.getCached("${kind.path}/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer())
                ?.value?.overview?.let(TmdbMappers::cleanOverview).orEmpty()
        } else {
            ""
        }
        val details = mapDetails(kind, dto, overview, settings)
        runCatching { persist(details) }
        return details
    }

    suspend fun englishOverview(kind: TitleKind, id: Long): String? = runCatching {
        tmdb.get("${kind.path}/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer())
            .overview.let(TmdbMappers::cleanOverview)
    }.getOrNull()

    private fun mapDetails(kind: TitleKind, dto: TmdbTitleDetails, overview: String, settings: CatalogSettings): TitleDetails {
        val isMovie = kind == TitleKind.MOVIE
        val translated = if (isMovie) dto.title else dto.name
        val original = if (isMovie) dto.originalTitle else dto.originalName
        val title = TmdbMappers.displayTitle(translated, original, settings.language)
        val item = CatalogItem(
            id = dto.id,
            kind = kind,
            title = title,
            year = TmdbMappers.year(if (isMovie) dto.releaseDate else dto.firstAirDate),
            overview = overview,
            posterUrl = TmdbImages.posterLarge(dto.posterPath),
            backdropUrl = TmdbImages.backdrop(dto.backdropPath),
            rating = dto.voteAverage?.takeIf { it > 0 },
            genreIds = dto.genres.map { it.id },
            voteCount = dto.voteCount,
        )
        val credits = dto.credits
        val crew = mapTitleCrew(credits, dto.createdBy)

        val studios = buildList {
            dto.networks.forEach { add(StudioRef(it.id, StudioKind.NETWORK, it.name, TmdbImages.logo(it.logoPath))) }
            dto.productionCompanies.forEach { add(StudioRef(it.id, StudioKind.COMPANY, it.name, TmdbImages.logo(it.logoPath))) }
        }

        val videos = dto.videos?.results.orEmpty()
            .filter {
                it.site.equals("YouTube", ignoreCase = true) &&
                    it.key.isNotBlank() &&
                    it.type in ALLOWED_VIDEO_TYPES
            }
            .sortedWith(compareBy({ videoTypePriority(it.type) }, { !it.official }))
            .distinctBy { it.key }
            .map { v ->
                TitleVideo(
                    key = v.key,
                    name = v.name?.takeIf { n -> n.isNotBlank() } ?: videoTypeLabel(v.type),
                    type = v.type,
                    official = v.official,
                )
            }
        val trailer = videos.firstOrNull()?.key

        return TitleDetails(
            item = item,
            originalTitle = original?.takeIf { it != title },
            tagline = dto.tagline?.takeIf { it.isNotBlank() },
            genres = dto.genres.map { it.name },
            runtimeMinutes = dto.runtime ?: dto.episodeRunTime.firstOrNull(),
            seasonCount = dto.numberOfSeasons,
            episodeCount = dto.numberOfEpisodes,
            status = dto.status,
            voteCount = dto.voteCount,
            cast = credits?.cast.orEmpty().sortedBy { it.order }.take(60)
                .map { PersonSummary(it.id, it.name, TmdbImages.profile(it.profilePath), it.character) },
            crew = crew,
            studios = studios,
            seasons = dto.seasonSummaries(),
            availability = TmdbMappers.availabilityFor(dto),
            recommendations = TmdbMappers.items(dto.recommendations?.results.orEmpty(), settings.language, kind),
            imdbId = dto.imdbId ?: dto.externalIds?.imdbId,
            trailerYoutubeKey = trailer,
            nextEpisode = dto.nextEpisodeToAir?.let { e ->
                "Următorul episod: " + "S%02dE%02d".format(e.seasonNumber, e.episodeNumber) + (e.airDate?.let { " · $it" } ?: "")
            },
            logoUrl = TmdbImages.titleLogo(TmdbMappers.logoPath(dto.images?.logos.orEmpty(), settings.logoLanguage)),
            lastAiredEpisode = dto.lastEpisodeToAir?.let { EpisodeAir(it.seasonNumber, it.episodeNumber, it.name, it.airDate) },
            recommendationsHasMore = (dto.recommendations?.page ?: 1) < minOf(dto.recommendations?.totalPages ?: 1, 20),
            genreItems = dto.genres.map { Genre(it.id, it.name.replaceFirstChar { c -> c.uppercase() }) },
            videos = videos,
            collectionId = dto.belongsToCollection?.id,
            collectionName = dto.belongsToCollection?.name,
            releaseDate = (if (isMovie) dto.releaseDate else dto.firstAirDate)?.takeIf { it.isNotBlank() },
            lastAirDate = dto.lastAirDate?.takeIf { it.isNotBlank() },
            budget = dto.budget?.takeIf { it > 0L },
            revenue = dto.revenue?.takeIf { it > 0L },
            productionCountries = mapProductionCountries(dto),
            spokenLanguages = mapSpokenLanguages(dto),
            originalLanguage = dto.originalLanguage?.takeIf { it.isNotBlank() }?.let(::roLanguageName),
            showType = dto.type?.takeIf { it.isNotBlank() },
            keywords = mapKeywords(dto),
            networkNames = dto.networks.map { it.name }.filter { it.isNotBlank() }.distinct(),
        )
    }

    suspend fun collection(id: Long, settings: CatalogSettings): TitleCollection {
        val dto = tmdb.get(
            "collection/$id",
            mapOf("language" to settings.apiLanguage),
            TmdbCollectionDetails.serializer(),
            TmdbClient.LONG_TTL,
        )
        val sorted = dto.parts.sortedWith(
            compareBy<TmdbListItem> { it.releaseDate.isNullOrBlank() }.thenBy { it.releaseDate },
        )
        val parts = TmdbMappers.items(sorted, settings.language, TitleKind.MOVIE)
        return TitleCollection(dto.id, dto.name, parts)
    }

    suspend fun voyoIds(kind: TitleKind, page: Int = 1): List<Long> = voyo.ids(kind, page)

    /** Încarcă pagina următoare de recomandări pentru pagina Detalii (infinite scroll). */
    suspend fun recommendations(kind: TitleKind, id: Long, settings: CatalogSettings, page: Int): CatalogRowPage {
        val r = list("${kind.path}/$id/recommendations", mapOf("language" to settings.apiLanguage, "page" to page.toString()))
        return CatalogRowPage(TmdbMappers.items(r.results, settings.language, kind), page < minOf(r.totalPages, 20))
    }

    private fun logoLanguages(settings: CatalogSettings) = "${settings.logoLanguage},en,null"

    /** Sigla unui titlu, pentru hero-ul din Acasă (cache lung: siglele nu se schimbă). Null = fără siglă. */
    suspend fun logoUrl(kind: TitleKind, id: Long, settings: CatalogSettings): String? {
        val images = tmdb.get(
            "${kind.path}/$id/images",
            mapOf("include_image_language" to logoLanguages(settings)),
            TmdbImageList.serializer(),
            TmdbClient.LONG_TTL,
        )
        return TmdbImages.titleLogo(TmdbMappers.logoPath(images.logos, settings.logoLanguage))
    }

    /** Salvează titlul în `media` și disponibilitatea pe piață în `availability`. */
    private suspend fun persist(details: TitleDetails) {
        val now = System.currentTimeMillis()
        val existing = mediaDao.get(details.item.mediaKey)
        mediaDao.upsert(
            listOf(
                MediaEntity(
                    key = details.item.mediaKey,
                    type = details.item.kind.path,
                    title = details.item.title,
                    year = details.item.year,
                    tmdbId = details.item.id,
                    imdbId = details.imdbId,
                    traktId = existing?.traktId,
                    simklId = existing?.simklId,
                    posterUrl = details.item.posterUrl,
                    backdropUrl = details.item.backdropUrl,
                    overview = details.item.overview,
                    updatedAt = now,
                ),
            ),
        )
        persistAvailability(details.item.kind, details.item.id, details.availability, now)
    }

    suspend fun persistAvailability(
        kind: TitleKind,
        id: Long,
        availability: List<MarketAvailability>,
        now: Long = System.currentTimeMillis(),
    ) {
        val key = mediaKey(kind, id)
        fun enc(list: List<ProviderInfo>) = list.joinToString("|") { "${it.id}:${it.name.replace("|", "/")}" }
        availabilityDao.upsert(
            availability.map {
                AvailabilityEntity(
                    mediaKey = key,
                    market = it.market.code,
                    link = it.link,
                    flatrate = enc(it.flatrate),
                    free = enc(it.free),
                    rent = enc(it.rent),
                    buy = enc(it.buy),
                    updatedAt = now,
                )
            },
        )
    }

    suspend fun season(tvId: Long, number: Int, settings: CatalogSettings): Season {
        val dto = tmdb.get("tv/$tvId/season/$number", mapOf("language" to settings.apiLanguage), TmdbSeasonDetails.serializer())
        return Season(
            number = dto.seasonNumber,
            name = dto.name ?: "Sezonul $number",
            overview = TmdbMappers.cleanOverview(dto.overview).orEmpty(),
            episodes = dto.episodes.map {
                Episode(
                    season = it.seasonNumber,
                    number = it.episodeNumber,
                    name = it.name?.takeIf { n -> n.isNotBlank() } ?: "Episodul ${it.episodeNumber}",
                    overview = TmdbMappers.cleanOverview(it.overview).orEmpty(),
                    stillUrl = TmdbImages.still(it.stillPath),
                    airDate = it.airDate,
                    runtimeMinutes = it.runtime,
                    rating = it.voteAverage?.takeIf { v -> v > 0 },
                )
            },
        )
    }

    /** Detalii complete despre un episod (distribuție, guest stars, echipă, cadre, id IMDb). */
    suspend fun episodeDetails(tvId: Long, season: Int, episode: Int, settings: CatalogSettings): EpisodeDetails {
        val dto = tmdb.get(
            "tv/$tvId/season/$season/episode/$episode",
            mapOf(
                "language" to settings.apiLanguage,
                "append_to_response" to "credits,external_ids,images",
            ),
            TmdbEpisodeDetails.serializer(),
            TmdbClient.LONG_TTL,
        )
        val overview = TmdbMappers.cleanOverview(dto.overview) ?: if (settings.language == ContentLanguage.ROMANIAN) {
            runCatching {
                tmdb.get(
                    "tv/$tvId/season/$season/episode/$episode",
                    mapOf("language" to "en-US"),
                    TmdbEpisodeDetails.serializer(),
                    TmdbClient.LONG_TTL,
                ).overview.let(TmdbMappers::cleanOverview)
            }.getOrNull().orEmpty()
        } else {
            ""
        }
        return mapEpisodeDetails(dto, overview)
    }

    // ---------- Persoane și studiouri ----------

    private fun personParams(settings: CatalogSettings): Map<String, String?> =
        mapOf("language" to settings.apiLanguage, "append_to_response" to "combined_credits,images,external_ids")

    private fun mapPersonDetails(dto: TmdbPersonDetails, bio: String, settings: CatalogSettings): PersonDetails {
        val credits = dto.combinedCredits
        val groups = mapPersonCreditGroups(
            cast = credits?.cast.orEmpty(),
            crew = credits?.crew.orEmpty(),
            language = settings.language,
            primaryDepartment = dto.knownForDepartment,
        )
        val all = (credits?.cast.orEmpty() + credits?.crew.orEmpty())
            .sortedByDescending { it.popularity ?: 0.0 }
        val items = TmdbMappers.items(all, settings.language).distinctBy { it.mediaKey }
        val alsoKnownAs = dto.alsoKnownAs
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals(dto.name, ignoreCase = true) && isLatinText(it) }
            .distinct()
            .take(4)
        val profilePaths = buildList {
            dto.profilePath?.takeIf { it.isNotBlank() }?.let(::add)
            dto.images?.profiles.orEmpty()
                .sortedByDescending { it.voteAverage ?: 0.0 }
                .map { it.filePath }
                .filter { it.isNotBlank() }
                .forEach(::add)
        }.distinct().take(20)
        val photos = profilePaths.mapNotNull { path ->
            val thumb = TmdbImages.profileLarge(path) ?: return@mapNotNull null
            val full = TmdbImages.url("original", path) ?: thumb
            PersonPhoto(thumbUrl = thumb, fullUrl = full, year = null, caption = "Portret", source = "tmdb")
        }
        return PersonDetails(
            id = dto.id,
            name = dto.name,
            biography = bio,
            birthday = dto.birthday,
            deathday = dto.deathday,
            placeOfBirth = dto.placeOfBirth,
            profileUrl = TmdbImages.url("h632", dto.profilePath),
            department = dto.knownForDepartment,
            movies = items.filter { it.kind == TitleKind.MOVIE },
            shows = items.filter { it.kind == TitleKind.TV },
            credits = items,
            creditGroups = groups,
            alsoKnownAs = alsoKnownAs,
            imdbId = dto.externalIds?.imdbId?.takeIf { it.isNotBlank() },
            wikidataId = dto.externalIds?.wikidataId?.takeIf { it.isNotBlank() },
            photos = photos,
        )
    }

    /** Cadre din filme și seriale în care apare persoana (cu anul și titlul producției). */
    suspend fun personTaggedPhotos(personId: Long): List<PersonPhoto> {
        val page = tmdb.get(
            "person/$personId/tagged_images",
            emptyMap(),
            TmdbTaggedImagePage.serializer(),
            TmdbClient.LONG_TTL,
        )
        return mapTaggedPersonPhotos(page.results)
    }

    /** Detaliile persoanei din cache-ul local (inclusiv expirate), pentru afișare instantanee. */
    suspend fun cachedPerson(id: Long, settings: CatalogSettings): CachedValue<PersonDetails>? {
        val cached = tmdb.getCached("person/$id", personParams(settings), TmdbPersonDetails.serializer())
            ?: return null
        val dto = cached.value
        val bio = dto.biography?.takeIf { it.isNotBlank() } ?: if (settings.language == ContentLanguage.ROMANIAN) {
            tmdb.getCached("person/$id", mapOf("language" to "en-US"), TmdbPersonDetails.serializer())
                ?.value?.biography.orEmpty()
        } else {
            ""
        }
        return CachedValue(mapPersonDetails(dto, bio, settings), cached.fresh)
    }

    suspend fun person(id: Long, settings: CatalogSettings): PersonDetails {
        val dto = tmdb.get("person/$id", personParams(settings), TmdbPersonDetails.serializer())
        val bio = dto.biography?.takeIf { it.isNotBlank() } ?: if (settings.language == ContentLanguage.ROMANIAN) {
            runCatching { tmdb.get("person/$id", mapOf("language" to "en-US"), TmdbPersonDetails.serializer()).biography }
                .getOrNull().orEmpty()
        } else {
            ""
        }
        return mapPersonDetails(dto, bio, settings)
    }

    private fun studioMoviesParams(id: Long, settings: CatalogSettings): Map<String, String?> =
        mapOf("language" to settings.apiLanguage, "sort_by" to "popularity.desc", "with_companies" to id.toString())

    private fun studioShowsParams(kind: StudioKind, id: Long, settings: CatalogSettings): Map<String, String?> =
        mapOf(
            "language" to settings.apiLanguage,
            "sort_by" to "popularity.desc",
            (if (kind == StudioKind.NETWORK) "with_networks" else "with_companies") to id.toString(),
        )

    private fun mapStudioDetails(
        kind: StudioKind,
        dto: TmdbStudioDetails,
        moviePage: TmdbPage<TmdbListItem>?,
        showPage: TmdbPage<TmdbListItem>,
        settings: CatalogSettings,
    ) = StudioDetails(
        ref = StudioRef(dto.id, kind, dto.name, TmdbImages.url("w300", dto.logoPath)),
        description = dto.description?.takeIf { it.isNotBlank() },
        headquarters = dto.headquarters?.takeIf { it.isNotBlank() },
        country = dto.originCountry?.takeIf { it.isNotBlank() },
        movies = moviePage?.results?.let { TmdbMappers.items(it, settings.language, TitleKind.MOVIE) }.orEmpty(),
        shows = TmdbMappers.items(showPage.results, settings.language, TitleKind.TV),
        moviesHasMore = moviePage != null && moviePage.page < minOf(moviePage.totalPages, MAX_ROW_PAGES),
        showsHasMore = showPage.page < minOf(showPage.totalPages, MAX_ROW_PAGES),
    )

    /** Detaliile studioului / rețelei TV din cache-ul local (inclusiv expirate), pentru afișare instantanee. */
    suspend fun cachedStudio(kind: StudioKind, id: Long, settings: CatalogSettings): CachedValue<StudioDetails>? {
        val pageSerializer = TmdbPage.serializer(TmdbListItem.serializer())
        val info = tmdb.getCached("${kind.path}/$id", emptyMap(), TmdbStudioDetails.serializer(), TmdbClient.LONG_TTL)
            ?: return null
        val showPage = tmdb.getCached("discover/tv", studioShowsParams(kind, id, settings), pageSerializer)
            ?: return null
        val moviePage = if (kind == StudioKind.COMPANY) {
            tmdb.getCached("discover/movie", studioMoviesParams(id, settings), pageSerializer) ?: return null
        } else {
            null
        }
        val fresh = info.fresh && showPage.fresh && (moviePage?.fresh ?: true)
        return CachedValue(mapStudioDetails(kind, info.value, moviePage?.value, showPage.value, settings), fresh)
    }

    suspend fun studio(kind: StudioKind, id: Long, settings: CatalogSettings): StudioDetails = coroutineScope {
        val info = async { tmdb.get("${kind.path}/$id", emptyMap(), TmdbStudioDetails.serializer(), TmdbClient.LONG_TTL) }
        val movies = if (kind == StudioKind.COMPANY) {
            async { list("discover/movie", studioMoviesParams(id, settings)) }
        } else {
            null
        }
        val shows = async {
            list("discover/tv", studioShowsParams(kind, id, settings))
        }
        mapStudioDetails(kind, info.await(), movies?.await(), shows.await(), settings)
    }

    /** Încarcă pagina următoare de filme sau seriale ale unui studio / rețea TV (infinite scroll). */
    suspend fun studioPage(
        kind: StudioKind,
        id: Long,
        titleKind: TitleKind,
        settings: CatalogSettings,
        page: Int,
    ): CatalogRowPage {
        val filterParam = if (titleKind == TitleKind.TV && kind == StudioKind.NETWORK) "with_networks" else "with_companies"
        val r = list(
            "discover/${titleKind.path}",
            mapOf("language" to settings.apiLanguage, "sort_by" to "popularity.desc", filterParam to id.toString(), "page" to page.toString()),
        )
        return CatalogRowPage(TmdbMappers.items(r.results, settings.language, titleKind), page < minOf(r.totalPages, MAX_ROW_PAGES))
    }

    // ---------- Căutare ----------

    /** Genurile combinate pentru filme și seriale (Descoperă), distincte după ID și nume normalizat. */
    suspend fun discoverGenres(settings: CatalogSettings): List<Genre> = coroutineScope {
        val m = async { genresFor(TitleKind.MOVIE, settings) }
        val t = async { genresFor(TitleKind.TV, settings) }
        (m.await() + t.await())
            .distinctBy { it.id }
            .distinctBy { normalizeGenreName(it.name) }
            .sortedBy { it.name }
    }

    suspend fun genresFor(kind: TitleKind, settings: CatalogSettings): List<Genre> =
        tmdb.get("genre/${kind.path}/list", mapOf("language" to settings.apiLanguage), TmdbGenreList.serializer(), TmdbClient.LONG_TTL)
            .genres.map { Genre(it.id, it.name.replaceFirstChar { c -> c.uppercase() }) }.sortedBy { it.name }

    private suspend fun cachedGenresFor(kind: TitleKind, settings: CatalogSettings): List<Genre>? =
        tmdb.getCached("genre/${kind.path}/list", mapOf("language" to settings.apiLanguage), TmdbGenreList.serializer(), TmdbClient.LONG_TTL)
            ?.value?.genres?.map { Genre(it.id, it.name.replaceFirstChar { c -> c.uppercase() }) }?.sortedBy { it.name }

    private fun normalizeGenreName(name: String): String =
        Normalizer.normalize(name.trim().lowercase(), Normalizer.Form.NFD)
            .replace(DIACRITICS_RE, "")
            .replace(WHITESPACE_RE, " ")

    /** Descoperă: răspunsul din cache-ul local (zero apeluri de rețea), pentru afișare instantanee la schimbarea filtrelor. */
    suspend fun cachedDiscoverKind(
        kind: TitleKind,
        filters: DiscoverFilters,
        settings: CatalogSettings,
        page: Int,
        knownGenres: Map<TitleKind, List<Genre>> = emptyMap(),
    ): CachedValue<SearchPage>? {
        if (filters.service.isVoyo()) return null
        val resolved = if (filters.genreId != null) {
            val movieGenres = knownGenres[TitleKind.MOVIE]?.takeIf { it.isNotEmpty() }
                ?: cachedGenresFor(TitleKind.MOVIE, settings).orEmpty()
            val tvGenres = knownGenres[TitleKind.TV]?.takeIf { it.isNotEmpty() }
                ?: cachedGenresFor(TitleKind.TV, settings).orEmpty()
            val genreMap = buildMap<TitleKind, List<Genre>> {
                if (movieGenres.isNotEmpty()) put(TitleKind.MOVIE, movieGenres)
                if (tvGenres.isNotEmpty()) put(TitleKind.TV, tvGenres)
            }
            DiscoverGenreResolver.resolveForKind(kind, filters.genreId, genreMap)
        } else {
            ResolvedGenreFilter()
        }
        if (!resolved.supported) return CachedValue(SearchPage(emptyList(), page, 1), fresh = true)
        val cached = tmdb.getCached(
            "discover/${kind.path}",
            DiscoverQuery.params(
                filters,
                page,
                settings.apiLanguage,
                targetKind = kind,
                withGenresOverride = resolved.withGenres,
                withKeywordsOverride = resolved.withKeywords,
            ) + ("include_adult" to "false"),
            pageSerializer,
        ) ?: return null
        val r = cached.value
        val items = TmdbMappers.items(r.results, settings.language, kind)
        return CachedValue(SearchPage(items.map { SearchResult.Title(it) }, r.page, minOf(r.totalPages, 500)), cached.fresh)
    }

    /** Descoperă: /discover pentru un singur tip ([TitleKind.MOVIE] sau [TitleKind.TV]), o pagină. */
    suspend fun discoverKind(kind: TitleKind, filters: DiscoverFilters, settings: CatalogSettings, page: Int): SearchPage {
        if (filters.service.isVoyo() && filters.service?.market != Market.RO) {
            return SearchPage(emptyList(), page, 1)
        }
        val isVoyo = filters.service.isVoyo()
        val resolved = if (filters.genreId != null) {
            val genreMap = if (isVoyo) {
                val m = cachedGenresFor(TitleKind.MOVIE, settings).orEmpty()
                val t = cachedGenresFor(TitleKind.TV, settings).orEmpty()
                buildMap<TitleKind, List<Genre>> {
                    if (m.isNotEmpty()) put(TitleKind.MOVIE, m)
                    if (t.isNotEmpty()) put(TitleKind.TV, t)
                }
            } else {
                coroutineScope {
                    suspend fun safeGenres(tk: TitleKind): List<Genre> = try {
                        genresFor(tk, settings)
                    } catch (e: TmdbNotConfiguredException) {
                        throw e
                    } catch (e: TmdbUnauthorizedException) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val m = async { safeGenres(TitleKind.MOVIE) }
                    val t = async { safeGenres(TitleKind.TV) }
                    mapOf(TitleKind.MOVIE to m.await(), TitleKind.TV to t.await())
                }
            }
            DiscoverGenreResolver.resolveForKind(kind, filters.genreId, genreMap)
        } else {
            ResolvedGenreFilter()
        }
        if (!resolved.supported) return SearchPage(emptyList(), page, 1)
        if (isVoyo) {
            return discoverVoyoKind(kind, filters, settings, page)
        }
        val r = list(
            "discover/${kind.path}",
            DiscoverQuery.params(
                filters,
                page,
                settings.apiLanguage,
                targetKind = kind,
                withGenresOverride = resolved.withGenres,
                withKeywordsOverride = resolved.withKeywords,
            ),
        )
        val items = TmdbMappers.items(r.results, settings.language, kind)
        return SearchPage(items.map { SearchResult.Title(it) }, r.page, minOf(r.totalPages, 500))
    }

    private suspend fun discoverVoyoKind(
        kind: TitleKind,
        filters: DiscoverFilters,
        settings: CatalogSettings,
        page: Int,
    ): SearchPage {
        val ids = voyo.ids(kind, page)
        if (ids.isEmpty()) return SearchPage(emptyList(), page, page)
        val gate = Semaphore(6)
        val firstError = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
        val hydrated = coroutineScope {
            ids.map { id ->
                async {
                    try {
                        gate.withPermit { basic(kind, id, settings) }
                    } catch (e: TmdbNotConfiguredException) {
                        throw e
                    } catch (e: TmdbUnauthorizedException) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        firstError.compareAndSet(null, e)
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (hydrated.isEmpty()) firstError.get()?.let { throw it }
        val filtered = hydrated.filter { item ->
            if (!DiscoverGenreResolver.matchesGenre(filters.genreId, item.genreIds, kind)) return@filter false
            val y = item.year
            if (filters.period.from != null && (y == null || y < filters.period.from.year)) return@filter false
            if (filters.period.to != null && (y == null || y > filters.period.to.year)) return@filter false
            if (filters.minRating != null && (item.rating == null || item.rating < filters.minRating)) return@filter false
            if (filters.minVotes != null && (item.voteCount == null || item.voteCount < filters.minVotes)) return@filter false
            if (filters.country != null && filters.country !in item.origin.countries) return@filter false
            if (filters.language != null && !item.origin.language.equals(filters.language, ignoreCase = true)) return@filter false
            true
        }
        val sorted = when (filters.sort) {
            DiscoverSort.POPULAR -> filtered
            DiscoverSort.TOP_RATED -> filtered.sortedByDescending { it.rating ?: 0.0 }
            DiscoverSort.NEWEST -> filtered.sortedByDescending { it.year ?: 0 }
            DiscoverSort.MOST_VOTED -> filtered.sortedByDescending { it.voteCount ?: 0 }
        }
        val totalPages = if (ids.isNotEmpty() && page < MAX_ROW_PAGES) page + 1 else page
        return SearchPage(sorted.map { SearchResult.Title(it) }, page, totalPages)
    }

    private fun DiscoverService?.isVoyo(): Boolean =
        this != null && (
            serviceId == StreamingService.VOYO.id ||
                (name.equals("VOYO", ignoreCase = true) && providerIds == StreamingService.VOYO.tmdbProviderIds)
            )

    suspend fun genres(settings: CatalogSettings): List<Genre> = coroutineScope {
        val params = mapOf("language" to settings.apiLanguage)
        val m = async { tmdb.get("genre/movie/list", params, TmdbGenreList.serializer(), TmdbClient.LONG_TTL) }
        val t = async { tmdb.get("genre/tv/list", params, TmdbGenreList.serializer(), TmdbClient.LONG_TTL) }
        (m.await().genres + t.await().genres)
            .distinctBy { it.id }
            .map { Genre(it.id, it.name.replaceFirstChar { c -> c.uppercase() }) }
            .sortedBy { it.name }
    }

    /** Căutare independentă pentru filme, cu paginare orizontală. */
    suspend fun searchMovies(
        query: String,
        genreId: Int? = null,
        year: Int? = null,
        minRating: Int? = null,
        settings: CatalogSettings,
        page: Int = 1,
    ): SearchPage {
        val q = query.trim()
        val lang = settings.apiLanguage
        val l = settings.language
        val yearStr = year?.toString()
        val pageStr = page.toString()

        if (q.isEmpty()) {
            if (genreId == null && year == null && minRating == null) {
                return SearchPage(emptyList(), 1, 1)
            }
            val resolved = DiscoverGenreResolver.resolveForKind(TitleKind.MOVIE, genreId)
            if (!resolved.supported) return SearchPage(emptyList(), 1, 1)
            val params = mutableMapOf(
                "language" to lang,
                "sort_by" to "popularity.desc",
                "page" to pageStr,
                "vote_count.gte" to "20",
            )
            resolved.withGenres?.let { params["with_genres"] = it }
            resolved.withKeywords?.let { params["with_keywords"] = it }
            yearStr?.let { params["primary_release_year"] = it }
            minRating?.let { params["vote_average.gte"] = it.toString() }

            val r = list("discover/movie", params)
            val items = TmdbMappers.items(r.results, l, TitleKind.MOVIE)
            return SearchPage(items.map { SearchResult.Title(it) }, r.page, minOf(r.totalPages, 500))
        }

        val params = mutableMapOf(
            "query" to q,
            "language" to lang,
            "page" to pageStr,
        )
        yearStr?.let { params["primary_release_year"] = it }
        val r = list("search/movie", params, ttl = TmdbClient.DEFAULT_TTL)
        val filtered = r.results.mapNotNull { dto ->
            if (dto.adult) return@mapNotNull null
            val item = TmdbMappers.item(dto, l, TitleKind.MOVIE) ?: return@mapNotNull null
            if (!DiscoverGenreResolver.matchesGenre(genreId, item.genreIds, TitleKind.MOVIE)) return@mapNotNull null
            if (year != null && item.year != year) return@mapNotNull null
            if (minRating != null && (item.rating == null || item.rating < minRating)) return@mapNotNull null
            SearchResult.Title(item)
        }
        return SearchPage(filtered, r.page, r.totalPages)
    }

    /** Căutare independentă pentru seriale, cu paginare orizontală. */
    suspend fun searchShows(
        query: String,
        genreId: Int? = null,
        year: Int? = null,
        minRating: Int? = null,
        settings: CatalogSettings,
        page: Int = 1,
    ): SearchPage {
        val q = query.trim()
        val lang = settings.apiLanguage
        val l = settings.language
        val yearStr = year?.toString()
        val pageStr = page.toString()

        if (q.isEmpty()) {
            if (genreId == null && year == null && minRating == null) {
                return SearchPage(emptyList(), 1, 1)
            }
            val resolved = DiscoverGenreResolver.resolveForKind(TitleKind.TV, genreId)
            if (!resolved.supported) return SearchPage(emptyList(), 1, 1)
            val params = mutableMapOf(
                "language" to lang,
                "sort_by" to "popularity.desc",
                "page" to pageStr,
                "vote_count.gte" to "20",
            )
            resolved.withGenres?.let { params["with_genres"] = it }
            resolved.withKeywords?.let { params["with_keywords"] = it }
            yearStr?.let { params["first_air_date_year"] = it }
            minRating?.let { params["vote_average.gte"] = it.toString() }

            val r = list("discover/tv", params)
            val items = TmdbMappers.items(r.results, l, TitleKind.TV)
            return SearchPage(items.map { SearchResult.Title(it) }, r.page, minOf(r.totalPages, 500))
        }

        val params = mutableMapOf(
            "query" to q,
            "language" to lang,
            "page" to pageStr,
        )
        yearStr?.let { params["first_air_date_year"] = it }
        val r = list("search/tv", params, ttl = TmdbClient.DEFAULT_TTL)
        val filtered = r.results.mapNotNull { dto ->
            if (dto.adult) return@mapNotNull null
            val item = TmdbMappers.item(dto, l, TitleKind.TV) ?: return@mapNotNull null
            if (!DiscoverGenreResolver.matchesGenre(genreId, item.genreIds, TitleKind.TV)) return@mapNotNull null
            if (year != null && item.year != year) return@mapNotNull null
            if (minRating != null && (item.rating == null || item.rating < minRating)) return@mapNotNull null
            SearchResult.Title(item)
        }
        return SearchPage(filtered, r.page, r.totalPages)
    }

    /** Căutare independentă pentru persoane, cu paginare orizontală. */
    suspend fun searchPeople(
        query: String,
        settings: CatalogSettings,
        page: Int = 1,
    ): SearchPage {
        val q = query.trim()
        val lang = settings.apiLanguage
        val pageStr = page.toString()

        if (q.isEmpty()) {
            return SearchPage(emptyList(), 1, 1)
        }

        val r = list("search/person", mapOf("query" to q, "language" to lang, "page" to pageStr), ttl = TmdbClient.DEFAULT_TTL)
        val results = r.results.mapNotNull { dto ->
            if (dto.adult) null else personResult(dto)
        }
        return SearchPage(results, r.page, r.totalPages)
    }

    /**
     * Căutare după text (titlu sau persoană) cu filtre. Fără text, dar cu filtre,
     * folosește /discover (răsfoire după gen/an).
     */
    suspend fun search(query: String, filters: SearchFilters, settings: CatalogSettings, page: Int = 1): SearchPage {
        val q = query.trim()
        val lang = settings.apiLanguage
        val l = settings.language
        val year = filters.year?.toString()
        val pageStr = page.toString()

        if (q.isEmpty()) {
            if (filters.isEmpty || filters.type == SearchType.PERSON) {
                if (filters.type == SearchType.PERSON) {
                    val r = list("person/popular", mapOf("language" to lang, "page" to pageStr))
                    return SearchPage(r.results.map(::personResult), r.page, r.totalPages)
                }
                return SearchPage(emptyList(), 1, 1)
            }
            return discover(filters, settings, page)
        }

        if (filters.type == SearchType.ALL) {
            return searchAll(q, filters, settings, page)
        }

        val (path, extra) = when (filters.type) {
            SearchType.MOVIE -> "search/movie" to mapOf("primary_release_year" to year)
            SearchType.TV -> "search/tv" to mapOf("first_air_date_year" to year)
            SearchType.PERSON -> "search/person" to emptyMap<String, String?>()
            SearchType.ALL -> error("unreachable")
        }
        val r = list(path, mapOf("query" to q, "language" to lang, "page" to pageStr) + extra, ttl = TmdbClient.DEFAULT_TTL)
        val fallbackKind = when (filters.type) {
            SearchType.MOVIE -> TitleKind.MOVIE
            SearchType.TV -> TitleKind.TV
            else -> null
        }
        val results = mapSearchPage(r, fallbackKind, filters, l)
        return SearchPage(results, r.page, r.totalPages)
    }

    private suspend fun searchAll(
        q: String,
        filters: SearchFilters,
        settings: CatalogSettings,
        page: Int,
    ): SearchPage = supervisorScope {
        val lang = settings.apiLanguage
        val l = settings.language
        val year = filters.year?.toString()
        val pageStr = page.toString()
        val errors = mutableListOf<Throwable>()
        suspend fun safeList(path: String, params: Map<String, String?>): TmdbPage<TmdbListItem>? = try {
            list(path, params, ttl = TmdbClient.DEFAULT_TTL)
        } catch (e: TmdbNotConfiguredException) {
            throw e
        } catch (e: TmdbUnauthorizedException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors += e
            null
        }
        val movieDeferred = async {
            safeList("search/movie", mapOf("query" to q, "language" to lang, "page" to pageStr, "primary_release_year" to year))
        }
        val tvDeferred = async {
            safeList("search/tv", mapOf("query" to q, "language" to lang, "page" to pageStr, "first_air_date_year" to year))
        }
        val personDeferred = if (filters.genreId == null && filters.year == null) {
            async { safeList("search/person", mapOf("query" to q, "language" to lang, "page" to pageStr)) }
        } else {
            null
        }
        val mp = movieDeferred.await()
        val tp = tvDeferred.await()
        val pp = personDeferred?.await()
        if (mp == null && tp == null && pp == null && errors.isNotEmpty()) throw errors.first()
        val movies = mp?.let { mapSearchPage(it, TitleKind.MOVIE, filters, l) }.orEmpty()
        val shows = tp?.let { mapSearchPage(it, TitleKind.TV, filters, l) }.orEmpty()
        val people = pp?.results?.mapNotNull { dto -> if (dto.adult) null else personResult(dto) }.orEmpty()
        SearchPage(
            results = movies + shows + people,
            page = page,
            totalPages = maxOf(mp?.totalPages ?: 1, tp?.totalPages ?: 1, pp?.totalPages ?: 1),
        )
    }

    private fun mapSearchPage(
        r: TmdbPage<TmdbListItem>,
        fallbackKind: TitleKind?,
        filters: SearchFilters,
        language: ContentLanguage,
    ): List<SearchResult> = r.results.mapNotNull { dto ->
        if (dto.mediaType == "person" || filters.type == SearchType.PERSON) {
            if (dto.adult) null else personResult(dto)
        } else {
            TmdbMappers.item(dto, language, fallbackKind)
                ?.takeIf { !dto.adult }
                ?.takeIf { DiscoverGenreResolver.matchesItem(filters.genreId, it.genreIds, it.kind) }
                ?.takeIf { filters.year == null || it.year == filters.year }
                ?.let { SearchResult.Title(it) }
        }
    }

    private suspend fun discover(filters: SearchFilters, settings: CatalogSettings, page: Int): SearchPage = coroutineScope {
        val base = mapOf(
            "language" to settings.apiLanguage,
            "sort_by" to "popularity.desc",
            "page" to page.toString(),
            "vote_count.gte" to "20",
        )
        val wantMovies = filters.type == SearchType.ALL || filters.type == SearchType.MOVIE
        val wantShows = filters.type == SearchType.ALL || filters.type == SearchType.TV
        val movieResolved = DiscoverGenreResolver.resolveForKind(TitleKind.MOVIE, filters.genreId)
        val showResolved = DiscoverGenreResolver.resolveForKind(TitleKind.TV, filters.genreId)
        val m = if (wantMovies && movieResolved.supported) {
            async {
                list(
                    "discover/movie",
                    base + listOfNotNull(
                        movieResolved.withGenres?.let { "with_genres" to it },
                        movieResolved.withKeywords?.let { "with_keywords" to it },
                        "primary_release_year" to filters.year?.toString(),
                    ).toMap(),
                )
            }
        } else {
            null
        }
        val t = if (wantShows && showResolved.supported) {
            async {
                list(
                    "discover/tv",
                    base + listOfNotNull(
                        showResolved.withGenres?.let { "with_genres" to it },
                        showResolved.withKeywords?.let { "with_keywords" to it },
                        "first_air_date_year" to filters.year?.toString(),
                    ).toMap(),
                )
            }
        } else {
            null
        }
        val mp = m?.await()
        val tp = t?.await()
        val movies = mp?.results?.let { TmdbMappers.items(it, settings.language, TitleKind.MOVIE) }.orEmpty()
        val shows = tp?.results?.let { TmdbMappers.items(it, settings.language, TitleKind.TV) }.orEmpty()
        SearchPage(
            TmdbMappers.interleave(movies, shows).map { SearchResult.Title(it) },
            page,
            maxOf(mp?.totalPages ?: 1, tp?.totalPages ?: 1),
        )
    }

    private fun personResult(dto: TmdbListItem) = SearchResult.Person(
        PersonSummary(dto.id, dto.name ?: dto.title ?: "?", TmdbImages.profile(dto.profilePath), dto.knownForDepartment),
        knownFor = dto.knownForDepartment?.let(::departmentLabel),
    )

    private fun departmentLabel(d: String) = when (d) {
        "Acting" -> "Actorie"
        "Directing" -> "Regie"
        "Writing" -> "Scenariu"
        "Production" -> "Producție"
        "Sound" -> "Muzică/sunet"
        else -> d
    }

    suspend fun clearCache() = tmdb.clearCache()

    private companion object {
        const val MAX_ROW_PAGES = 50
        val EMPTY_PROVIDERS_TTL: Long = java.util.concurrent.TimeUnit.MINUTES.toMillis(30)
        val DIACRITICS_RE = Regex("\\p{InCombiningDiacriticalMarks}+")
        val WHITESPACE_RE = Regex("\\s+")
        val ALLOWED_VIDEO_TYPES = setOf("Trailer", "Teaser", "Clip", "Featurette", "Behind the Scenes")

        fun videoTypePriority(type: String): Int = when (type) {
            "Trailer" -> 0
            "Teaser" -> 1
            "Clip" -> 2
            "Featurette" -> 3
            "Behind the Scenes" -> 4
            else -> 5
        }

        fun videoTypeLabel(type: String): String = when (type) {
            "Trailer" -> "Trailer"
            "Teaser" -> "Teaser"
            "Clip" -> "Clip"
            "Featurette" -> "Featurette"
            "Behind the Scenes" -> "În culise"
            else -> type
        }
    }

}

private val CREW_JOB_PRIORITY = listOf(
    "Director",
    "Creator",
    "Screenplay",
    "Writer",
    "Story",
    "Original Music Composer",
    "Music",
    "Producer",
    "Executive Producer",
)

private fun crewJobLabel(job: String?) = when (job) {
    "Director" -> "Regie"
    "Screenplay", "Writer", "Story" -> "Scenariu"
    "Creator" -> "Creator"
    "Producer" -> "Producător"
    "Executive Producer" -> "Producător executiv"
    "Original Music Composer", "Music" -> "Muzică"
    else -> job
}

/** Extrage regizorul, creatorii, scenariștii, compozitorul și producătorii (inclusiv cei fără fotografie). */
internal fun mapTitleCrew(
    credits: ro.ak.vodunify.core.tmdb.TmdbCredits?,
    createdBy: List<ro.ak.vodunify.core.tmdb.TmdbCreator> = emptyList(),
): List<PersonSummary> {
    val raw = credits?.crew.orEmpty()
        .filter { it.job in CREW_JOB_PRIORITY }
        .sortedBy { CREW_JOB_PRIORITY.indexOf(it.job.orEmpty()) }
        .map { Triple(it.id, it.name to TmdbImages.profile(it.profilePath), crewJobLabel(it.job)) } +
        createdBy.map { Triple(it.id, it.name to TmdbImages.profile(it.profilePath), crewJobLabel("Creator")) }
    return raw
        .groupBy { it.first }
        .values
        .map { entries ->
            val first = entries.first()
            val roles = entries.mapNotNull { it.third }.distinct().take(2).joinToString(" · ")
            PersonSummary(first.first, first.second.first, first.second.second, roles.ifBlank { null })
        }
        .take(16)
}

private data class PersonCategorySpec(val id: String, val label: String)

private val PERSON_CATEGORY_ORDER = listOf(
    "acting",
    "directing",
    "creator",
    "writing",
    "production",
    "music",
    "camera",
    "editing",
    "art",
    "costume",
    "vfx",
    "crew",
)

private fun personCrewCategory(job: String?, department: String?): PersonCategorySpec = when {
    job == "Creator" -> PersonCategorySpec("creator", "Creator")
    job in setOf("Director", "Co-Director", "Series Director") || department == "Directing" ->
        PersonCategorySpec("directing", "Regizor")
    job in setOf("Screenplay", "Writer", "Story", "Teleplay", "Author", "Novel", "Characters") || department == "Writing" ->
        PersonCategorySpec("writing", "Scenarist")
    job in setOf("Original Music Composer", "Music", "Composer", "Songs") || department == "Sound" ->
        PersonCategorySpec("music", "Muzică / Sunet")
    job in setOf("Producer", "Executive Producer", "Co-Producer", "Associate Producer", "Showrunner") || department == "Production" ->
        PersonCategorySpec("production", "Producător")
    job == "Director of Photography" || department == "Camera" ->
        PersonCategorySpec("camera", "Imagine")
    department == "Editing" -> PersonCategorySpec("editing", "Montaj")
    department == "Art" -> PersonCategorySpec("art", "Scenografie")
    department == "Costume & Make-Up" -> PersonCategorySpec("costume", "Costume și machiaj")
    department == "Visual Effects" -> PersonCategorySpec("vfx", "Efecte vizuale")
    else -> PersonCategorySpec("crew", "Echipă tehnică")
}

private fun primaryCategoryId(department: String?): String? = when (department) {
    "Acting" -> "acting"
    "Directing" -> "directing"
    "Writing" -> "writing"
    "Production" -> "production"
    "Sound" -> "music"
    "Camera" -> "camera"
    "Editing" -> "editing"
    else -> null
}

/** Grupează filmografia unei persoane pe roluri (Actor, Regizor, Scenarist, Producător etc.), ordonând rolul principal primul. */
internal fun mapPersonCreditGroups(
    cast: List<TmdbListItem>,
    crew: List<TmdbListItem>,
    language: ContentLanguage,
    primaryDepartment: String? = null,
): List<PersonCreditGroup> {
    val actingItems = TmdbMappers.items(
        cast.sortedByDescending { it.popularity ?: 0.0 },
        language,
    ).distinctBy { it.mediaKey }

    val crewGrouped = crew
        .map { dto -> personCrewCategory(dto.job, dto.department) to dto }
        .groupBy { it.first }
        .mapNotNull { (spec, entries) ->
            val items = TmdbMappers.items(
                entries.map { it.second }.sortedByDescending { it.popularity ?: 0.0 },
                language,
            ).distinctBy { it.mediaKey }
            if (items.isEmpty()) null else PersonCreditGroup(spec.id, spec.label, items)
        }

    val allGroups = buildList {
        if (actingItems.isNotEmpty()) add(PersonCreditGroup("acting", "Actor", actingItems))
        addAll(crewGrouped)
    }
    val primaryId = primaryCategoryId(primaryDepartment)
    return allGroups.sortedWith(
        compareBy<PersonCreditGroup> { it.id != primaryId }
            .thenBy { PERSON_CATEGORY_ORDER.indexOf(it.id).let { idx -> if (idx >= 0) idx else Int.MAX_VALUE } },
    )
}

/** Numărul total de episoade ale serialului (fără „Speciale”), inclusiv episoadele anunțate din sezoanele existente. */
internal fun totalEpisodeCount(details: TmdbTitleDetails): Int? {
    val regular = details.seasons.filter { it.seasonNumber > 0 && it.episodeCount > 0 }.sumOf { it.episodeCount }
    return if (regular > 0) regular else details.numberOfEpisodes
}

/**
 * Combină disponibilitatea din TMDb / `networks` cu datele suplimentare (ex. Streaming Availability API):
 * păstrează furnizorii existenți, completează `directUrl` când lipsește și adaugă furnizorii noi.
 */
fun mergeMarketAvailability(
    primary: List<MarketAvailability>,
    supplemental: List<MarketAvailability>,
): List<MarketAvailability> {
    if (supplemental.isEmpty()) return primary
    val suppByMarket = supplemental.associateBy { it.market }
    val primByMarket = primary.associateBy { it.market }
    fun mergeList(base: List<ProviderInfo>, extra: List<ProviderInfo>): List<ProviderInfo> {
        if (extra.isEmpty()) return base
        val enriched = base.map { p ->
            if (!p.directUrl.isNullOrBlank()) return@map p
            val svc = StreamingService.fromProvider(p.id, p.name)
            val match = extra.firstOrNull { e ->
                (svc != null && StreamingService.fromProvider(e.id, e.name) == svc) ||
                    e.name.equals(p.name, ignoreCase = true)
            }
            if (match?.directUrl != null) p.copy(directUrl = match.directUrl) else p
        }.toMutableList()
        val existingServices = enriched.mapNotNull { StreamingService.fromProvider(it.id, it.name) }.toMutableSet()
        val existingNames = enriched.map { it.name.lowercase() }.toMutableSet()
        for (e in extra) {
            val svc = StreamingService.fromProvider(e.id, e.name)
            val already = (svc != null && svc in existingServices) || e.name.lowercase() in existingNames
            if (!already) {
                enriched += e
                if (svc != null) existingServices += svc
                existingNames += e.name.lowercase()
            }
        }
        return enriched
    }
    return Market.entries.mapNotNull { market ->
        val p = primByMarket[market]
        val s = suppByMarket[market]
        when {
            p == null && s == null -> null
            p == null -> s
            s == null -> p
            else -> p.copy(
                link = p.link ?: s.link,
                flatrate = mergeList(p.flatrate, s.flatrate),
                free = mergeList(p.free, s.free),
                rent = mergeList(p.rent, s.rent),
                buy = mergeList(p.buy, s.buy),
            )
        }
    }
}

/** TMDb include sezoane anunțate și episoade care încă nu au apărut. */
internal fun airedEpisodeCount(details: TmdbTitleDetails, today: LocalDate = LocalDate.now()): Int? {
    val seasons = details.seasonSummaries()
    if (seasons.none { it.number > 0 }) return details.numberOfEpisodes
    val last = details.lastEpisodeToAir?.let { EpisodeAir(it.seasonNumber, it.episodeNumber, it.name, it.airDate) }
    return SeriesMarker.airedCounts(seasons, last, today).values.sum()
}

private fun TmdbTitleDetails.seasonSummaries() = seasons.filter { it.episodeCount > 0 }
    .sortedBy { if (it.seasonNumber == 0) Int.MAX_VALUE else it.seasonNumber }
    .map { season ->
        SeasonSummary(
            season.seasonNumber,
            season.name?.takeIf { it.isNotBlank() } ?: if (season.seasonNumber == 0) "Speciale" else "Sezonul ${season.seasonNumber}",
            season.episodeCount,
            TmdbMappers.year(season.airDate),
            season.airDate,
        )
    }

private val RO_DISPLAY_LOCALE = Locale("ro", "RO")

internal fun roCountryName(code: String): String {
    val clean = code.trim().uppercase(Locale.US)
    if (clean.length != 2) return code.trim()
    val display = runCatching { Locale("", clean).getDisplayCountry(RO_DISPLAY_LOCALE) }.getOrNull()
    return display?.takeIf { it.isNotBlank() && !it.equals(clean, ignoreCase = true) } ?: clean
}

internal fun roLanguageName(code: String): String {
    val clean = code.trim().lowercase(Locale.US)
    if (clean.isBlank()) return ""
    val display = runCatching { Locale(clean).getDisplayLanguage(RO_DISPLAY_LOCALE) }.getOrNull()
    return display?.takeIf { it.isNotBlank() && !it.equals(clean, ignoreCase = true) }
        ?.replaceFirstChar { it.titlecase(RO_DISPLAY_LOCALE) }
        ?: clean.uppercase(Locale.US)
}

internal fun mapProductionCountries(dto: TmdbTitleDetails): List<String> {
    val codes = dto.productionCountries.map { it.code }.ifEmpty { dto.originCountry }
    return codes.map(::roCountryName).filter { it.isNotBlank() }.distinct().take(6)
}

internal fun mapSpokenLanguages(dto: TmdbTitleDetails): List<String> =
    dto.spokenLanguages.mapNotNull { lang ->
        val code = lang.code.trim()
        when {
            code.isNotBlank() -> roLanguageName(code)
            lang.englishName.isNotBlank() -> lang.englishName
            else -> lang.name.takeIf { it.isNotBlank() }
        }
    }.filter { it.isNotBlank() }.distinct().take(6)

internal fun mapKeywords(dto: TmdbTitleDetails): List<String> {
    val env = dto.keywords ?: return emptyList()
    return (env.keywords + env.results)
        .map { it.name.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .take(12)
}

internal fun isLatinText(text: String): Boolean =
    text.any { it.isLetter() } && text.all { ch ->
        ch.code <= 0x024F || ch.isWhitespace() || !ch.isLetter()
    }

internal fun mapEpisodeDetails(dto: TmdbEpisodeDetails, overview: String): EpisodeDetails {
    val allCrew = (dto.credits?.crew.orEmpty() + dto.crew)
        .distinctBy { Triple(it.id, it.name, it.job) }
    val directors = allCrew
        .filter { it.job.equals("Director", ignoreCase = true) }
        .map { PersonSummary(it.id, it.name, TmdbImages.profile(it.profilePath), "Regie") }
        .take(8)
    val writerJobs = setOf("writer", "teleplay", "story", "screenplay")
    val writers = allCrew
        .filter { it.job?.lowercase(Locale.US) in writerJobs }
        .map { PersonSummary(it.id, it.name, TmdbImages.profile(it.profilePath), translateCrewJob(it.job)) }
        .take(10)
    val otherCrewJobs = setOf("director of photography", "editor", "original music composer", "music", "production design")
    val otherCrew = allCrew
        .filter { it.job?.lowercase(Locale.US) in otherCrewJobs }
        .map { PersonSummary(it.id, it.name, TmdbImages.profile(it.profilePath), translateCrewJob(it.job)) }
        .take(6)
    val guestStars = (dto.credits?.guestStars.orEmpty() + dto.guestStars)
        .distinctBy { Triple(it.id, it.name, it.character) }
        .sortedBy { it.order }
        .take(30)
        .map { PersonSummary(it.id, it.name, TmdbImages.profile(it.profilePath), it.character) }
    val cast = dto.credits?.cast.orEmpty()
        .distinctBy { Triple(it.id, it.name, it.character) }
        .sortedBy { it.order }
        .take(30)
        .map { PersonSummary(it.id, it.name, TmdbImages.profile(it.profilePath), it.character) }
    val stills = buildList {
        dto.stillPath?.takeIf { it.isNotBlank() }?.let(::add)
        dto.images?.stills.orEmpty().map { it.filePath }.filter { it.isNotBlank() }.forEach(::add)
    }.distinct().take(10).mapNotNull { TmdbImages.url("w780", it) }

    return EpisodeDetails(
        season = dto.seasonNumber,
        number = dto.episodeNumber,
        name = dto.name?.takeIf { it.isNotBlank() } ?: "Episodul ${dto.episodeNumber}",
        overview = overview,
        stillUrl = dto.stillPath?.let { TmdbImages.url("w780", it) } ?: stills.firstOrNull(),
        stills = stills,
        airDate = dto.airDate?.takeIf { it.isNotBlank() },
        runtimeMinutes = dto.runtime?.takeIf { it > 0 },
        productionCode = dto.productionCode?.takeIf { it.isNotBlank() },
        tmdbRating = dto.voteAverage?.takeIf { it > 0 },
        tmdbVotes = dto.voteCount?.takeIf { it > 0 },
        imdbId = dto.externalIds?.imdbId?.takeIf { it.isNotBlank() },
        directors = directors,
        writers = writers,
        otherCrew = otherCrew,
        guestStars = guestStars,
        cast = cast,
    )
}

private fun translateCrewJob(job: String?): String = when (job?.lowercase(Locale.US)) {
    "director" -> "Regie"
    "writer" -> "Scenariu"
    "teleplay" -> "Scenariu TV"
    "story" -> "Poveste"
    "screenplay" -> "Scenariu"
    "director of photography" -> "Imagine"
    "editor" -> "Montaj"
    "original music composer", "music" -> "Muzică"
    "production design" -> "Scenografie"
    else -> job.orEmpty()
}

internal fun mapTaggedPersonPhotos(items: List<ro.ak.vodunify.core.tmdb.TmdbTaggedImage>): List<PersonPhoto> =
    items.mapNotNull { img ->
        val path = img.filePath.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val media = img.media
        val year = TmdbMappers.year(media?.releaseDate ?: media?.firstAirDate)
        val title = (media?.title ?: media?.name)?.takeIf { it.isNotBlank() }
        val thumb = TmdbImages.url("w500", path) ?: return@mapNotNull null
        val full = TmdbImages.url("original", path) ?: thumb
        PersonPhoto(thumbUrl = thumb, fullUrl = full, year = year, caption = title, source = "tmdb_tagged")
    }
        .distinctBy { it.thumbUrl }
        .sortedWith(compareByDescending<PersonPhoto> { it.year ?: Int.MIN_VALUE })
        .take(16)
