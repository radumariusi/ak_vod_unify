package ro.ak.vodunify.ui.library

import kotlinx.serialization.Serializable
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.reconcile.LibraryEntry
import ro.ak.vodunify.core.reconcile.LibraryStatus
import ro.ak.vodunify.core.tracking.SeriesSummary
import ro.ak.vodunify.ui.home.PersonalMapper
import kotlin.random.Random

/** Filele din Lista mea. */
enum class LibraryTab(val label: String, val status: LibraryStatus?) {
    ALL("Toate", null),
    IN_PROGRESS("În curs", LibraryStatus.IN_PROGRESS),
    WATCHLIST("Vreau să văd", LibraryStatus.WATCHLIST),
    UP_NEXT("Următorul episod", LibraryStatus.UP_NEXT),
    WATCHED("Văzute", LibraryStatus.WATCHED),
    ;

    companion object {
        /** „Următorul episod” vine doar de la Trakt/SIMKL; local, serialele începute sunt „În curs”. */
        val visible: List<LibraryTab>
            get() = entries.filter { it != UP_NEXT || ExternalTrackers.ENABLED }
    }
}

/** O sursă în filtru: id + nume afișat. */
@Serializable
data class SourceOption(val id: String, val label: String)

/** Criteriul de ordonare din Lista mea. */
enum class LibrarySort(val label: String) {
    RECENT("Recent"),
    TITLE("Titlu A–Z"),
    RATING("Notă"),
}

/** Filtrul de tip din Lista mea. */
enum class LibraryKindFilter(val label: String) {
    ALL("Toate"),
    MOVIE("Filme"),
    TV("Seriale"),
}

@Serializable
data class LibraryFilter(
    val tab: LibraryTab = LibraryTab.ALL,
    val source: String? = null,
    val sort: LibrarySort = LibrarySort.RECENT,
    val kind: LibraryKindFilter = LibraryKindFilter.ALL,
    val onlyOnMyServices: Boolean = false,
    val query: String = "",
)

/** Card din bibliotecă. */
@Serializable
data class LibraryItem(
    val key: String,
    val kind: TitleKind,
    val tmdbId: Long?,
    val title: String,
    val subtitle: String,
    val posterUrl: String?,
    /** 0–1; null = poziție necunoscută sau nu e cazul. */
    val progress: Float?,
    val showsProgress: Boolean,
    val sources: List<String>,
    val posterStage: PosterStage? = null,
    val rating: Double? = null,
    val backdropUrl: String? = null,
)

/** Logica pură a bibliotecii (testabilă fără Android). */
object LibraryLogic {

    /**
     * Adaugă serialele din istoricul local: „În curs” cât timp mai ai episoade, „Văzute” când le-ai văzut
     * pe toate ([totals]: cheia titlului → numărul de episoade din TMDb; lipsă = necunoscut, deci „În curs”).
     */
    fun mergeSeries(entries: List<LibraryEntry>, series: Map<String, SeriesSummary>, totals: Map<String, Int>): List<LibraryEntry> {
        if (series.isEmpty()) return entries
        val byKey = entries.associateBy { it.titleKey }
        val merged = entries.map { e ->
            val s = series[e.titleKey] ?: return@map e
            val status = if (e.resume != null) LibraryStatus.IN_PROGRESS else seriesStatus(s, totals[e.titleKey])
            e.withSeries(status, s.lastAt)
        }
        val added = series.filterKeys { it !in byKey }.map { (key, s) ->
            val status = seriesStatus(s, totals[key])
            LibraryEntry(
                titleKey = key,
                ref = TrackedRef(key, "SHOW", s.title, null, null, null, null, s.tmdbId, s.imdbId, null, null),
                statuses = setOf(status),
                sources = setOf(LOCAL_SOURCE),
                sourcesByStatus = mapOf(status to setOf(LOCAL_SOURCE)),
                lastActivityAt = s.lastAt,
                resume = null,
                upNext = null,
            )
        }
        return (merged + added).sortedByDescending { it.lastActivityAt }
    }

