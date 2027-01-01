package ro.ak.vodunify.core.tracking

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.Season
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.mediaKey
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.db.WatchEventEntity
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.ui.home.PersonalItem
import java.time.LocalDate
import java.util.Collections

/**
 * Calculează local rândul „Următorul episod” (Up Next) din istoricul serialelor începute,
 * fără a depinde de Trakt/SIMKL și fără a bloca pornirea aplicației.
 */
object LocalUpNext {
    const val MAX_CANDIDATES = 30
    const val CONCURRENCY = 3

    data class Result(
        val items: List<PersonalItem>,
        val completedKeys: Set<String> = emptySet(),
    )

    suspend fun compute(
        seriesSummaries: Map<String, SeriesSummary>,
        latestWatches: List<WatchEventEntity>,
        activeContinueKeys: Set<String>,
        hiddenTitles: Map<String, Long>,
        today: LocalDate = LocalDate.now(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        rewatchSkips: Map<String, Long> = emptyMap(),
        loadDetails: suspend (Long) -> TitleDetails?,
        loadSeason: suspend (Long, Int) -> Season?,
    ): List<PersonalItem> = computeWithCompleted(
        seriesSummaries = seriesSummaries,
        latestWatches = latestWatches,
        activeContinueKeys = activeContinueKeys,
        hiddenTitles = hiddenTitles,
        today = today,
        dispatcher = dispatcher,
        rewatchSkips = rewatchSkips,
        loadDetails = loadDetails,
        loadSeason = loadSeason,
    ).items

    suspend fun computeWithCompleted(
        seriesSummaries: Map<String, SeriesSummary>,
        latestWatches: List<WatchEventEntity>,
        activeContinueKeys: Set<String>,
        hiddenTitles: Map<String, Long>,
        today: LocalDate = LocalDate.now(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        rewatchSkips: Map<String, Long> = emptyMap(),
        loadDetails: suspend (Long) -> TitleDetails?,
        loadSeason: suspend (Long, Int) -> Season?,
    ): Result = withContext(dispatcher) {
        val candidates = seriesSummaries.entries
            .asSequence()
            .filter { (key, summary) ->
                val tmdbId = summary.tmdbId ?: return@filter false
                val canonicalKey = mediaKey(TitleKind.TV, tmdbId)
                key !in activeContinueKeys &&
                    canonicalKey !in activeContinueKeys &&
                    !HiddenTitles.isHidden(hiddenTitles, key, summary.lastAt) &&
                    !HiddenTitles.isHidden(hiddenTitles, canonicalKey, summary.lastAt)
            }
            .sortedByDescending { it.value.lastAt }
            .take(MAX_CANDIDATES)
            .toList()

        if (candidates.isEmpty()) return@withContext Result(emptyList(), emptySet())

        val watchesByKey = latestWatches.groupBy { it.ref.mediaKey }
        val watchesByTmdb = latestWatches.mapNotNull { e -> e.ref.tmdbId?.let { it to e } }.groupBy({ it.first }, { it.second })
        val gate = Semaphore(CONCURRENCY)
        val completedKeys = Collections.synchronizedSet(LinkedHashSet<String>())

        val items = coroutineScope {
            candidates.map { (key, summary) ->
                async {
                    val tmdbId = summary.tmdbId ?: return@async null
                    val mediaKey = mediaKey(TitleKind.TV, tmdbId)
                    try {
                        gate.withPermit {
                            val details = loadDetails(tmdbId) ?: return@withPermit null
                            val airedCounts = SeriesMarker.airedCounts(details.seasons, details.lastAiredEpisode, today)
                            if (airedCounts.isEmpty()) return@withPermit null

                            val showRef = MediaRef(
                                type = MediaType.SHOW,
                                ids = ExternalIds(tmdb = tmdbId, imdb = details.imdbId ?: summary.imdbId),
                                title = details.item.title,
                                year = details.item.year,
                            )
                            val showWatches = (watchesByKey[key].orEmpty() + watchesByTmdb[tmdbId].orEmpty())
                                .distinctBy { it.id }
                                .map { e ->
                                    if (e.ref.mediaKey == showRef.titleKey) e
                                    else e.copy(ref = e.ref.copy(mediaKey = showRef.titleKey))
                                }
                            val skippedAt = listOfNotNull(rewatchSkips[key], rewatchSkips[mediaKey]).maxOrNull()
                            val progress = LocalProgress.show(showRef, showWatches, airedCounts, LOCAL_SOURCE, rewatchSkippedAt = skippedAt)
                            val next = progress.next
                            if (next == null) {
                                if (progress.aired > 0 && progress.completed >= progress.aired) {
                                    completedKeys += key
                                    completedKeys += mediaKey
                                }
                                return@withPermit null
                            }
                            val s = next.season ?: return@withPermit null
                            val e = next.episode ?: return@withPermit null
                            val season = loadSeason(tmdbId, s) ?: return@withPermit null
                            val ep = season.episodes.firstOrNull { it.number == e } ?: return@withPermit null
                            if (!isAired(ep.airDate, today)) return@withPermit null

                            val code = "S%02dE%02d".format(s, e)
                            val unwatchedNextCode = progress.firstUnwatchedNext?.let { u ->
                                if (u.season != null && u.episode != null) "S%02dE%02d".format(u.season, u.episode) else null
                            }
                            val subtitle = if (progress.isRewatch) {
                                listOfNotNull(code, "Revizionare", ep.name.takeIf { it.isNotBlank() }).joinToString(" · ")
                            } else {
                                listOfNotNull(code, ep.name.takeIf { it.isNotBlank() }).joinToString(" · ")
                            }
                            PersonalItem(
                                key = "upnext:$mediaKey:s${s}e${e}",
                                kind = TitleKind.TV,
                                tmdbId = tmdbId,
                                title = details.item.title,
                                subtitle = subtitle,
                                backdropUrl = ep.stillUrl ?: details.item.backdropUrl,
                                posterUrl = details.item.posterUrl,
                                progress = null,
                                showsProgress = false,
                                overview = ep.overview.takeIf { it.isNotBlank() } ?: details.item.overview,
                                rating = details.item.rating,
                                episodeCode = code,
                                watchedAt = summary.lastAt,
                                origin = details.item.origin,
                                genreIds = details.item.genreIds,
                                season = s,
                                episode = e,
                                episodeTitle = ep.name,
                                isRewatch = progress.isRewatch,
                                unwatchedNextCode = unwatchedNextCode,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }

        Result(items = items, completedKeys = completedKeys.toSet())
    }

    private fun isAired(airDate: String?, today: LocalDate): Boolean {
        val raw = airDate?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val parsed = runCatching { LocalDate.parse(raw) }.getOrNull() ?: return false
        return !parsed.isAfter(today)
    }
}
