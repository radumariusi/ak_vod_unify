package ro.ak.vodunify.core.scrobble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.core.tmdb.TmdbFindResult
import ro.ak.vodunify.core.tmdb.TmdbHttpException
import ro.ak.vodunify.core.tmdb.TmdbListItem
import ro.ak.vodunify.core.tmdb.TmdbPage
import ro.ak.vodunify.core.tmdb.TmdbSeasonDetails
import ro.ak.vodunify.core.tmdb.TmdbTitleDetails
import ro.ak.vodunify.core.tmdb.TmdbWatchProviders
import java.io.IOException
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Titlul găsit în TMDb pentru ce rulează, cu durata lui (pentru procent, când aplicația nu o dă). */
data class ScrobbleMatch(val media: MediaRef, val runtimeMs: Long?)

/** Alegerea candidatului (pură, testabilă): doar potriviri exacte de nume, fără ghicit. */
object MatchRules {
    data class Candidate(val id: Long, val names: List<String?>, val year: Int?, val countries: List<String> = emptyList())

    fun pickExact(query: String, candidates: List<Candidate>, year: Int? = null, country: String? = null): Candidate? {
        val q = TitleParser.normalize(query)
        if (q.isEmpty()) return null
        val exact = candidates.filter { c -> c.names.any { it != null && TitleParser.normalize(it) == q } }
        if (year != null) exact.firstOrNull { it.year == year }?.let { return it }
        if (country != null) exact.firstOrNull { country in it.countries }?.let { return it }
        return exact.firstOrNull()
    }

    fun pickAllExact(
        query: String,
        candidates: List<Candidate>,
        year: Int? = null,
        country: String? = null,
        limit: Int = 3,
    ): List<Candidate> {
        val q = TitleParser.normalize(query)
        if (q.isEmpty() || limit <= 0) return emptyList()
        val exact = candidates.filter { c -> c.names.any { it != null && TitleParser.normalize(it) == q } }
        if (exact.isEmpty()) return emptyList()
        val sorted = exact.sortedWith(
            compareByDescending<Candidate> { year != null && it.year == year }
                .thenByDescending { country != null && country in it.countries },
        )
        return sorted.distinctBy { it.id }.take(limit)
    }

    private val QUALIFIER = Regex("""^(.*\S)\s*\(([^()]{1,12})\)$""")
    private val COUNTRIES = mapOf("us" to "US", "usa" to "US", "u s" to "US", "u s a" to "US", "uk" to "GB", "u k" to "GB", "gb" to "GB")

    /**
     * „The Office (U.S.)” → („The Office”, „US”): Netflix pune țara în nume, TMDb nu.
     * Anul („(2019)”) îl tratează deja TitleParser. null = fără calificativ de țară.
     */
    fun countryQualifier(name: String): Pair<String, String>? {
        val m = QUALIFIER.find(name.trim()) ?: return null
        val code = COUNTRIES[TitleParser.normalize(m.groupValues[2])] ?: return null
        return m.groupValues[1] to code
    }

    fun sameName(a: String?, b: String?): Boolean =
        a != null && b != null && TitleParser.normalize(a).let { it.isNotEmpty() && it == TitleParser.normalize(b) }

    private val EPISODE_PART_SUFFIX = Regex(
        """(?i)(?:[:,(\s]+(?:part|parts|partea)\s+\d+(?:\s*(?:&|and|și|/|-)\s*\d+)?\)?|\s*\(\d+\))$""",
    )

    /** Elimină sufixul de părți („Pilot Part 1 & 2” → „Pilot”, „Nuca, Partea 1” → „Nuca”) pentru comparații secundare. */
    fun stripEpisodePartSuffix(name: String): String? {
        val base = name.replace(EPISODE_PART_SUFFIX, "").trim(' ', ',', ':', '-', '–', '(', ')')
        val norm = TitleParser.normalize(base)
        return base.takeIf { norm.length >= 4 && norm != TitleParser.normalize(name) }
    }

    fun yearOf(date: String?): Int? = date?.take(4)?.toIntOrNull()

    private val METADATA_DATE = Regex("""^((?:19|20)\d{2})-(\d{2})-(\d{2})""")
    private val DIACRITICS = Regex("\\p{Mn}+")

    /** Data din metadatele sesiunii media („2026-11-12T10:00:00.000Z” sau „2026-11-12”) → zi; altfel null. */
    fun metadataDate(raw: String?): java.time.LocalDate? {
        val m = METADATA_DATE.find(raw?.trim().orEmpty()) ?: return null
        return runCatching {
            java.time.LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        }.getOrNull()
    }

    /**
     * Seriale la care VOYO numerotează sezoanele altfel decât TMDb. Las Fierbinți (verificat pe
     * TMDb, Wikipedia RO și anunțurile PRO TV, 27.11.2026): PRO TV/VOYO au sărit un număr în 2023
     * (toamna 2023 = VOYO 23, Wikipedia 24), iar TMDb a lipit toamna 2023 peste sezonul 23 și are
     * sezonul 26 duplicat (toamna 2024 + începutul primăverii 2025). Rezultă:
     *   VOYO 23 (toamna 2023) = TMDb 23 (doar ep. 18+ sunt ale toamnei; 1–17 lipsesc din TMDb),
     *   VOYO 24 (primăvara 2024) = TMDb 24, VOYO 25 (toamna 2024) = TMDb 25 (ep. 1–26),
     *   VOYO 26 (primăvara 2025) = TMDb 27, VOYO 27 (toamna 2025) = TMDb 28,
     *   VOYO 28 (primăvara 2026) = TMDb 29, VOYO 29 (toamna 2026) = TMDb 30.
     * Episoadele au aceleași numere în sezonul corespondent, deci mutăm doar sezonul.
     */
    val SEASON_REMAP: Map<String, Map<Int, Int>> = mapOf(
        "lasfierbinti" to mapOf(26 to 27, 27 to 28, 28 to 29, 29 to 30),
    )

    fun remapSeason(showNames: List<String?>, season: Int): Int {
        val keys = showNames.mapNotNull { it?.let(::plainKey) }
        val map = SEASON_REMAP.entries.firstOrNull { it.key in keys }?.value ?: return season
        return map[season] ?: season
    }

