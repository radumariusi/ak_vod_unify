package ro.ak.vodunify.ui.home

import kotlinx.serialization.Serializable
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.EpisodeAir
import ro.ak.vodunify.core.catalog.mediaKey
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.calendar.format.episodeRange
import ro.ak.vodunify.core.catalog.MovieReleaseEvent
import ro.ak.vodunify.core.catalog.ReleaseChannel
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleOrigin
import ro.ak.vodunify.core.catalog.TitleReleases
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.db.UpNextEntity
import ro.ak.vodunify.core.db.WatchlistEntity
import ro.ak.vodunify.core.reconcile.LibraryStatus
import ro.ak.vodunify.core.reconcile.ReconciledView
import ro.ak.vodunify.core.tracking.HiddenTitles

/** Card din rândurile personale (Continuă / Următorul episod / De văzut). */
@Serializable
data class PersonalItem(
    val key: String,
    val kind: TitleKind,
    val tmdbId: Long?,
    val title: String,
    val subtitle: String?,
    val backdropUrl: String?,
    val posterUrl: String?,
    /** Bara de progres: 0–1; null = poziție necunoscută (nu 0%). */
    val progress: Float?,
    val showsProgress: Boolean,
    /** Descrierea din TMDb, pentru hero-ul din Acasă. */
    val overview: String = "",
    val rating: Double? = null,
    /** La filmele din „În curând” / „Noutăți”: lansarea arătată (cinema RO / US, streaming, digital). */
    val release: MovieReleaseEvent? = null,
    /**
     * Sigla de pe card: la Continuă vizionarea aplicația în care ai văzut ultima dată (acolo continui standard),
     * la o lansare pe streaming aplicația serviciului. Null = sigla obișnuită a titlului.
     */
    val appPackage: String? = null,
    /** Data lansării / episodului (Noutăți, În curând), ISO („2026-11-26”), scrisă complet în hero. */
    val eventDate: String? = null,
    /** Codul episodului („S01E02”) la Noutăți / În curând seriale. */
    val episodeCode: String? = null,
    /** Când ai văzut ultima dată (Continuă vizionarea), epoch ms. */
    val watchedAt: Long? = null,
    val origin: TitleOrigin = TitleOrigin(),
    val genreIds: List<Int> = emptyList(),
    val airingEpisodes: List<EpisodeNumber> = emptyList(),
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val isRewatch: Boolean = false,
    val unwatchedNextCode: String? = null,
) {
    /** Titlul ca element de catalog (pentru meniul rapid de la OK ținut apăsat). */
    fun asCatalogItem(): CatalogItem? = tmdbId?.let {
        CatalogItem(id = it, kind = kind, title = title, year = null, overview = overview, posterUrl = posterUrl, backdropUrl = backdropUrl, rating = rating)
    }
}

enum class PersonalState { LOADING, NOT_CONFIGURED, DISCONNECTED, CONNECTED }

/**
 * Rândurile personale din Acasă, în ordinea lor: Continuă (filme / seriale, din AK Scrobbler),
 * Noutăți din Lista mea (filme apărute în ultima lună / episoade noi nevăzute) și În curând.
 */
@Serializable
data class PersonalRows(
    val state: PersonalState,
    val continueMovies: List<PersonalItem> = emptyList(),
    val continueShows: List<PersonalItem> = emptyList(),
    val newMovies: List<PersonalItem> = emptyList(),
    val newEpisodes: List<PersonalItem> = emptyList(),
    val soonMovies: List<PersonalItem> = emptyList(),
    val soonEpisodes: List<PersonalItem> = emptyList(),
    val upNextShows: List<PersonalItem> = emptyList(),
) {
    val continueEmpty: Boolean get() = continueMovies.isEmpty() && continueShows.isEmpty() && upNextShows.isEmpty()
}

