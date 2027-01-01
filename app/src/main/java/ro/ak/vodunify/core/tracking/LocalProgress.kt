package ro.ak.vodunify.core.tracking

import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.ShowProgress
import ro.ak.vodunify.core.db.WatchEventEntity
import java.time.Instant

/** Pe scurt, cât ai văzut dintr-un serial (din istoricul local). */
data class SeriesSummary(
    val title: String,
    val tmdbId: Long?,
    val imdbId: String?,
    val watched: Int,
    val lastSeason: Int,
    val lastEpisode: Int,
    val lastAt: Long,
) {
    fun isComplete(total: Int?): Boolean = total != null && total > 0 && watched >= total
}

/**
 * Progresul pe seriale calculat din istoricul local (AK Scrobbler, marcări manuale, importuri),
 * fără Trakt/SIMKL. Funcții pure, testabile.
 */
object LocalProgress {
    /** Diferență minimă între vizionarea curentă și vizionarea veche a episodului următor ca să se activeze revizionarea. */
    const val REWATCH_GAP_MS: Long = 7L * 24 * 60 * 60 * 1000L

    private val episodeOrder = compareBy<WatchEventEntity> { it.watchedAt }.thenBy { it.ref.season }.thenBy { it.ref.episode }

    private fun WatchEventEntity.number(): EpisodeNumber? {
        if (ref.type != MediaType.EPISODE.name) return null
        val s = ref.season ?: return null
        val e = ref.episode ?: return null
        return if (s >= 0 && e > 0) EpisodeNumber(s, e) else null
    }

    /** Pe fiecare serial (cheia titlului): episoade distincte văzute și ultimul văzut. */
    fun summaries(
        events: List<WatchEventEntity>,
        titleKey: (WatchEventEntity) -> String = { it.ref.mediaKey },
    ): Map<String, SeriesSummary> =
        events.filter { (it.number()?.season ?: 0) > 0 }.groupBy(titleKey).mapValues { (_, list) ->
            val last = list.maxWith(episodeOrder)
            SeriesSummary(
                title = last.ref.title,
                tmdbId = list.firstNotNullOfOrNull { it.ref.tmdbId },
                imdbId = list.firstNotNullOfOrNull { it.ref.imdbId },
                watched = list.mapNotNull { it.number() }.toSet().size,
                lastSeason = last.ref.season ?: 0,
                lastEpisode = last.ref.episode ?: 0,
                lastAt = last.watchedAt,
            )
        }

    /**
     * Progresul complet al unui serial. [seasonCounts]: sezon → număr de episoade (fără „Speciale”).
     * Următorul episod = cel de după ultimul văzut (în ordinea sezoanelor), dacă există.
     * Dacă episodul imediat următor a fost deja văzut cu cel puțin [REWATCH_GAP_MS] înainte de ultimul episod
     * urmărit (și utilizatorul nu a sărit revizionarea după acel moment), se activează modul Revizionare.
     */
    fun show(
        show: MediaRef,
        events: List<WatchEventEntity>,
        seasonCounts: Map<Int, Int>,
        source: String,
        rewatchSkippedAt: Long? = null,
    ): ShowProgress {
        val mine = events.filter { it.ref.mediaKey == show.titleKey }
        val watched = mine.mapNotNull { it.number() }.toSet()
        val latestWatchAtByEpisode = HashMap<EpisodeNumber, Long>()
        for (event in mine) {
            val ep = event.number() ?: continue
            val prev = latestWatchAtByEpisode[ep]
            if (prev == null || event.watchedAt > prev) {
                latestWatchAtByEpisode[ep] = event.watchedAt
            }
        }
        val counts = seasonCounts.filterKeys { it > 0 }.toSortedMap()
        val inRange = watched.count { (counts[it.season] ?: 0) >= it.episode }
        val last = mine.filter { (it.number()?.season ?: 0) > 0 }.maxWithOrNull(episodeOrder)
        val unwatchedNext = last?.number()?.let { nextAfter(it, counts, watched) }
            ?: if (watched.none { it.season > 0 }) counts.keys.firstOrNull()?.let { EpisodeNumber(it, 1) } else null
        val seqNext = last?.number()?.let { nextSequential(it, counts) }
        val seqPrevAt = seqNext?.let { latestWatchAtByEpisode[it] }
        val rewatchAllowed = last != null && (rewatchSkippedAt == null || last.watchedAt > rewatchSkippedAt)
        val isRewatch = rewatchAllowed &&
            seqNext != null &&
            seqNext in watched &&
            seqPrevAt != null &&
            (last.watchedAt - seqPrevAt) >= REWATCH_GAP_MS
        val chosenNext = if (isRewatch) seqNext else unwatchedNext
        val fallbackUnwatched = if (isRewatch) unwatchedNext else null
        return ShowProgress(
            show = show,
            aired = counts.values.sum(),
            completed = inRange,
            watched = watched,
            next = chosenNext?.let { n -> show.copy(type = MediaType.EPISODE, season = n.season, episode = n.episode, episodeTitle = null) },
            lastWatchedAt = last?.let { Instant.ofEpochMilli(it.watchedAt) },
            source = source,
            isRewatch = isRewatch,
            firstUnwatchedNext = fallbackUnwatched?.let { n -> show.copy(type = MediaType.EPISODE, season = n.season, episode = n.episode, episodeTitle = null) },
        )
    }

    /** Episodul imediat următor în ordinea sezoanelor din [counts], indiferent dacă e văzut sau nu. */
    internal fun nextSequential(from: EpisodeNumber, counts: Map<Int, Int>): EpisodeNumber? {
        val count = counts[from.season]
        if (count != null && from.episode < count) {
            return EpisodeNumber(from.season, from.episode + 1)
        }
        val nextSeason = counts.keys.firstOrNull { it > from.season } ?: return null
        return EpisodeNumber(nextSeason, 1)
    }

    /** Primul episod nevăzut de după [from]. */
    private fun nextAfter(from: EpisodeNumber, counts: Map<Int, Int>, watched: Set<EpisodeNumber>): EpisodeNumber? {
        var s = from.season
        var e = from.episode + 1
        while (true) {
            val count = counts[s]
            if (count == null) {
                s = counts.keys.firstOrNull { it > s } ?: return null
                e = 1
                continue
            }
            if (e > count) {
                s = counts.keys.firstOrNull { it > s } ?: return null
                e = 1
                continue
            }
            val n = EpisodeNumber(s, e)
            if (n !in watched) return n
            e++
        }
    }
}
