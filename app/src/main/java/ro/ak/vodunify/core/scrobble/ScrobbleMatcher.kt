package ro.ak.vodunify.core.scrobble

import kotlinx.coroutines.Dispatchers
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
        return diff <= (maxOf(runtimeMs, reportedMs) * 0.50).toLong()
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
    private val extClient by lazy { http.newBuilder().callTimeout(8, TimeUnit.SECONDS).build() }
    private val externalMisses = Collections.synchronizedSet(HashSet<String>())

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
        val now = System.currentTimeMillis()
        misses[key]?.let { at -> if (now - at < MISS_TTL_MS) return null else misses.remove(key) }
        var result: ScrobbleMatch? = null
        // Episoade numerotate: întâi ipotezele în care și numele episodului se potrivește cu TMDb
        // (așa alegem corect care câmp e serialul), apoi oricare cu sezon/episod valid.
        val numberedGuesses = guesses.filterIsInstance<TitleGuess.NumberedEpisode>()
        for (g in numberedGuesses.filter { it.episodeTitle != null }) {
            result = numbered(g, strict = true)
            if (result != null) break
        }
        if (result == null) {
            for (g in guesses) {
                result = when (g) {
                    is TitleGuess.NumberedEpisode -> numbered(g, strict = false)
                    is TitleGuess.NamedEpisode -> named(g)
                    is TitleGuess.SeasonNamedEpisode -> seasonNamed(g)
                    is TitleGuess.Movie -> movie(g, durationMs)
                }
                if (result != null) break
            }
        }
        if (result != null) memo[key] = result else misses[key] = now
        return result
    }

    private suspend fun searchShow(name: String): TvShow? {
        searchShowExact(name, null)?.let { return it }
        // „The Office (U.S.)”: căutăm „The Office” și preferăm varianta din țara aceea.
        val (base, country) = MatchRules.countryQualifier(name) ?: return null
        return searchShowExact(base, country)
    }

    private suspend fun searchShowExact(name: String, country: String?): TvShow? {
        val suggestions = linkedMapOf<Long, TmdbListItem>()
        for (lang in LANGUAGES) {
            val page = tmdb.get("search/tv", mapOf("query" to name, "language" to lang), TmdbPage.serializer(TmdbListItem.serializer()))
            page.results.take(5).forEach { suggestions.putIfAbsent(it.id, it) }
            val pick = MatchRules.pickExact(
                name,
                page.results.map { MatchRules.Candidate(it.id, listOf(it.name, it.originalName), MatchRules.yearOf(it.firstAirDate), it.originCountry) },
                country = country,
            ) ?: continue
            val details = tmdb.get("tv/${pick.id}", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
            return TvShow(details, page.results.first { it.id == pick.id })
        }
        val aliases = suggestions.values.filter { country == null || country in it.originCountry }
        val aliasMatch = matchingAlias("tv", name, aliases)
        val item = aliasMatch ?: (if (country == null) externalTvItem(name) else null) ?: return null
        val details = tmdb.get("tv/${item.id}", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
        return TvShow(details, item)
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
    private suspend fun numbered(g: TitleGuess.NumberedEpisode, strict: Boolean): ScrobbleMatch? {
        val show = searchShow(g.show) ?: return null
        val seasons = show.details.seasons.filter { it.seasonNumber > 0 }
        val seasonNumber = g.season?.let { remapSeason(show, it) } ?: when {
            seasons.size == 1 -> seasons.first().seasonNumber
            // Fără sezon, dar cu numele episodului: îl căutăm după nume.
            g.episodeTitle != null -> return findByName(show, g.episodeTitle)
            else -> return null
        }
        val s = season(show.id, seasonNumber, "en-US") ?: return null
        val ep = s.episodes.firstOrNull { it.episodeNumber == g.episode }
            ?: return if (strict) null else notYetListed(show, s, g, seasons)
        if (strict) {
            val title = g.episodeTitle ?: return null
            val nameMatches = MatchRules.sameName(ep.name, title) ||
                season(show.id, seasonNumber, "ro-RO")?.episodes
                    ?.firstOrNull { it.episodeNumber == g.episode }
                    ?.let { MatchRules.sameName(it.name, title) } == true
            if (!nameMatches) return null
        }
        return episodeMatch(show, seasonNumber, ep.episodeNumber, ep.name, ep.runtime)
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
        val now = System.currentTimeMillis()
        misses[key]?.let { at -> if (now - at < MISS_TTL_MS) return null else misses.remove(key) }
        // Data apariției de la Peacock bate Wikidata: „Talk Dirty to Me” e și Silk Stalkings S6E7 (1997),
        // dar Ted S2E1 (2026) a apărut la data trimisă (29.11). Wikidata nu știe încă episoadele noi.
        if (airDate != null) {
            byAirDate(title, durationMs, providerIds, region, airDate, lookbackDays)?.let { memo[key] = it; return it }
        }
        val candidates = wikidataSeriesForEpisode(title)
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
                season(show.id, sn, "en-US")?.episodes?.let { pickEpisodeByName(it, title) }
                    ?.let { episodeMatch(show, sn, it.episodeNumber, it.name, it.runtime) }
            } ?: findByName(show, title) ?: continue
            if (MatchRules.compatibleDuration(m.runtimeMs, durationMs)) found += m
        }
        val result = when {
            found.size <= 1 -> found.firstOrNull()
            durationMs == null -> null
            else -> {
                // Mai multe seriale: alegem durata clar cea mai apropiată (cel puțin 1 minut diferență).
                val sorted = found.sortedBy { kotlin.math.abs((it.runtimeMs ?: Long.MAX_VALUE / 2) - durationMs) }
                val d0 = kotlin.math.abs((sorted[0].runtimeMs ?: Long.MAX_VALUE / 2) - durationMs)
                val d1 = kotlin.math.abs((sorted[1].runtimeMs ?: Long.MAX_VALUE / 2) - durationMs)
                sorted[0].takeIf { d1 - d0 >= 60_000L }
            }
        }
        if (result != null) memo[key] = result else misses[key] = now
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
        for (id in shows) {
            val details = runCatching {
                tmdb.get("tv/$id", mapOf("language" to "en-US"), TmdbTitleDetails.serializer(), TmdbClient.LONG_TTL)
            }.getOrNull() ?: continue
            // Sărim serialele care nu au avut niciun episod în fereastra [from, to].
            val lastAir = details.lastEpisodeToAir?.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d) }.getOrNull() }
            val nextAir = details.nextEpisodeToAir?.airDate?.let { d -> runCatching { java.time.LocalDate.parse(d) }.getOrNull() }
            if (lastAir != null && lastAir.isBefore(from) && (nextAir == null || nextAir.isAfter(to))) continue
            val show = TvShow(details, TmdbListItem(id = details.id, name = details.name))
            // Doar sezoanele care au putut avea episoade în fereastră (ultimele două).
            val seasons = details.seasons.filter { it.seasonNumber > 0 }.sortedByDescending { it.seasonNumber }.take(2)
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

    private suspend fun wikidataSeriesForEpisode(title: String): List<EpisodeSeries> {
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
        val body = httpGet(url) ?: return emptyList()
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

    private suspend fun named(g: TitleGuess.NamedEpisode): ScrobbleMatch? {
        val show = searchShow(g.show) ?: return null
        return findByName(show, g.episodeTitle)
    }

    private suspend fun seasonNamed(g: TitleGuess.SeasonNamedEpisode): ScrobbleMatch? {
        val show = searchShow(g.show) ?: return null
        val season = g.season
        if (season != null && show.details.seasons.any { it.seasonNumber == season }) {
            for (lang in LANGUAGES) {
                val episodes = season(show.id, season, lang)?.episodes ?: continue
                val ep = pickEpisodeByName(episodes, g.episodeTitle) ?: continue
                return episodeMatch(show, season, ep.episodeNumber, ep.name, ep.runtime)
            }
        }
        // Netflix numerotează uneori altfel („Partea 2”): căutăm în toate sezoanele.
        return findByName(show, g.episodeTitle, preferred = season)
    }

    private suspend fun findByName(show: TvShow, episodeTitle: String, preferred: Int? = null): ScrobbleMatch? {
        val seasons = show.details.seasons
            .filter { it.seasonNumber > 0 && it.seasonNumber != preferred }
            .sortedByDescending { it.seasonNumber }
            .take(MAX_SEASONS_SCANNED)
        for (lang in LANGUAGES) {
            for (s in seasons) {
                val details = season(show.id, s.seasonNumber, lang) ?: continue
                val ep = pickEpisodeByName(details.episodes, episodeTitle) ?: continue
                return episodeMatch(show, s.seasonNumber, ep.episodeNumber, ep.name, ep.runtime)
            }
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

    private suspend fun movie(g: TitleGuess.Movie, durationMs: Long?): ScrobbleMatch? {
        val suggestions = linkedMapOf<Long, TmdbListItem>()
        for (lang in LANGUAGES) {
            val page = tmdb.get("search/movie", mapOf("query" to g.title, "language" to lang, "year" to g.year?.toString()), TmdbPage.serializer(TmdbListItem.serializer()))
            page.results.filterNot { it.adult }.take(5).forEach { suggestions.putIfAbsent(it.id, it) }
            val candidates = page.results.filter { !it.adult }
                .map { MatchRules.Candidate(it.id, listOf(it.title, it.originalTitle), MatchRules.yearOf(it.releaseDate)) }
            val exact = candidates.filter { c -> c.names.any { MatchRules.sameName(it, g.title) } }
            if (exact.isEmpty()) continue
            val compatible = if (durationMs != null && exact.size > 1) {
                exact.take(4).filter { MatchRules.compatibleDuration(movieRuntime(it.id), durationMs) }.ifEmpty { exact }
            } else {
                exact
            }
            // Mai multe filme cu același nume: anul, apoi durata cea mai apropiată.
            val byYear = g.year?.let { y -> compatible.firstOrNull { it.year == y } }
            val closest = if (compatible.size > 1 && durationMs != null) {
                compatible.take(4).minByOrNull { c -> kotlin.math.abs((movieRuntime(c.id) ?: (Long.MAX_VALUE / 2)) - durationMs) }
            } else {
                null
            }
            val pick = byYear ?: closest ?: compatible.first()
            val runtime = movieRuntime(pick.id)
            if (!MatchRules.compatibleDuration(runtime, durationMs)) continue
            val item = page.results.first { it.id == pick.id }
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
        val item = matchingAlias("movie", g.title, suggestions.values)
            ?: externalMovieItem(g.title, g.year)
            ?: return null
        val runtime = movieRuntime(item.id)
        if (!MatchRules.compatibleDuration(runtime, durationMs)) return null
        return ScrobbleMatch(
            MediaRef(MediaType.MOVIE, ExternalIds(tmdb = item.id), item.title ?: item.originalTitle ?: g.title,
                MatchRules.yearOf(item.releaseDate)),
            runtime,
        )
    }

    // ---------- Rezervă documentare / titluri localizate: IMDb + Wikidata → TMDb ----------

    private suspend fun externalTvItem(name: String): TmdbListItem? {
        val key = "tv:${TitleParser.normalize(name)}"
        if (key in externalMisses) return null
        val imdbId = imdbSuggestionId(name, isTv = true, year = null)
        imdbId?.let { tmdbFind(it, isTv = true) }?.let { return it }
        val (tmdbTvId, wdImdbId) = wikidataExternalIds(name, isTv = true)
        tmdbTvId?.let { id ->
            runCatching { tmdb.get("tv/$id", mapOf("language" to "en-US"), TmdbListItem.serializer(), TmdbClient.LONG_TTL) }
                .getOrNull()?.let { return it }
        }
        wdImdbId?.let { tmdbFind(it, isTv = true) }?.let { return it }
        recordExternalMiss(key)
        return null
    }

    private suspend fun externalMovieItem(name: String, year: Int?): TmdbListItem? {
        val key = "movie:${TitleParser.normalize(name)}:${year ?: 0}"
        if (key in externalMisses) return null
        val imdbId = imdbSuggestionId(name, isTv = false, year = year)
        imdbId?.let { tmdbFind(it, isTv = false) }?.let { return it }
        val (tmdbMovieId, wdImdbId) = wikidataExternalIds(name, isTv = false)
        tmdbMovieId?.let { id ->
            runCatching { tmdb.get("movie/$id", mapOf("language" to "en-US"), TmdbListItem.serializer(), TmdbClient.LONG_TTL) }
                .getOrNull()?.takeIf { !it.adult }?.let { return it }
        }
        wdImdbId?.let { tmdbFind(it, isTv = false) }?.let { return it }
        recordExternalMiss(key)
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

    private suspend fun imdbSuggestionId(name: String, isTv: Boolean, year: Int?): String? {
        val encoded = URLEncoder.encode(name.trim().lowercase(), "UTF-8").replace("+", "%20")
        val body = httpGet("https://v3.sg.media-imdb.com/suggestion/x/$encoded.json") ?: return null
        return parseImdbSuggestion(body, name, isTv, year)
    }

    private suspend fun wikidataExternalIds(name: String, isTv: Boolean): Pair<Long?, String?> {
        val encoded = URLEncoder.encode(name.trim(), "UTF-8")
        var qid: String? = null
        for (lang in listOf("ro", "en")) {
            val searchBody = httpGet("https://www.wikidata.org/w/api.php?action=wbsearchentities&search=$encoded&language=$lang&format=json&limit=5")
                ?: continue
            qid = parseWikidataSearchEntityId(searchBody, name)
            if (qid != null) break
        }
        qid ?: return null to null
        val entityBody = httpGet("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$qid&props=claims&format=json")
            ?: return null to null
        return parseWikidataClaims(entityBody, qid, isTv)
    }

    private suspend fun httpGet(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(url).header("User-Agent", "AKVodUnify/1.0").build()
            extClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()
    }

    private fun recordExternalMiss(key: String) {
        if (externalMisses.size > 500) externalMisses.clear()
        externalMisses.add(key)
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
        const val MAX_SEASONS_SCANNED = 50
        const val MAX_EPISODE_ONLY_SHOWS = 5
        private const val MAX_ALTERNATIVE_SHOWS = 8
        private const val MAX_ALTERNATIVE_MOVIES = 10
        const val MISS_TTL_MS = 10 * 60_000L
        const val AIR_DATE_WINDOW_DAYS = 3L
        const val AIR_DATE_PAGES = 3
        const val AIR_DATE_PAGES_WIDE = 6
        const val MAX_UNLISTED_AHEAD = 6
    }
}