/** Starea din bibliotecă, aplicată și la rândurile încărcate din cache. */
internal data class NewReleaseViewing(val movies: Set<Long>, val episodes: Map<Long, Set<EpisodeNumber>>) {
    fun hideWatched(rows: PersonalRows): PersonalRows = rows.copy(
        newMovies = rows.newMovies.filterNot { it.tmdbId in movies },
        newEpisodes = rows.newEpisodes.mapNotNull { card ->
            val watched = episodes[card.tmdbId].orEmpty()
            val unseen = card.airingEpisodes.filterNot { it in watched }
            when {
                unseen.isEmpty() -> null
                unseen.size == card.airingEpisodes.size -> card
                else -> HomeSections.withAiringEpisodes(card, unseen)
            }
        },
    )
}

/** Ce urmărești din Lista mea: titlul cu datele lui și (la seriale) ultimul episod văzut. */
data class FollowedTitle(
    val releases: TitleReleases,
    val lastSeen: Pair<Int, Int>? = null,
)

/** Alegerea titlurilor pentru „Noutăți” și „În curând” (pur, testabil). */
object HomeSections {
    const val NEW_DAYS = 30L
    const val SOON_MOVIE_DAYS = 90L
    const val SOON_EPISODE_DAYS = 60L

    private val dayFormat = DateTimeFormatter.ofPattern("dd.MM")

    private fun date(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun dayLabel(d: LocalDate): String = dayFormat.format(d)

    private val roLocale = Locale("ro", "RO")
    private val fullDayFormat = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", roLocale)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", roLocale)

    /** Data completă, cu ziua săptămânii: „joi, 27 noiembrie 2026”. */
    fun fullDayLabel(d: LocalDate): String = fullDayFormat.format(d)