    private fun seriesStatus(s: SeriesSummary, total: Int?): LibraryStatus =
        if (s.isComplete(total)) LibraryStatus.WATCHED else LibraryStatus.IN_PROGRESS

    private fun LibraryEntry.withSeries(status: LibraryStatus, at: Long): LibraryEntry = copy(
        statuses = (statuses - LibraryStatus.IN_PROGRESS - LibraryStatus.WATCHED) + status,
        sources = sources + LOCAL_SOURCE,
        sourcesByStatus = sourcesByStatus + (status to (sourcesByStatus[status].orEmpty() + LOCAL_SOURCE)),
        lastActivityAt = maxOf(lastActivityAt, at),
    )

    /** Textul de progres al unui serial: „S2E3 · 12/24 episoade”. */
    fun seriesLabel(s: SeriesSummary, total: Int?, stage: PosterStage = PosterStage.IN_PROGRESS): String {
        if (stage == PosterStage.WATCHED && total != null && total > 0) return "${minOf(s.watched, total)}/$total"
        if (stage == PosterStage.WATCHED) return "${s.watched} episoade văzute"
        val last = "S${s.lastSeason}E${s.lastEpisode}"
        return if (total != null && total > 0) "$last · ${minOf(s.watched, total)}/$total episoade" else "$last · ${s.watched} episoade văzute"
    }

    fun posterStage(entry: LibraryEntry): PosterStage = when (entry.currentStatus) {
        LibraryStatus.IN_PROGRESS, LibraryStatus.UP_NEXT -> PosterStage.IN_PROGRESS
        LibraryStatus.WATCHED -> PosterStage.WATCHED
        else -> PosterStage.UNWATCHED
    }

    fun filter(entries: List<LibraryEntry>, f: LibraryFilter): List<LibraryEntry> =
        filter(entries, f, availableKeys = null, titleOf = { it.ref.title })

    fun filter(
        entries: List<LibraryEntry>,
        f: LibraryFilter,
        availableKeys: Set<String>?,
        titleOf: (LibraryEntry) -> String = { it.ref.title },
    ): List<LibraryEntry> {
        val q = f.query.trim()
        return entries.filter { e ->
            when (f.kind) {
                LibraryKindFilter.ALL -> Unit
                LibraryKindFilter.MOVIE -> if (e.ref.type != "MOVIE") return@filter false
                LibraryKindFilter.TV -> if (e.ref.type == "MOVIE") return@filter false
            }
            val status = f.tab.status
            if (status != null && status != e.currentStatus) return@filter false
            val sourceMatch = when {
                status == null && f.source == null -> true
                status == null -> f.source in e.sources
                f.source == null -> true
                else -> f.source in e.sourcesByStatus[status].orEmpty()
            }
            if (!sourceMatch) return@filter false
            if (f.onlyOnMyServices && availableKeys != null && e.titleKey !in availableKeys) return@filter false
            if (q.isNotEmpty()) {
                val localized = titleOf(e)
                if (!localized.contains(q, ignoreCase = true) && !e.ref.title.contains(q, ignoreCase = true)) {
                    return@filter false
                }
            }
            true
        }
    }

    fun availableMediaKeys(
        rows: List<AvailabilityEntity>,
        ownedServices: List<StreamingService>,
        marketOf: (StreamingService) -> Market,
    ): Set<String> {
        if (rows.isEmpty() || ownedServices.isEmpty()) return emptySet()
        val expectedByMarket = ownedServices.groupBy { marketOf(it).code }
        val result = HashSet<String>()
        for (entity in rows) {
            val servicesInMarket = expectedByMarket[entity.market] ?: continue
            val providers = decodeProviders(entity.flatrate) + decodeProviders(entity.free)
            if (providers.isEmpty()) continue
            val matched = servicesInMarket.any { svc ->
                providers.any { (id, name) ->
                    id in svc.tmdbProviderIds || StreamingService.fromProvider(id, name) == svc
                }
            }
            if (matched) result += entity.mediaKey
        }
        return result
    }