    private fun plainKey(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(DIACRITICS, "").lowercase().filter { it.isLetterOrDigit() }

    /** Verifică dacă durata raportată de player e compatibilă cu durata filmului în TMDb (evită potriviri false episod↔film). */
    fun compatibleDuration(runtimeMs: Long?, reportedMs: Long?): Boolean {
        if (runtimeMs == null || runtimeMs <= 0L || reportedMs == null || reportedMs < 3 * 60_000L) return true
        val diff = kotlin.math.abs(runtimeMs - reportedMs)
        val maxAllowed = maxOf((maxOf(runtimeMs, reportedMs) * 0.30).toLong(), 12 * 60_000L)
        return diff <= maxAllowed
    }
}

/**
 * Caută în TMDb titlul din ipotezele [TitleParser]. Cere potrivire exactă a numelui (în română sau
 * engleză, ori titlul original), ca să nu scriem niciodată progresul pe alt film. Răspunsurile TMDb
 * sunt păstrată în cache-ul existent; pentru documentare / titluri localizate lipsă pe TMDb
 * consultăm și IMDb / Wikidata → TMDb `find`.
 */
@Singleton
class ScrobbleMatcher @Inject constructor(
    private val tmdb: TmdbClient,
    private val http: OkHttpClient,
    private val json: Json,
) {
    private sealed interface FetchOutcome {
        data class Ok(val body: String?) : FetchOutcome
        data object NetworkError : FetchOutcome
    }

    private class ExternalSearchTracker {
        var hadNetworkError: Boolean = false
    }

    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    private val extClient by lazy { http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build() }
    private val externalMisses = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 500
        },
    )

    private val memo = Collections.synchronizedMap(
        object : LinkedHashMap<String, ScrobbleMatch>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ScrobbleMatch>?) = size > 2_000
        },
    )

    private val misses = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 500
        },
    )

    val isConfigured: Boolean get() = tmdb.isConfigured

    suspend fun match(guesses: List<TitleGuess>, durationMs: Long?): ScrobbleMatch? {
        val key = "${durationMs?.div(60_000)}|${guesses.joinToString("|")}"
        memo[key]?.let { return it }
        // Aceeași căutare eșuată (ex. un serial fără sezon, scanat în 50 de sezoane) nu o repetăm
        // pentru fiecare eveniment al aceleiași vizionări: altfel un lot din coadă durează minute.
        val now = nowMs()
        misses[key]?.let { at -> if (now - at < MISS_TTL_MS) return null else misses.remove(key) }
        val tracker = ExternalSearchTracker()
        var result: ScrobbleMatch? = null
        // Episoade numerotate: întâi ipotezele în care și numele episodului se potrivește cu TMDb
        // (așa alegem corect care câmp e serialul), apoi oricare cu sezon/episod valid.
        val numberedGuesses = guesses.filterIsInstance<TitleGuess.NumberedEpisode>()
        for (g in numberedGuesses.filter { it.episodeTitle != null }) {
            result = numbered(g, strict = true, tracker = tracker)
            if (result != null) break
        }
        if (result == null) {
            for (g in guesses) {
                result = when (g) {
                    is TitleGuess.NumberedEpisode -> numbered(g, strict = false, tracker = tracker)
                    is TitleGuess.NamedEpisode -> named(g, tracker = tracker)
                    is TitleGuess.SeasonNamedEpisode -> seasonNamed(g, tracker = tracker)
                    is TitleGuess.Movie -> movie(g, durationMs, tracker = tracker)
                }
                if (result != null) break
            }
        }
        if (result != null) {
            memo[key] = result
        } else if (!tracker.hadNetworkError) {
            misses[key] = now
        }
        return result
    }

    private suspend fun searchShows(
        name: String,
        limit: Int = 3,
        tracker: ExternalSearchTracker? = null,
    ): List<TvShow> {
        val direct = searchShowsExact(name, country = null, limit = limit, tracker = tracker)
        if (direct.isNotEmpty()) return direct
        // „The Office (U.S.)”: căutăm „The Office” și preferăm varianta din țara aceea.
        val (base, country) = MatchRules.countryQualifier(name) ?: return emptyList()
        return searchShowsExact(base, country = country, limit = limit, tracker = tracker)
    }

    private suspend fun searchShowsExact(
        name: String,
        country: String?,
        limit: Int = 3,
        tracker: ExternalSearchTracker? = null,
    ): List<TvShow> {
        val suggestions = linkedMapOf<Long, TmdbListItem>()
        val exactById = linkedMapOf<Long, TmdbListItem>()
        for (lang in LANGUAGES) {
            val page = tmdb.get("search/tv", mapOf("query" to name, "language" to lang), TmdbPage.serializer(TmdbListItem.serializer()))
            page.results.take(5).forEach { suggestions.putIfAbsent(it.id, it) }
            val picks = MatchRules.pickAllExact(
                name,
                page.results.map { MatchRules.Candidate(it.id, listOf(it.name, it.originalName), MatchRules.yearOf(it.firstAirDate), it.originCountry) },
                country = country,
                limit = limit,
            )
            for (p in picks) {
                exactById.putIfAbsent(p.id, page.results.first { it.id == p.id })
            }
            if (exactById.size >= limit && (country == null || exactById.values.any { country in it.originCountry })) break
        }
        if (exactById.isNotEmpty()) {
            val ordered = MatchRules.pickAllExact(
                name,
                exactById.values.map { MatchRules.Candidate(it.id, listOf(it.name, it.originalName), MatchRules.yearOf(it.firstAirDate), it.originCountry) },
                country = country,
                limit = limit,
            ).map { c -> exactById.getValue(c.id) }
            return ordered.map { item ->
                val details = tmdb.get("tv/${item.id}", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
                TvShow(details, item)
            }
        }
        val aliases = suggestions.values.filter { country == null || country in it.originCountry }
        val aliasMatch = matchingAlias("tv", name, aliases)
        val item = aliasMatch ?: (if (country == null) externalTvItem(name, tracker) else null) ?: return emptyList()
        val details = tmdb.get("tv/${item.id}", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
        return listOf(TvShow(details, item))
    }

    private data class TvShow(val details: TmdbTitleDetails, val item: TmdbListItem) {
        val id: Long get() = details.id
        val name: String get() = item.name ?: details.name ?: ""
        val year: Int? get() = MatchRules.yearOf(details.firstAirDate)
        val runtimeMs: Long? get() = details.episodeRunTime.firstOrNull()?.let { TimeUnit.MINUTES.toMillis(it.toLong()) }
    }

    /** Un sezon lipsă în TMDb (404) nu e o eroare de rețea: nu cerem reîncercarea. */
    private suspend fun season(showId: Long, number: Int, lang: String): TmdbSeasonDetails? = try {
        tmdb.get("tv/$showId/season/$number", mapOf("language" to lang), TmdbSeasonDetails.serializer(), TmdbClient.LONG_TTL)
    } catch (e: TmdbHttpException) {
        if (e.code == 404) null else throw e
    }

    /** [strict] = numele episodului trebuie să fie cel din TMDb (în engleză sau română). */
    private suspend fun numbered(
        g: TitleGuess.NumberedEpisode,
        strict: Boolean,
        tracker: ExternalSearchTracker? = null,
    ): ScrobbleMatch? {
        for (show in searchShows(g.show, limit = 3, tracker = tracker)) {
            val seasons = show.details.seasons.filter { it.seasonNumber > 0 }
            val seasonNumber = g.season?.let { remapSeason(show, it) } ?: when {
                seasons.size == 1 -> seasons.first().seasonNumber
                // Fără sezon, dar cu numele episodului: îl căutăm după nume.
                g.episodeTitle != null -> {
                    findByName(show, g.episodeTitle)?.let { return it }
                    continue
                }
                else -> continue
            }
            val s = season(show.id, seasonNumber, "en-US") ?: continue
            val ep = s.episodes.firstOrNull { it.episodeNumber == g.episode }
            if (ep == null) {
                if (!strict) notYetListed(show, s, g, seasons)?.let { return it }
                continue
            }
            if (strict) {
                val title = g.episodeTitle ?: continue
                val nameMatches = MatchRules.sameName(ep.name, title) ||
                    season(show.id, seasonNumber, "ro-RO")?.episodes
                        ?.firstOrNull { it.episodeNumber == g.episode }
                        ?.let { MatchRules.sameName(it.name, title) } == true
                if (!nameMatches) continue
            }
            return episodeMatch(show, seasonNumber, ep.episodeNumber, ep.name, ep.runtime)
        }
        return null
    }

    /** Sezonul din aplicație → sezonul TMDb, pentru serialele numerotate altfel (vezi [MatchRules.remapSeason]). */
    private fun remapSeason(show: TvShow, season: Int): Int =
        MatchRules.remapSeason(listOfNotNull(show.name, show.details.name, show.item.originalName), season)

    /**
     * Episod încă nelistat în TMDb (VOYO publică episoadele cu o săptămână înaintea TV-ului): dacă
     * serialul și sezonul curent (ultimul din TMDb) se potrivesc, iar numărul e imediat după ultimul
     * episod listat, îl păstrăm la serial cu sezonul, episodul și numele de pe ecran.
     */
    private fun notYetListed(
        show: TvShow,
        s: TmdbSeasonDetails,
        g: TitleGuess.NumberedEpisode,
        seasons: List<ro.ak.vodunify.core.tmdb.TmdbSeasonSummary>,
    ): ScrobbleMatch? {
        if (g.season == null) return null
        val latest = seasons.maxOfOrNull { it.seasonNumber } ?: return null
        if (s.seasonNumber != latest) return null
        val listed = s.episodes.maxOfOrNull { it.episodeNumber } ?: 0
        if (g.episode <= listed || g.episode > listed + MAX_UNLISTED_AHEAD) return null
        return episodeMatch(show, s.seasonNumber, g.episode, g.episodeTitle, null)
    }

    /**
     * Caută un episod după titlu doar în serialele locale urmărite / recente ale utilizatorului
     * (evită apelurile Wikidata / discover când utilizatorul continuă un serial cunoscut).
     */
    suspend fun episodeInShows(
        episodeTitle: String,
        durationMs: Long?,
        showIds: List<Long>,
        region: String,
    ): ScrobbleMatch? {
        val title = episodeTitle.trim()
        val ids = showIds.distinct().take(MAX_LOCAL_SHOWS)
        if (title.length < 2 || ids.isEmpty()) return null
        val key = "ep-local|$region|${durationMs?.div(60_000)}|${title.lowercase()}|${ids.joinToString(",")}"
        memo[key]?.let { return it }
        val found = mutableListOf<ScrobbleMatch>()
        for (id in ids) {
            val show = runCatching {
                val details = tmdb.get("tv/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
                TvShow(details, TmdbListItem(id = details.id, name = details.name))
            }.getOrNull() ?: continue
            val m = findByName(show, title) ?: continue
            if (MatchRules.compatibleDuration(m.runtimeMs, durationMs)) found += m
        }
        val result = disambiguateEpisodeMatches(found, durationMs)
        if (result != null) memo[key] = result
        return result
    }

    /**
     * Fallback pentru filme pe servicii care trimit și episoade fără numele serialului (SkyShowtime / Peacock):
     * acceptă un film doar dacă e disponibil pe serviciu în regiune, sau e foarte recent (ultimii 2 ani)
     * și TMDb nu are încă date de streaming pentru acea regiune.
     */
    suspend fun matchMovieOnService(
        guesses: List<TitleGuess>,
        durationMs: Long?,
        providerIds: Set<Int>,
        region: String,
    ): ScrobbleMatch? {
        val candidate = match(guesses, durationMs) ?: return null
        if (candidate.media.type != MediaType.MOVIE) return candidate
        val tmdbId = candidate.media.ids.tmdb ?: return null
        val regionProviders = runCatching {
            tmdb.get("movie/$tmdbId/watch/providers", emptyMap(), TmdbWatchProviders.serializer(), TmdbClient.DEFAULT_TTL)
        }.getOrNull()?.results?.get(region)
        val streaming = regionProviders?.let { it.flatrate + it.ads + it.free }.orEmpty()
        if (streaming.any { it.providerId in providerIds }) return candidate
        val currentYear = java.time.LocalDate.now().year
        val isRecent = candidate.media.year != null && candidate.media.year >= currentYear - 1
        if (streaming.isEmpty() && isRecent) return candidate
        return null
    }

    private fun disambiguateEpisodeMatches(found: List<ScrobbleMatch>, durationMs: Long?): ScrobbleMatch? = when {
        found.size <= 1 -> found.firstOrNull()
        durationMs == null -> null
        else -> {
            val sorted = found.sortedBy { kotlin.math.abs((it.runtimeMs ?: Long.MAX_VALUE / 2) - durationMs) }
            val d0 = kotlin.math.abs((sorted[0].runtimeMs ?: Long.MAX_VALUE / 2) - durationMs)
            val d1 = kotlin.math.abs((sorted[1].runtimeMs ?: Long.MAX_VALUE / 2) - durationMs)
            sorted[0].takeIf { d1 - d0 >= 60_000L }
        }
    }

    /**
     * Doar numele episodului, fără serial (Peacock trimite „Growing Pains”, iar ecranul lui nu se
     * poate citi). Wikidata știe ce seriale au un episod cu numele ăsta (cu id-ul TMDb); păstrăm doar
     * serialele disponibile pe serviciul aplicației ([providerIds] în [region]), apoi episodul din
     * TMDb cu durata potrivită. Mai multe la fel de bune → nimic (mai bine nepotrivit decât greșit).
     */
    suspend fun episodeOnly(
        episodeTitle: String,
        durationMs: Long?,
        providerIds: Set<Int>,
        region: String,
        airDate: java.time.LocalDate? = null,
        /**
         * Câte zile înainte de [airDate] poate fi premiera episodului. Peacock trimite premiera (3 zile);
         * SkyShowtime trimite ziua apariției pe Sky (The Agency S1E1: premiera 1.12.2024, pe Sky 10.02.2025).
         */
        lookbackDays: Long = AIR_DATE_WINDOW_DAYS,
    ): ScrobbleMatch? {
        val title = episodeTitle.trim()
        if (title.length < 2 || providerIds.isEmpty()) return null
        val key = "ep-only|$region|${durationMs?.div(60_000)}|${title.lowercase()}|$airDate"
        memo[key]?.let { return it }
        val now = nowMs()
        misses[key]?.let { at -> if (now - at < MISS_TTL_MS) return null else misses.remove(key) }
        // Data apariției de la Peacock bate Wikidata: „Talk Dirty to Me” e și Silk Stalkings S6E7 (1997),
        // dar Ted S2E1 (2026) a apărut la data trimisă (29.11). Wikidata nu știe încă episoadele noi.
        if (airDate != null) {
            byAirDate(title, durationMs, providerIds, region, airDate, lookbackDays)?.let { memo[key] = it; return it }
        }
        val tracker = ExternalSearchTracker()
        val candidates = wikidataSeriesForEpisode(title, tracker)
        val onService = candidates.filter { c ->
            val providers = runCatching {
                tmdb.get("tv/${c.tmdbId}/watch/providers", emptyMap(), TmdbWatchProviders.serializer(), TmdbClient.LONG_TTL)
            }.getOrNull()?.results?.get(region) ?: return@filter false
            (providers.flatrate + providers.ads + providers.free).any { it.providerId in providerIds }
        }.take(MAX_EPISODE_ONLY_SHOWS)
        val found = mutableListOf<ScrobbleMatch>()
        for (c in onService) {
            val show = runCatching {
                val details = tmdb.get("tv/${c.tmdbId}", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
                TvShow(details, TmdbListItem(id = details.id, name = details.name))
            }.getOrNull() ?: continue
            val m = c.season?.let { sn ->
                val languages = if (region == "RO") listOf("en-US", "ro-RO") else listOf("en-US")
                languages.firstNotNullOfOrNull { lang ->
                    season(show.id, sn, lang)?.episodes?.let { pickEpisodeByName(it, title) }
                        ?.let { episodeMatch(show, sn, it.episodeNumber, it.name, it.runtime) }
                }
            } ?: findByName(show, title) ?: continue
            if (MatchRules.compatibleDuration(m.runtimeMs, durationMs)) found += m
        }
        val result = disambiguateEpisodeMatches(found, durationMs)
        if (result != null) {
            memo[key] = result
        } else if (!tracker.hadNetworkError) {
            misses[key] = now
        }
        return result
    }

    /**
     * Episod nou, încă necunoscut în Wikidata: Peacock trimite și data apariției episodului
     * (DATE = „2026-11-12T10:00:00Z” la The Good Daughter S1E1, aceeași cu cea din TMDb). Căutăm
     * serialele de pe serviciu cu un episod apărut în jurul datei și păstrăm episodul cu exact
     * același nume, apărut în fereastră, cu durata compatibilă. Mai multe → nimic.
     */
    private suspend fun byAirDate(
        title: String,
        durationMs: Long?,
        providerIds: Set<Int>,
        region: String,
        airDate: java.time.LocalDate,
        lookbackDays: Long = AIR_DATE_WINDOW_DAYS,
    ): ScrobbleMatch? {
        val from = airDate.minusDays(lookbackDays)
        val to = airDate.plusDays(AIR_DATE_WINDOW_DAYS)
        val shows = linkedSetOf<Long>()
        val pages = if (lookbackDays > AIR_DATE_WINDOW_DAYS) AIR_DATE_PAGES_WIDE else AIR_DATE_PAGES
        for (page in 1..pages) {
            val r = runCatching {
                tmdb.get(
                    "discover/tv",
                    mapOf(
                        "with_watch_providers" to providerIds.joinToString("|"),
                        "watch_region" to region,
                        "air_date.gte" to from.toString(),
                        "air_date.lte" to to.toString(),
                        "sort_by" to "popularity.desc",
                        "page" to page.toString(),
                    ),
                    TmdbPage.serializer(TmdbListItem.serializer()),
                    TmdbClient.LONG_TTL,
                )
            }.getOrNull() ?: break
            r.results.forEach { shows += it.id }
            if (page >= r.totalPages) break
        }
        val found = mutableListOf<ScrobbleMatch>()
        for (id in shows.take(MAX_AIR_DATE_SHOWS)) {
            val details = runCatching {
                tmdb.get("tv/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
            }.getOrNull() ?: continue
            // Sărim serialele care nu au avut niciun episod în fereastra [from, to].
            val lastAir = details.lastEpisodeToAir?.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d) }.getOrNull() }
            val nextAir = details.nextEpisodeToAir?.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d) }.getOrNull() }
            if (lastAir != null && lastAir.isBefore(from) && (nextAir == null || nextAir.isAfter(to))) continue
            val show = TvShow(details, TmdbListItem(id = details.id, name = details.name))
            // Doar sezoanele care au putut avea episoade până la finalul ferestrei (ultimele patru).
            val toStr = to.toString()
            val seasons = details.seasons
                .filter { it.seasonNumber > 0 && (it.airDate.isNullOrBlank() || it.airDate <= toStr) }
                .sortedByDescending { it.seasonNumber }
                .take(4)
            // SkyShowtime RO dă numele episodului în română („Mâna destinului”): căutăm și în ro-RO.
            val languages = if (region == "RO") listOf("en-US", "ro-RO") else listOf("en-US")
            for (sn in seasons) {
                val ep = languages.firstNotNullOfOrNull { lang ->
                    season(id, sn.seasonNumber, lang)?.episodes?.firstOrNull { e ->
                        MatchRules.sameName(e.name, title) &&
                            e.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d) }.getOrNull() }
                                ?.let { d -> !d.isBefore(from) && !d.isAfter(to) } == true
                    }
                } ?: continue
                val m = episodeMatch(show, sn.seasonNumber, ep.episodeNumber, ep.name, ep.runtime)
                if (MatchRules.compatibleDuration(m.runtimeMs, durationMs)) {
                    found += m
                    if (found.size > 1) return null
                }
                break
            }
        }
        return found.singleOrNull()
    }

    internal data class EpisodeSeries(val tmdbId: Long, val season: Int?)

    /**
     * „Titlu greșit”: variantele cu numele ăsta, ca să alegi tu. Întâi episoadele cu exact acest nume
     * (serial + sezon/episod, din Wikidata → TMDb), apoi filmele cu acest nume (cu anul).
     */
    suspend fun alternatives(name: String): List<ScrobbleMatch> = withContext(Dispatchers.IO) {
        val title = name.trim()
        if (title.length < 2) return@withContext emptyList()
        val out = mutableListOf<ScrobbleMatch>()
        for (c in runCatching { wikidataSeriesForEpisode(title) }.getOrDefault(emptyList()).take(MAX_ALTERNATIVE_SHOWS)) {
            val show = runCatching {
                val details = tmdb.get("tv/${c.tmdbId}", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
                TvShow(details, TmdbListItem(id = details.id, name = details.name))
            }.getOrNull() ?: continue
            val m = runCatching {
                c.season?.let { sn ->
                    season(show.id, sn, "en-US")?.episodes?.let { pickEpisodeByName(it, title) }
                        ?.let { episodeMatch(show, sn, it.episodeNumber, it.name, it.runtime) }
                } ?: findByName(show, title)
            }.getOrNull() ?: continue
            out += m
        }
        val movies = runCatching {
            tmdb.get("search/movie", mapOf("query" to title, "language" to "en-US"), TmdbPage.serializer(TmdbListItem.serializer()))
        }.getOrNull()?.results.orEmpty().filterNot { it.adult }.take(MAX_ALTERNATIVE_MOVIES)
        movies.forEach { item ->
            out += ScrobbleMatch(
                MediaRef(MediaType.MOVIE, ExternalIds(tmdb = item.id), item.title ?: item.originalTitle ?: title, MatchRules.yearOf(item.releaseDate)),
                null,
            )
        }
        out.distinctBy { it.media.itemKey }
    }

    private suspend fun wikidataSeriesForEpisode(title: String, tracker: ExternalSearchTracker? = null): List<EpisodeSeries> {
        val escaped = title.replace("\\", "\\\\").replace("\"", "\\\"")
        val sparql = """
            SELECT DISTINCT ?tmdb ?sn WHERE {
              ?ep rdfs:label "$escaped"@en .
              ?ep wdt:P31/wdt:P279* wd:Q21191270 .
              ?ep wdt:P179 ?series .
              ?series wdt:P4983 ?tmdb .
              OPTIONAL { ?ep wdt:P4908 ?season . ?season p:P179 [ pq:P1545 ?sn ] . }
            } LIMIT 60
        """.trimIndent()
        val url = "https://query.wikidata.org/sparql?format=json&query=" + URLEncoder.encode(sparql, "UTF-8")
        val body = when (val outcome = httpGet(url)) {
            is FetchOutcome.Ok -> outcome.body
            is FetchOutcome.NetworkError -> {
                tracker?.hadNetworkError = true
                null
            }
        } ?: return emptyList()
        return parseWikidataEpisodeSeries(body)
    }

    internal fun parseWikidataEpisodeSeries(body: String): List<EpisodeSeries> = runCatching {
        val rows = json.parseToJsonElement(body).jsonObject["results"]?.jsonObject?.get("bindings")?.jsonArray ?: return emptyList()
        rows.mapNotNull { row ->
            val o = row as? JsonObject ?: return@mapNotNull null
            val id = o["tmdb"]?.jsonObject?.get("value")?.jsonPrimitive?.content?.toLongOrNull() ?: return@mapNotNull null
            EpisodeSeries(id, o["sn"]?.jsonObject?.get("value")?.jsonPrimitive?.content?.toIntOrNull())
        }.groupBy { it.tmdbId }.map { (id, list) -> EpisodeSeries(id, list.firstNotNullOfOrNull { it.season }) }
    }.getOrDefault(emptyList())

    private suspend fun named(g: TitleGuess.NamedEpisode, tracker: ExternalSearchTracker? = null): ScrobbleMatch? {
        for (show in searchShows(g.show, limit = 3, tracker = tracker)) {
            findByName(show, g.episodeTitle)?.let { return it }
        }
        return null
    }

    private suspend fun seasonNamed(g: TitleGuess.SeasonNamedEpisode, tracker: ExternalSearchTracker? = null): ScrobbleMatch? {
        for (show in searchShows(g.show, limit = 3, tracker = tracker)) {
            val season = g.season
            if (season != null && show.details.seasons.any { it.seasonNumber == season }) {
                for (lang in LANGUAGES) {
                    val episodes = season(show.id, season, lang)?.episodes ?: continue
                    val ep = pickEpisodeByName(episodes, g.episodeTitle) ?: continue
                    return episodeMatch(show, season, ep.episodeNumber, ep.name, ep.runtime)
                }
            }
            // Netflix numerotează uneori altfel („Partea 2”): căutăm în toate sezoanele.
            findByName(show, g.episodeTitle, preferred = season)?.let { return it }
        }
        return null
    }

    private suspend fun findByName(show: TvShow, episodeTitle: String, preferred: Int? = null): ScrobbleMatch? {
        val seasons = show.details.seasons
            .filter { it.seasonNumber > 0 && it.seasonNumber != preferred }
            .sortedByDescending { it.seasonNumber }
            .take(MAX_SEASONS_SCANNED)
        if (seasons.isEmpty()) return null
        val semaphore = Semaphore(3)
        for (lang in FIND_BY_NAME_LANGUAGES) {
            val matched = coroutineScope {
                val jobs = seasons.map { s ->
                    async {
                        semaphore.withPermit {
                            val details = season(show.id, s.seasonNumber, lang) ?: return@withPermit null
                            val ep = pickEpisodeByName(details.episodes, episodeTitle) ?: return@withPermit null
                            episodeMatch(show, s.seasonNumber, ep.episodeNumber, ep.name, ep.runtime)
                        }
                    }
                }
                for (job in jobs) {
                    val result = job.await()
                    if (result != null) {
                        jobs.forEach { if (it != job) it.cancel() }
                        return@coroutineScope result
                    }
                }
                null
            }
            if (matched != null) return matched
        }
        return null
    }

    private fun pickEpisodeByName(episodes: List<ro.ak.vodunify.core.tmdb.TmdbEpisode>, target: String): ro.ak.vodunify.core.tmdb.TmdbEpisode? {
        episodes.firstOrNull { MatchRules.sameName(it.name, target) }?.let { return it }
        val base = MatchRules.stripEpisodePartSuffix(target) ?: return null
        val loose = episodes.filter { ep ->
            val n = ep.name ?: return@filter false
            MatchRules.sameName(n, base) || MatchRules.sameName(MatchRules.stripEpisodePartSuffix(n), base)
        }
        return loose.singleOrNull()
    }

    private fun episodeMatch(show: TvShow, season: Int, episode: Int, name: String?, runtime: Int?) = ScrobbleMatch(
        media = MediaRef(
            type = MediaType.EPISODE,
            ids = ExternalIds(tmdb = show.id, imdb = show.details.externalIds?.imdbId),
            title = show.name,
            year = show.year,
            season = season,
            episode = episode,
            episodeTitle = name,
        ),
        runtimeMs = runtime?.let { TimeUnit.MINUTES.toMillis(it.toLong()) } ?: show.runtimeMs,
    )

    private suspend fun movie(
        g: TitleGuess.Movie,
        durationMs: Long?,
        tracker: ExternalSearchTracker? = null,
    ): ScrobbleMatch? {
        val runtimes = HashMap<Long, Long?>()
        suspend fun cachedMovieRuntime(id: Long): Long? =
            if (runtimes.containsKey(id)) runtimes[id] else movieRuntime(id).also { runtimes[id] = it }

        suspend fun pickMovieMatch(
            results: List<TmdbListItem>,
            targetYear: Int?,
            maxYearDiff: Int,
        ): ScrobbleMatch? {
            val nonAdult = results.filterNot { it.adult }
            val candidates = nonAdult.map {
                MatchRules.Candidate(it.id, listOf(it.title, it.originalTitle), MatchRules.yearOf(it.releaseDate))
            }
            val exact = candidates.filter { c ->
                c.names.any { MatchRules.sameName(it, g.title) } &&
                    (targetYear == null || (c.year != null && kotlin.math.abs(c.year - targetYear) <= maxYearDiff))
            }
            if (exact.isEmpty()) return null
            val compatible = if (durationMs != null && exact.size > 1) {
                exact.take(4).filter { MatchRules.compatibleDuration(cachedMovieRuntime(it.id), durationMs) }.ifEmpty { exact }
            } else {
                exact
            }
            // Mai multe filme cu același nume: diferența minimă de an, apoi durata cea mai apropiată.
            val ordered = if (targetYear != null) {
                val minDiff = compatible.minOf { kotlin.math.abs(it.year!! - targetYear) }
                compatible.filter { kotlin.math.abs(it.year!! - targetYear) == minDiff }
            } else {
                compatible
            }
            val pick = if (ordered.size > 1 && durationMs != null) {
                ordered.take(4).minByOrNull { c ->
                    kotlin.math.abs((cachedMovieRuntime(c.id) ?: (Long.MAX_VALUE / 2)) - durationMs)
                } ?: ordered.first()
            } else {
                ordered.first()
            }
            val runtime = cachedMovieRuntime(pick.id)
            if (!MatchRules.compatibleDuration(runtime, durationMs)) return null
            val item = nonAdult.first { it.id == pick.id }
            return ScrobbleMatch(
                media = MediaRef(
                    type = MediaType.MOVIE,
                    ids = ExternalIds(tmdb = pick.id),
                    title = item.title ?: item.originalTitle ?: g.title,
                    year = pick.year,
                ),
                runtimeMs = runtime,
            )
        }

        val suggestions = linkedMapOf<Long, TmdbListItem>()
        for (lang in LANGUAGES) {
            val page = tmdb.get(
                "search/movie",
                mapOf("query" to g.title, "language" to lang, "year" to g.year?.toString()),
                TmdbPage.serializer(TmdbListItem.serializer()),
            )
            page.results.filterNot { it.adult }.take(5).forEach { suggestions.putIfAbsent(it.id, it) }
            pickMovieMatch(page.results, targetYear = g.year, maxYearDiff = 0)?.let { return it }
        }
        if (g.year != null) {
            for (lang in LANGUAGES) {
                val page = tmdb.get(
                    "search/movie",
                    mapOf("query" to g.title, "language" to lang),
                    TmdbPage.serializer(TmdbListItem.serializer()),
                )
                page.results.filterNot { it.adult }.take(5).forEach { suggestions.putIfAbsent(it.id, it) }
                pickMovieMatch(page.results, targetYear = g.year, maxYearDiff = 1)?.let { return it }
            }
        }
        val item = matchingAlias("movie", g.title, suggestions.values)
            ?: externalMovieItem(g.title, g.year, tracker)
            ?: return null
        val runtime = cachedMovieRuntime(item.id)
        if (!MatchRules.compatibleDuration(runtime, durationMs)) return null
        return ScrobbleMatch(
            MediaRef(
                MediaType.MOVIE,
                ExternalIds(tmdb = item.id),
                item.title ?: item.originalTitle ?: g.title,
                MatchRules.yearOf(item.releaseDate),
            ),
            runtime,
        )
    }

    // ---------- Rezervă documentare / titluri localizate: IMDb + Wikidata → TMDb ----------

    private fun isTransientError(t: Throwable): Boolean =
        t is IOException || (t is TmdbHttpException && (t.code == 429 || t.code >= 500))

    private suspend fun externalTvItem(name: String, tracker: ExternalSearchTracker? = null): TmdbListItem? {
        val key = "tv:${TitleParser.normalize(name)}"
        val now = nowMs()
        if (isExternalMiss(key, now)) return null
        val localTracker = tracker ?: ExternalSearchTracker()
        val imdbId = imdbSuggestionId(name, isTv = true, year = null, tracker = localTracker)
        val fromImdb = try {
            imdbId?.let { tmdbFind(it, isTv = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isTransientError(e)) localTracker.hadNetworkError = true
            null
        }
        if (fromImdb != null) return fromImdb
        val (tmdbTvId, wdImdbId) = wikidataExternalIds(name, isTv = true, tracker = localTracker)
        if (tmdbTvId != null) {
            try {
                tmdb.get("tv/$tmdbTvId", mapOf("language" to "en-US"), TmdbListItem.serializer(), TmdbClient.LONG_TTL)
                    .let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isTransientError(e)) localTracker.hadNetworkError = true
                else if (e !is TmdbHttpException) throw e
            }
        }
        val fromWd = try {
            wdImdbId?.let { tmdbFind(it, isTv = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isTransientError(e)) localTracker.hadNetworkError = true
            null
        }
        if (fromWd != null) return fromWd
        if (!localTracker.hadNetworkError) recordExternalMiss(key, now)
        return null
    }

    private suspend fun externalMovieItem(name: String, year: Int?, tracker: ExternalSearchTracker? = null): TmdbListItem? {
        val key = "movie:${TitleParser.normalize(name)}:${year ?: 0}"
        val now = nowMs()
        if (isExternalMiss(key, now)) return null
        val localTracker = tracker ?: ExternalSearchTracker()
        val imdbId = imdbSuggestionId(name, isTv = false, year = year, tracker = localTracker)
        val fromImdb = try {
            imdbId?.let { tmdbFind(it, isTv = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isTransientError(e)) localTracker.hadNetworkError = true
            null
        }
        if (fromImdb != null) return fromImdb
        val (tmdbMovieId, wdImdbId) = wikidataExternalIds(name, isTv = false, tracker = localTracker)
        if (tmdbMovieId != null) {
            try {
                tmdb.get("movie/$tmdbMovieId", mapOf("language" to "en-US"), TmdbListItem.serializer(), TmdbClient.LONG_TTL)
                    .takeIf { !it.adult }?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isTransientError(e)) localTracker.hadNetworkError = true
                else if (e !is TmdbHttpException) throw e
            }
        }
        val fromWd = try {
            wdImdbId?.let { tmdbFind(it, isTv = false) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isTransientError(e)) localTracker.hadNetworkError = true
            null
        }
        if (fromWd != null) return fromWd
        if (!localTracker.hadNetworkError) recordExternalMiss(key, now)
        return null
    }

    private suspend fun tmdbFind(imdbId: String, isTv: Boolean): TmdbListItem? {
        val res = try {
            tmdb.get("find/$imdbId", mapOf("external_source" to "imdb_id", "language" to "en-US"), TmdbFindResult.serializer(), TmdbClient.LONG_TTL)
        } catch (e: TmdbHttpException) {
            if (e.code == 404) return null else throw e
        }
        return if (isTv) res.tvResults.firstOrNull() else res.movieResults.firstOrNull { !it.adult }
    }

    private suspend fun imdbSuggestionId(
        name: String,
        isTv: Boolean,
        year: Int?,
        tracker: ExternalSearchTracker? = null,
    ): String? {
        val encoded = URLEncoder.encode(name.trim().lowercase(), "UTF-8").replace("+", "%20")
        return when (val outcome = httpGet("https://v3.sg.media-imdb.com/suggestion/x/$encoded.json")) {
            is FetchOutcome.Ok -> outcome.body?.let { parseImdbSuggestion(it, name, isTv, year) }
            is FetchOutcome.NetworkError -> {
                tracker?.hadNetworkError = true
                null
            }
        }
    }

    private suspend fun wikidataExternalIds(
        name: String,
        isTv: Boolean,
        tracker: ExternalSearchTracker? = null,
    ): Pair<Long?, String?> {
        val encoded = URLEncoder.encode(name.trim(), "UTF-8")
        var qid: String? = null
        for (lang in listOf("ro", "en")) {
            when (val outcome = httpGet("https://www.wikidata.org/w/api.php?action=wbsearchentities&search=$encoded&language=$lang&format=json&limit=5")) {
                is FetchOutcome.Ok -> {
                    val searchBody = outcome.body ?: continue
                    qid = parseWikidataSearchEntityId(searchBody, name)
                    if (qid != null) break
                }
                is FetchOutcome.NetworkError -> {
                    tracker?.hadNetworkError = true
                }
            }
        }
        qid ?: return null to null
        return when (val outcome = httpGet("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$qid&props=claims&format=json")) {
            is FetchOutcome.Ok -> {
                val entityBody = outcome.body ?: return null to null
                parseWikidataClaims(entityBody, qid, isTv)
            }
            is FetchOutcome.NetworkError -> {
                tracker?.hadNetworkError = true
                null to null
            }
        }
    }

    private suspend fun httpGet(url: String): FetchOutcome = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url(url).header("User-Agent", "AKVodUnify/1.0").build()
            extClient.newCall(req).execute().use { r ->
                when {
                    r.isSuccessful -> FetchOutcome.Ok(r.body?.string())
                    r.code == 404 -> FetchOutcome.Ok(null)
                    r.code == 429 || r.code >= 500 -> FetchOutcome.NetworkError
                    else -> FetchOutcome.Ok(null)
                }
            }
        } catch (_: IOException) {
            FetchOutcome.NetworkError
        }
    }

    internal fun hasExternalMiss(key: String): Boolean = synchronized(externalMisses) {
        externalMisses.containsKey(key)
    }

    private fun isExternalMiss(key: String, now: Long): Boolean = synchronized(externalMisses) {
        val at = externalMisses[key] ?: return false
        if (now - at < EXTERNAL_MISS_TTL_MS) {
            true
        } else {
            externalMisses.remove(key)
            false
        }
    }

    private fun recordExternalMiss(key: String, now: Long = nowMs()) {
        externalMisses[key] = now
    }

    internal fun parseImdbSuggestion(body: String, name: String, isTv: Boolean, year: Int?): String? = runCatching {
        val arr = json.parseToJsonElement(body).jsonObject["d"]?.jsonArray ?: return null
        val qNorm = TitleParser.normalize(name)
        val candidates = arr.mapNotNull { it as? JsonObject }.filter { obj ->
            val id = obj["id"]?.jsonPrimitive?.content ?: return@filter false
            if (!id.startsWith("tt")) return@filter false
            val title = obj["l"]?.jsonPrimitive?.content ?: return@filter false
            if (TitleParser.normalize(title) != qNorm) return@filter false
            val q = obj["q"]?.jsonPrimitive?.content.orEmpty().lowercase()
            val matchesKind = if (isTv) q.contains("tv series") || q.contains("mini-series") else !q.contains("tv series") && !q.contains("mini-series")
            matchesKind
        }
        val byYear = year?.let { y -> candidates.firstOrNull { it["y"]?.jsonPrimitive?.content?.toIntOrNull() == y } }
        (byYear ?: candidates.firstOrNull())?.get("id")?.jsonPrimitive?.content
    }.getOrNull()

    internal fun parseWikidataSearchEntityId(body: String, name: String): String? = runCatching {
        val qNorm = TitleParser.normalize(name)
        val arr = json.parseToJsonElement(body).jsonObject["search"]?.jsonArray ?: return null
        arr.mapNotNull { it as? JsonObject }.firstOrNull { item ->
            val label = item["label"]?.jsonPrimitive?.content
            val match = item["match"]?.jsonObject?.get("text")?.jsonPrimitive?.content
            val desc = item["description"]?.jsonPrimitive?.content.orEmpty().lowercase()
            val nameOk = TitleParser.normalize(label.orEmpty()) == qNorm || TitleParser.normalize(match.orEmpty()) == qNorm
            val mediaDesc = desc.isEmpty() || listOf("film", "movie", "documentary", "documentar", "series", "serial", "television", "televiziune", "miniseries", "short").any { it in desc }
            nameOk && mediaDesc
        }?.get("id")?.jsonPrimitive?.content
    }.getOrNull()

    internal fun parseWikidataClaims(body: String, qid: String, isTv: Boolean): Pair<Long?, String?> = runCatching {
        val claims = json.parseToJsonElement(body).jsonObject["entities"]?.jsonObject
            ?.get(qid)?.jsonObject?.get("claims")?.jsonObject ?: return null to null
        fun firstClaimString(prop: String): String? = claims[prop]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("mainsnak")?.jsonObject?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.content
        val tmdbProp = if (isTv) "P4983" else "P4947"
        val tmdbId = firstClaimString(tmdbProp)?.toLongOrNull()
        val imdbId = firstClaimString("P345")?.takeIf { it.startsWith("tt") }
        tmdbId to imdbId
    }.getOrNull() ?: (null to null)

    @Serializable
    private data class AlternativeName(val title: String = "")

    @Serializable
    private data class AlternativeNames(
        val titles: List<AlternativeName> = emptyList(),
        val results: List<AlternativeName> = emptyList(),
    )

    /** Un alias este acceptat când TMDb îl declară și există un singur candidat pentru el. */
    private suspend fun matchingAlias(kind: String, name: String, candidates: Collection<TmdbListItem>): TmdbListItem? {
        val matches = mutableListOf<TmdbListItem>()
        for (item in candidates.take(5)) {
            val aliases = try {
                tmdb.get("$kind/${item.id}/alternative_titles", emptyMap(), AlternativeNames.serializer(), TmdbClient.LONG_TTL)
            } catch (e: TmdbHttpException) {
                if (e.code == 404) continue else throw e
            }
            if ((aliases.titles + aliases.results).any { MatchRules.sameName(it.title, name) }) matches += item
        }
        return matches.singleOrNull()
    }

    private suspend fun movieRuntime(id: Long): Long? = try {
        tmdb.get("movie/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL).runtime
    } catch (e: TmdbHttpException) {
        if (e.code == 404) null else throw e
    }?.takeIf { it > 0 }?.let { TimeUnit.MINUTES.toMillis(it.toLong()) }

    /** Durata titlului din TMDb (folosită la „Titlu greșit” când playerul nu trimite durata). */
    suspend fun runtimeFor(media: MediaRef): Long? {
        val id = media.ids.tmdb ?: return null
        return when (media.type) {
            MediaType.MOVIE -> movieRuntime(id)
            MediaType.EPISODE -> {
                val sn = media.season
                val ep = media.episode
                val epMin = if (sn != null && ep != null) {
                    season(id, sn, "en-US")?.episodes?.firstOrNull { it.episodeNumber == ep }?.runtime
                } else null
                if (epMin != null && epMin > 0) TimeUnit.MINUTES.toMillis(epMin.toLong())
                else runCatching {
                    tmdb.get("tv/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
                        .episodeRunTime.firstOrNull()?.takeIf { it > 0 }?.let { TimeUnit.MINUTES.toMillis(it.toLong()) }
                }.getOrNull()
            }
            MediaType.SHOW -> null
        }
    }

    private companion object {
        val LANGUAGES = listOf("ro-RO", "en-US")
        val FIND_BY_NAME_LANGUAGES = listOf("en-US", "ro-RO")
        const val MAX_SEASONS_SCANNED = 50
        const val MAX_LOCAL_SHOWS = 25
        const val MAX_EPISODE_ONLY_SHOWS = 5
        const val MAX_AIR_DATE_SHOWS = 60
        private const val MAX_ALTERNATIVE_SHOWS = 8
        private const val MAX_ALTERNATIVE_MOVIES = 10
        const val MISS_TTL_MS = 10 * 60_000L
        val EXTERNAL_MISS_TTL_MS = TimeUnit.MINUTES.toMillis(30)
        const val AIR_DATE_WINDOW_DAYS = 3L
        const val AIR_DATE_PAGES = 3
        const val AIR_DATE_PAGES_WIDE = 6
        const val MAX_UNLISTED_AHEAD = 6
    }
}