    /** Când ai văzut: „Văzut duminică, 22 noiembrie 2026, 21:30”. */
    fun watchedLabel(epochMs: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String {
        val t = java.time.Instant.ofEpochMilli(epochMs).atZone(zone)
        return "Văzut ${fullDayLabel(t.toLocalDate())}, ${timeFormat.format(t)}"
    }

    /**
     * Lansarea la cinema (cu prioritate RO și ambele țări la aceeași dată) și cea „acasă”
     * (pe un serviciu de streaming, cu ale tale întâi; altfel digital, SUA întâi).
     * Un film poate apărea astfel și în „Noutăți” (a ieșit în cinema) și în „În curând” (vine digital).
     */
    fun homeReleases(t: TitleReleases): List<MovieReleaseEvent> {
        val all = t.movieReleases.filter { date(it.date) != null }
        if (all.isEmpty()) {
            return listOfNotNull(t.releaseDate?.takeIf { date(it) != null }?.let { MovieReleaseEvent(ReleaseChannel.UNKNOWN, "", it) })
        }
        val cinemas = all.filter { it.channel == ReleaseChannel.CINEMA && it.region in listOf("RO", "US") }
        val cinema = (cinemas.firstOrNull { it.region == "RO" } ?: cinemas.firstOrNull())?.let { release ->
            val sameDate = cinemas.filter { it.date == release.date && it.region != release.region }.map { it.region }
            release.copy(otherCinemaRegions = (release.otherCinemaRegions + sameDate).distinct())
        }
        val streaming = all.filter { it.channel == ReleaseChannel.STREAMING }
            .sortedWith(compareBy({ !it.mine }, { it.region != "US" }, { it.date }))
            .firstOrNull()
        val digital = all.filter { it.channel == ReleaseChannel.DIGITAL }
            .sortedWith(compareBy({ it.region != "US" }, { it.date }))
            .firstOrNull()
        return listOfNotNull(cinema, streaming ?: digital)
    }

    /** Filme apărute în ultima lună (în cinema sau acasă), cele mai noi întâi; fiecare cu ultima lui lansare. */
    fun newMovies(list: List<FollowedTitle>, today: LocalDate, prefix: String = "new"): List<PersonalItem> =
        list.mapNotNull { f ->
            homeReleases(f.releases)
                .mapNotNull { r -> date(r.date)?.let { r to it } }
                .filter { (_, d) -> !d.isAfter(today) && !d.isBefore(today.minusDays(NEW_DAYS)) }
                .maxByOrNull { it.second }
                ?.let { (r, d) -> Triple(f, r, d) }
        }
            .sortedByDescending { it.third }
            .map { (f, r, d) -> item(f, prefix, dayLabel(d), r, d) }

    /** Filme care apar în următoarele luni, cele mai apropiate întâi; fiecare cu următoarea lui lansare. */
    fun soonMovies(list: List<FollowedTitle>, today: LocalDate, prefix: String = "soon"): List<PersonalItem> =
        list.mapNotNull { f ->
            homeReleases(f.releases)
                .mapNotNull { r -> date(r.date)?.let { r to it } }
                .filter { (_, d) -> d.isAfter(today) && !d.isAfter(today.plusDays(SOON_MOVIE_DAYS)) }
                .minByOrNull { it.second }
                ?.let { (r, d) -> Triple(f, r, d) }
        }
            .sortedBy { it.third }
            .map { (f, r, d) -> item(f, prefix, dayLabel(d), r, d) }

    /** Seriale cu un episod nou (ultima lună) pe care nu l-ai văzut încă. */
    fun newEpisodes(list: List<FollowedTitle>, today: LocalDate, days: Long = NEW_DAYS): List<PersonalItem> =
        list.mapNotNull { f ->
            val ep = f.releases.lastEpisode ?: return@mapNotNull null
            val d = date(ep.airDate) ?: return@mapNotNull null
            if (d.isAfter(today) || d.isBefore(today.minusDays(days))) return@mapNotNull null
            val seen = f.lastSeen
            if (seen != null && compareValues(seen.first, ep.season).let { it > 0 || (it == 0 && seen.second >= ep.episode) }) {
                return@mapNotNull null
            }
            Triple(f, ep, d)
        }
            .sortedByDescending { it.third }
            .map { (f, ep, d) ->
                item(f, "new", "${ep.code} · ${dayLabel(d)}", date = d, code = ep.code)
                    .copy(airingEpisodes = listOf(EpisodeNumber(ep.season, ep.episode)))
            }

    internal fun withEpisodeRange(card: PersonalItem, aired: List<EpisodeAir>, lastSeen: Pair<Int, Int>?): PersonalItem {
        val episodes = aired.filter { ep ->
            ep.airDate == card.eventDate && (lastSeen == null || ep.season > lastSeen.first ||
                (ep.season == lastSeen.first && ep.episode > lastSeen.second))
        }
        return withAiringEpisodes(card, episodes.map { EpisodeNumber(it.season, it.episode) }.distinct())
    }

    internal fun withAiringEpisodes(card: PersonalItem, episodes: List<EpisodeNumber>): PersonalItem {
        val day = date(card.eventDate) ?: return card
        val code = episodeRange(episodes).ifEmpty { return card }
        return card.copy(episodeCode = code, subtitle = "$code · ${dayLabel(day)}", airingEpisodes = episodes)
    }

    /** Seriale cu episodul următor în perioada care vine. */
    fun soonEpisodes(list: List<FollowedTitle>, today: LocalDate): List<PersonalItem> =
        list.mapNotNull { f ->
            val ep = f.releases.nextEpisode ?: return@mapNotNull null
            val d = date(ep.airDate) ?: return@mapNotNull null
            if (d.isBefore(today) || d.isAfter(today.plusDays(SOON_EPISODE_DAYS))) return@mapNotNull null
            Triple(f, ep, d)
        }
            .sortedBy { it.third }
            .map { (f, ep, d) -> item(f, "soon", "${ep.code} · ${dayLabel(d)}", date = d, code = ep.code) }

    private fun item(
        f: FollowedTitle,
        prefix: String,
        label: String,
        release: MovieReleaseEvent? = null,
        date: LocalDate? = null,
        code: String? = null,
    ): PersonalItem {
        val i = f.releases.item
        return PersonalItem(
            key = "$prefix:${i.mediaKey}",
            kind = i.kind,
            tmdbId = i.id,
            title = i.title,
            subtitle = label,
            backdropUrl = i.backdropUrl,
            posterUrl = i.posterUrl,
            progress = null,
            showsProgress = false,
            overview = i.overview,
            rating = i.rating,
            origin = i.origin,
            genreIds = i.genreIds,
            release = release?.takeIf { it.channel != ReleaseChannel.UNKNOWN },
            eventDate = date?.toString(),
            episodeCode = code,
        )
    }
}

/** Construirea cardurilor din entitățile Room (pur, fără Android). */
object PersonalMapper {
    fun kind(ref: TrackedRef): TitleKind = if (ref.type == "MOVIE") TitleKind.MOVIE else TitleKind.TV