    private fun decodeProviders(encoded: String): List<Pair<Int, String>> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split('|').mapNotNull { token ->
            val sep = token.indexOf(':')
            if (sep <= 0 || sep >= token.lastIndex) return@mapNotNull null
            val id = token.substring(0, sep).trim().toIntOrNull() ?: return@mapNotNull null
            val name = token.substring(sep + 1).trim()
            if (name.isEmpty()) return@mapNotNull null
            id to name
        }
    }

    fun pickSurpriseItem(
        items: List<LibraryItem>,
        excludeKey: String? = null,
        random: Random = Random.Default,
    ): LibraryItem? {
        if (items.isEmpty()) return null
        val pool = if (excludeKey != null && items.size > 1) {
            items.filter { it.key != excludeKey }
        } else {
            items
        }
        return pool[random.nextInt(pool.size)]
    }

    fun sort(
        entries: List<LibraryEntry>,
        sort: LibrarySort,
        titleOf: (LibraryEntry) -> String = { it.ref.title },
        ratingOf: (LibraryEntry) -> Double? = { null },
    ): List<LibraryEntry> = when (sort) {
        LibrarySort.RECENT -> entries.sortedByDescending { it.lastActivityAt }
        LibrarySort.TITLE -> entries.sortedWith(
            compareBy<LibraryEntry, String>(String.CASE_INSENSITIVE_ORDER) { titleOf(it).ifBlank { it.ref.title } }
                .thenByDescending { it.lastActivityAt },
        )
        LibrarySort.RATING -> entries.sortedWith(
            compareByDescending<LibraryEntry> { ratingOf(it) != null }
                .thenByDescending { ratingOf(it) ?: Double.NEGATIVE_INFINITY }
                .thenByDescending { it.lastActivityAt },
        )
    }

    /** Numărul de titluri pe sursă pentru fila curentă (afișat pe filtre). */
    fun countsBySource(
        entries: List<LibraryEntry>,
        tab: LibraryTab,
        kind: LibraryKindFilter = LibraryKindFilter.ALL,
    ): Map<String?, Int> {
        val inTab = filter(entries, LibraryFilter(tab, null, kind = kind))
        val counts = mutableMapOf<String?, Int>(null to inTab.size)
        inTab.forEach { e ->
            val sources = tab.status?.let { e.sourcesByStatus[it].orEmpty() } ?: e.sources
            sources.forEach { s -> counts[s] = (counts[s] ?: 0) + 1 }
        }
        return counts
    }

    fun subtitle(e: LibraryEntry, tab: LibraryTab): String {
        val resume = e.resume
        val next = e.upNext
        val parts = mutableListOf<String>()
        when {
            (tab == LibraryTab.IN_PROGRESS || tab == LibraryTab.ALL) && resume != null -> {
                val r = resume.winner.ref
                if (r.type == "EPISODE") PersonalMapper.episodeLabel(r.season, r.episode)?.let(parts::add)
                PersonalMapper.progressLabel(resume.progress)?.let(parts::add)
            }
            (tab == LibraryTab.UP_NEXT || tab == LibraryTab.ALL) && next != null ->
                PersonalMapper.episodeLabel(next.ref.season, next.ref.episode)?.let { parts += "Urmează $it" }
        }
        if (parts.isEmpty()) e.ref.year?.let { parts += it.toString() }
        return parts.joinToString(" · ")
    }

    fun progress(e: LibraryEntry, tab: LibraryTab): Float? = when {
        (tab == LibraryTab.IN_PROGRESS || tab == LibraryTab.ALL) && e.resume != null -> e.resume.progress
        tab == LibraryTab.UP_NEXT && e.upNext != null && e.upNext.aired > 0 -> e.upNext.completed.toFloat() / e.upNext.aired
        else -> null
    }

    fun showsProgress(e: LibraryEntry, tab: LibraryTab): Boolean =
        (tab == LibraryTab.IN_PROGRESS || tab == LibraryTab.ALL) && e.resume != null
}