    /** Pe carduri episodul apare doar ca sezon + număr („S01E02”); numele lui e doar în fișa serialului. */
    fun episodeLabel(season: Int?, episode: Int?): String? {
        if (season == null || episode == null) return null
        return "S%02dE%02d".format(season, episode)
    }

    /** Procentul văzut („42%”); null = poziție necunoscută (nu scriem 0%). */
    fun progressLabel(progress: Float?): String? = progress?.let { "${(it * 100).toInt()}%" }

    fun resume(e: ResumePointEntity, art: CatalogItem?): PersonalItem {
        val k = kind(e.ref)
        val isEpisode = e.ref.type == "EPISODE"
        val detail = if (isEpisode) episodeLabel(e.ref.season, e.ref.episode) else null
        return PersonalItem(
            key = "resume:${e.id}",
            kind = k,
            tmdbId = e.ref.tmdbId,
            title = art?.title ?: e.ref.title,
            subtitle = listOfNotNull(detail, progressLabel(e.progress)).joinToString(" · "),
            backdropUrl = art?.backdropUrl,
            posterUrl = art?.posterUrl,
            overview = art?.overview.orEmpty(),
            rating = art?.rating,
            progress = e.progress,
            showsProgress = true,
            appPackage = e.appPackage,
            watchedAt = e.updatedAt.takeIf { it > 0 },
            season = if (isEpisode) e.ref.season else null,
            episode = if (isEpisode) e.ref.episode else null,
            episodeTitle = if (isEpisode) e.ref.episodeTitle else null,
        )
    }

    fun upNext(e: UpNextEntity, art: CatalogItem?): PersonalItem {
        val left = (e.aired - e.completed).coerceAtLeast(0)
        return PersonalItem(
            key = "next:${e.id}",
            kind = TitleKind.TV,
            tmdbId = e.ref.tmdbId,
            title = art?.title ?: e.ref.title,
            subtitle = listOfNotNull(
                episodeLabel(e.ref.season, e.ref.episode),
                if (left > 0) "încă $left" else null,
            ).joinToString(" · "),
            backdropUrl = art?.backdropUrl,
            posterUrl = art?.posterUrl,
            overview = art?.overview.orEmpty(),
            progress = if (e.aired > 0) e.completed.toFloat() / e.aired else null,
            showsProgress = false,
        )
    }

    fun watchlist(e: WatchlistEntity, art: CatalogItem?): PersonalItem {
        val k = kind(e.ref)
        return PersonalItem(
            key = "list:${e.id}",
            kind = k,
            tmdbId = e.ref.tmdbId,
            title = art?.title ?: e.ref.title,
            subtitle = listOfNotNull(e.ref.year?.toString(), k.label).joinToString(" · "),
            backdropUrl = art?.backdropUrl,
            posterUrl = art?.posterUrl,
            overview = art?.overview.orEmpty(),
            progress = null,
            showsProgress = false,
        )
    }
}

internal data class BecauseAnchor(
    val mediaKey: String,
    val kind: TitleKind,
    val tmdbId: Long,
    val title: String,
    val lastActivityAt: Long,
)

/**
 * Construiește rândurile „Pentru că ai văzut X” din ultimele 1–2 titluri terminate,
 * excluzând titlurile deja văzute, ancora însăși și categoriile ascunse prin [HomeContentFilter].
 */
internal object BecauseYouWatched {
    fun watchedMediaKeys(
        view: ReconciledView,
        completedSeriesKeys: Set<String> = emptySet(),
    ): Set<String> {
        val keys = LinkedHashSet<String>()
        val activeResumeKeys = view.library
            .filter { it.resume != null }
            .mapTo(HashSet()) { it.titleKey }

        view.library.forEach { entry ->
            val isMovie = entry.ref.type == "MOVIE"
            val isCompleted = if (isMovie) {
                entry.currentStatus == LibraryStatus.WATCHED
            } else {
                entry.currentStatus == LibraryStatus.WATCHED && entry.resume == null
            }
            if (isCompleted) {
                keys += entry.titleKey
                val kind = if (isMovie) TitleKind.MOVIE else TitleKind.TV
                entry.ref.tmdbId?.let { keys += mediaKey(kind, it) }
            }
        }

        completedSeriesKeys.forEach { key ->
            if (key !in activeResumeKeys) {
                keys += key
                view.series[key]?.tmdbId?.let { keys += mediaKey(TitleKind.TV, it) }
            }
        }
        return keys
    }

    fun selectAnchors(
        view: ReconciledView,
        hiddenTitles: Map<String, Long>,
        completedSeriesKeys: Set<String> = emptySet(),
        limit: Int = 2,
    ): List<BecauseAnchor> {
        if (limit <= 0) return emptyList()
        val libraryByKey = view.library.associateBy { it.titleKey }
        val candidates = LinkedHashMap<String, BecauseAnchor>()

        fun consider(key: String, kind: TitleKind, tmdbId: Long, title: String, lastAt: Long) {
            val canonicalKey = mediaKey(kind, tmdbId)
            if (HiddenTitles.isHidden(hiddenTitles, key, lastAt) ||
                HiddenTitles.isHidden(hiddenTitles, canonicalKey, lastAt)
            ) return
            val existing = candidates[canonicalKey]
            if (existing == null || lastAt > existing.lastActivityAt) {
                candidates[canonicalKey] = BecauseAnchor(
                    mediaKey = canonicalKey,
                    kind = kind,
                    tmdbId = tmdbId,
                    title = title.ifBlank { existing?.title.orEmpty() },
                    lastActivityAt = lastAt,
                )
            }
        }

        view.library.forEach { entry ->
            val isMovie = entry.ref.type == "MOVIE"
            val isCompleted = if (isMovie) {
                entry.currentStatus == LibraryStatus.WATCHED
            } else {
                entry.currentStatus == LibraryStatus.WATCHED && entry.resume == null
            }
            if (!isCompleted) return@forEach
            val tmdbId = entry.ref.tmdbId ?: return@forEach
            val kind = if (isMovie) TitleKind.MOVIE else TitleKind.TV
            consider(entry.titleKey, kind, tmdbId, entry.ref.title, entry.lastActivityAt)
        }

        completedSeriesKeys.forEach { key ->
            val entry = libraryByKey[key]
            if (entry?.resume != null) return@forEach
            val summary = view.series[key] ?: return@forEach
            val tmdbId = summary.tmdbId ?: return@forEach
            val lastAt = maxOf(entry?.lastActivityAt ?: 0L, summary.lastAt)
            val title = entry?.ref?.title?.takeIf { it.isNotBlank() } ?: summary.title
            consider(key, TitleKind.TV, tmdbId, title, lastAt)
        }

        return candidates.values
            .filter { it.title.isNotBlank() }
            .sortedByDescending { it.lastActivityAt }
            .take(limit)
    }

    suspend fun buildRows(
        anchors: List<BecauseAnchor>,
        watchedMediaKeys: Set<String>,
        filter: HomeContentFilter,
        resolveTitle: suspend (BecauseAnchor) -> String = { it.title },
        loadRecommendations: suspend (TitleKind, Long) -> List<CatalogItem>,
    ): List<CatalogRow> {
        if (anchors.isEmpty()) return emptyList()
        val rows = mutableListOf<CatalogRow>()
        for (anchor in anchors) {
            val recs = loadRecommendations(anchor.kind, anchor.tmdbId)
            val filtered = recs.filter { item ->
                item.mediaKey != anchor.mediaKey &&
                    item.mediaKey !in watchedMediaKeys &&
                    filter.allows(item.kind, item.title, item.origin, item.genreIds)
            }
            if (filtered.isEmpty()) continue
            val displayTitle = resolveTitle(anchor).takeIf { it.isNotBlank() } ?: anchor.title
            rows += CatalogRow(
                id = "because_${rows.size + 1}",
                title = "Pentru că ai văzut $displayTitle",
                items = filtered,
            )
        }
        return rows
    }
}
