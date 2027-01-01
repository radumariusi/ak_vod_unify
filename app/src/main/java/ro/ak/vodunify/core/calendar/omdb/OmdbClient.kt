package ro.ak.vodunify.core.calendar.omdb

import ro.ak.vodunify.core.calendar.model.ImdbRating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import ro.ak.vodunify.core.net.readResponse
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Source of IMDb ratings. */
interface ImdbRatings {
    /** Null when the show is unknown, the key is wrong or the daily limit is reached. */
    suspend fun rating(imdbId: String, apiKey: String): ImdbRating?
}

@Serializable
internal data class OmdbRatingEntry(
    @SerialName("Source") val source: String = "",
    @SerialName("Value") val value: String = "",
)

@Serializable
internal data class OmdbResponse(
    @SerialName("Response") val response: String = "False",
    @SerialName("Error") val error: String? = null,
    val imdbID: String? = null,
    val imdbRating: String? = null,
    val imdbVotes: String? = null,
    @SerialName("Ratings") val ratings: List<OmdbRatingEntry> = emptyList(),
    @SerialName("Metascore") val metascore: String? = null,
    @SerialName("Rated") val rated: String? = null,
    @SerialName("Awards") val awards: String? = null,
    @SerialName("BoxOffice") val boxOffice: String? = null,
    @SerialName("Country") val country: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Released") val released: String? = null,
    @SerialName("Plot") val plot: String? = null,
    @SerialName("Director") val director: String? = null,
    @SerialName("Writer") val writer: String? = null,
    @SerialName("Actors") val actors: String? = null,
)

data class OmdbExtras(
    val imdbRating: Double? = null,
    val imdbVotes: Int = 0,
    val rottenTomatoes: Int? = null,
    val metacritic: Int? = null,
    val rated: String? = null,
    val awards: String? = null,
    val boxOffice: String? = null,
)

data class OmdbEpisodeExtras(
    val imdbId: String? = null,
    val imdbRating: Double? = null,
    val imdbVotes: Int = 0,
    val rated: String? = null,
    val plot: String? = null,
    val director: String? = null,
    val writer: String? = null,
    val actors: String? = null,
    val released: String? = null,
)

@Serializable
internal data class OmdbSeasonEpisode(
    @SerialName("Episode") val episode: String? = null,
    val imdbRating: String? = null,
)

@Serializable
internal data class OmdbSeasonResponse(
    @SerialName("Response") val response: String = "False",
    @SerialName("Error") val error: String? = null,
    @SerialName("Episodes") val episodes: List<OmdbSeasonEpisode> = emptyList(),
)

/**
 * IMDb rating and votes through OMDb (free key: 1,000 requests a day).
 * Results are cached for [ttlMillis], misses included, so a week view does not
 * spend the daily quota. After an invalid key or the daily limit, it stops
 * asking until the key changes.
 */
class OmdbClient(
    private val http: OkHttpClient,
    baseUrl: String = DEFAULT_BASE_URL,
    private val ttlMillis: Long = 24 * 60 * 60 * 1000L,
    private val now: () -> Long = System::currentTimeMillis,
) : ImdbRatings {

    private class InFlightEntry<T>(val waiters: AtomicInteger = AtomicInteger(0)) {
        lateinit var job: Deferred<T>
    }

    private data class OmdbEntry(val rating: ImdbRating?, val extras: OmdbExtras?)

    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val inFlightScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightRating = ConcurrentHashMap<String, InFlightEntry<OmdbEntry?>>()
    private val inFlightSeason = ConcurrentHashMap<String, InFlightEntry<Map<Int, Double>>>()
    private val inFlightEpisode = ConcurrentHashMap<String, InFlightEntry<OmdbEpisodeExtras?>>()
    private val cache = ConcurrentHashMap<String, Pair<Long, OmdbEntry?>>()
    private val episodeCache = ConcurrentHashMap<String, Pair<Long, OmdbEpisodeExtras?>>()
    /** Cheia oprită (cheie greșită / limita zilnică) și până când; după o oră încercăm din nou. */
    @Volatile private var blockedKey: String? = null
    @Volatile private var blockedAt: Long = 0L

    private fun blocked(apiKey: String): Boolean {
        if (apiKey != blockedKey) return false
        if (now() - blockedAt > BLOCK_MS) { blockedKey = null; return false }
        return true
    }

    private fun block(apiKey: String) { blockedKey = apiKey; blockedAt = now() }

    private suspend fun <T> coalesce(
        map: ConcurrentHashMap<String, InFlightEntry<T>>,
        key: String,
        block: suspend () -> T,
    ): T {
        val entry = synchronized(map) {
            val existing = map[key]?.takeIf { !it.job.isCancelled }
            if (existing != null) {
                existing.waiters.incrementAndGet()
                existing
            } else {
                val created = InFlightEntry<T>()
                created.waiters.incrementAndGet()
                created.job = inFlightScope.async(start = CoroutineStart.LAZY) {
                    try {
                        block()
                    } finally {
                        synchronized(map) { map.remove(key, created) }
                    }
                }
                map[key] = created
                created
            }
        }
        entry.job.start()
        return try {
            entry.job.await()
        } catch (e: CancellationException) {
            throw e
        } finally {
            val shouldCancel = synchronized(map) {
                if (entry.waiters.decrementAndGet() <= 0 && !entry.job.isCompleted) {
                    map.remove(key, entry)
                    true
                } else {
                    false
                }
            }
            if (shouldCancel) entry.job.cancel()
        }
    }

    override suspend fun rating(imdbId: String, apiKey: String): ImdbRating? =
        fetchEntry(imdbId, apiKey)?.rating

    /** Note IMDb, Rotten Tomatoes, Metacritic, clasificare vârstă și premii dintr-un singur apel OMDb partajat cu [rating]. */
    suspend fun extras(imdbId: String, apiKey: String): OmdbExtras? =
        fetchEntry(imdbId, apiKey)?.extras

    private suspend fun fetchEntry(imdbId: String, apiKey: String): OmdbEntry? {
        if (apiKey.isBlank() || imdbId.isBlank() || blocked(apiKey)) return null
        cache[imdbId]?.let { (at, value) -> if (now() - at < ttlMillis) return value }

        return coalesce(inFlightRating, "$apiKey|$imdbId") {
            if (blocked(apiKey)) return@coalesce null
            cache[imdbId]?.let { (at, value) -> if (now() - at < ttlMillis) return@coalesce value }

            val url = base.newBuilder()
                .addQueryParameter("i", imdbId)
                .addQueryParameter("apikey", apiKey)
                .build()
            val response = try {
                http.newCall(Request.Builder().url(url).get().build()).readResponse { r ->
                    if (r.code == 401) {
                        block(apiKey)
                        return@readResponse null
                    }
                    if (!r.isSuccessful) return@readResponse null
                    json.decodeFromString(OmdbResponse.serializer(), r.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@coalesce null

            if (response.response != "True") {
                val error = response.error.orEmpty()
                if (error.contains("limit", ignoreCase = true) || error.contains("key", ignoreCase = true)) {
                    block(apiKey)
                    return@coalesce null
                }
                // Doar „nu există” e un răspuns de păstrat; erorile trecătoare („Error getting data.”) se reîncearcă.
                if (!error.contains("not found", ignoreCase = true) && !error.contains("incorrect", ignoreCase = true)) return@coalesce null
            }
            val parsed = OmdbEntry(parse(response), parseExtras(response))
            cache[imdbId] = now() to parsed
            parsed
        }
    }

    /** True după un răspuns OMDb pentru [imdbId] (chiar fără notă); false după o eroare de rețea sau cheie. */
    fun answered(imdbId: String): Boolean = cache.containsKey(imdbId)

    private val seasonCache = ConcurrentHashMap<String, Pair<Long, Map<Int, Double>>>()

    /**
     * Notele IMDb ale episoadelor dintr-un sezon (episod → notă), cu o singură cerere pe sezon.
     * Gol când serialul nu e găsit, cheia lipsește sau limita zilnică e atinsă.
     */
    suspend fun seasonRatings(seriesImdbId: String, season: Int, apiKey: String): Map<Int, Double> {
        if (apiKey.isBlank() || seriesImdbId.isBlank() || blocked(apiKey)) return emptyMap()
        val key = "$seriesImdbId:$season"
        seasonCache[key]?.let { (at, value) -> if (now() - at < ttlMillis) return value }
        return coalesce(inFlightSeason, "$apiKey|$key") {
            if (blocked(apiKey)) return@coalesce emptyMap()
            seasonCache[key]?.let { (at, value) -> if (now() - at < ttlMillis) return@coalesce value }
            val url = base.newBuilder()
                .addQueryParameter("i", seriesImdbId)
                .addQueryParameter("Season", season.toString())
                .addQueryParameter("apikey", apiKey)
                .build()
            val response = try {
                http.newCall(Request.Builder().url(url).get().build()).readResponse { r ->
                    if (r.code == 401) {
                        block(apiKey)
                        return@readResponse null
                    }
                    if (!r.isSuccessful) return@readResponse null
                    json.decodeFromString(OmdbSeasonResponse.serializer(), r.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@coalesce emptyMap()
            if (response.response != "True") {
                val error = response.error.orEmpty()
                if (error.contains("limit", ignoreCase = true) || error.contains("key", ignoreCase = true)) block(apiKey)
                return@coalesce emptyMap()
            }
            val parsed = parseSeason(response)
            seasonCache[key] = now() to parsed
            parsed
        }
    }

    /** Detalii stil IMDb pentru un episod anume (cu `plot=full`), prin id-ul IMDb al episodului sau sezon+număr. */
    suspend fun episodeDetails(
        seriesImdbId: String?,
        episodeImdbId: String?,
        season: Int,
        episode: Int,
        apiKey: String,
    ): OmdbEpisodeExtras? {
        if (apiKey.isBlank() || blocked(apiKey)) return null
        val epId = episodeImdbId?.trim()?.takeIf { it.isNotBlank() }
        val showId = seriesImdbId?.trim()?.takeIf { it.isNotBlank() }
        if (epId == null && showId == null) return null
        val cacheKey = epId ?: "$showId:$season:$episode"
        episodeCache[cacheKey]?.let { (at, value) -> if (now() - at < ttlMillis) return value }
        return coalesce(inFlightEpisode, "$apiKey|$cacheKey") {
            if (blocked(apiKey)) return@coalesce null
            episodeCache[cacheKey]?.let { (at, value) -> if (now() - at < ttlMillis) return@coalesce value }
            val url = base.newBuilder().apply {
                if (epId != null) {
                    addQueryParameter("i", epId)
                } else {
                    addQueryParameter("i", showId)
                    addQueryParameter("Season", season.toString())
                    addQueryParameter("Episode", episode.toString())
                }
                addQueryParameter("plot", "full")
                addQueryParameter("apikey", apiKey)
            }.build()
            val response = try {
                http.newCall(Request.Builder().url(url).get().build()).readResponse { r ->
                    if (r.code == 401) {
                        block(apiKey)
                        return@readResponse null
                    }
                    if (!r.isSuccessful) return@readResponse null
                    json.decodeFromString(OmdbResponse.serializer(), r.body?.string().orEmpty())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@coalesce null
            if (response.response != "True") {
                val error = response.error.orEmpty()
                if (error.contains("limit", ignoreCase = true) || error.contains("key", ignoreCase = true)) {
                    block(apiKey)
                    return@coalesce null
                }
                if (!error.contains("not found", ignoreCase = true) && !error.contains("incorrect", ignoreCase = true)) {
                    return@coalesce null
                }
                episodeCache[cacheKey] = now() to null
                return@coalesce null
            }
            val parsed = parseEpisodeExtras(response)
            episodeCache[cacheKey] = now() to parsed
            parsed
        }
    }

    companion object {
        internal fun parseSeason(response: OmdbSeasonResponse): Map<Int, Double> =
            response.episodes.mapNotNull { e ->
                val n = e.episode?.toIntOrNull() ?: return@mapNotNull null
                val r = e.imdbRating?.toDoubleOrNull() ?: return@mapNotNull null
                n to r
            }.toMap()

        private const val BLOCK_MS = 60 * 60 * 1000L
        const val DEFAULT_BASE_URL = "https://www.omdbapi.com/"
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        internal fun parse(response: OmdbResponse): ImdbRating? {
            if (response.response != "True") return null
            val rating = response.imdbRating?.toDoubleOrNull() ?: return null
            // Unele titluri au notă dar voturile „N/A”: nota contează oricum.
            val votes = response.imdbVotes?.replace(",", "")?.toIntOrNull() ?: 0
            return ImdbRating(
                rating = rating,
                votes = votes,
                rottenTomatoes = parseRottenTomatoes(response),
                metacritic = parseMetacritic(response),
                rated = parseRated(response.rated),
                awards = parseAwards(response.awards),
            )
        }

        internal fun parseExtras(response: OmdbResponse): OmdbExtras? {
            if (response.response != "True") return null
            val rating = response.imdbRating?.toDoubleOrNull()
            val votes = response.imdbVotes?.replace(",", "")?.toIntOrNull() ?: 0
            val rt = parseRottenTomatoes(response)
            val mc = parseMetacritic(response)
            val rated = parseRated(response.rated)
            val awards = parseAwards(response.awards)
            val boxOffice = cleanOmdbText(response.boxOffice)
            if (rating == null && rt == null && mc == null && rated == null && awards == null && boxOffice == null) return null
            return OmdbExtras(
                imdbRating = rating,
                imdbVotes = votes,
                rottenTomatoes = rt,
                metacritic = mc,
                rated = rated,
                awards = awards,
                boxOffice = boxOffice,
            )
        }

        internal fun parseEpisodeExtras(response: OmdbResponse): OmdbEpisodeExtras? {
            if (response.response != "True") return null
            val id = cleanOmdbText(response.imdbID)
            val rating = response.imdbRating?.toDoubleOrNull()
            val votes = response.imdbVotes?.replace(",", "")?.toIntOrNull() ?: 0
            val rated = parseRated(response.rated)
            val plot = cleanOmdbText(response.plot)
            val director = cleanOmdbText(response.director)
            val writer = cleanOmdbText(response.writer)
            val actors = cleanOmdbText(response.actors)
            val released = cleanOmdbText(response.released)
            if (id == null && rating == null && rated == null && plot == null && director == null && writer == null && actors == null) {
                return null
            }
            return OmdbEpisodeExtras(
                imdbId = id,
                imdbRating = rating,
                imdbVotes = votes,
                rated = rated,
                plot = plot,
                director = director,
                writer = writer,
                actors = actors,
                released = released,
            )
        }

        private fun cleanOmdbText(raw: String?): String? =
            raw?.trim()?.takeIf { it.isNotBlank() && !it.equals("N/A", ignoreCase = true) }

        private fun parseRottenTomatoes(response: OmdbResponse): Int? =
            response.ratings
                .firstOrNull { it.source.equals("Rotten Tomatoes", ignoreCase = true) }
                ?.value
                ?.trim()
                ?.removeSuffix("%")
                ?.trim()
                ?.toIntOrNull()
                ?.takeIf { it in 0..100 }

        private fun parseMetacritic(response: OmdbResponse): Int? =
            response.metascore?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
                ?: response.ratings
                    .firstOrNull { it.source.equals("Metacritic", ignoreCase = true) }
                    ?.value
                    ?.substringBefore('/')
                    ?.trim()
                    ?.toIntOrNull()
                    ?.takeIf { it in 0..100 }

        private fun parseRated(raw: String?): String? =
            raw?.trim()?.takeIf {
                it.isNotBlank() &&
                    !it.equals("N/A", ignoreCase = true) &&
                    !it.equals("Not Rated", ignoreCase = true) &&
                    !it.equals("Unrated", ignoreCase = true)
            }

        private fun parseAwards(raw: String?): String? =
            raw?.trim()?.takeIf { it.isNotBlank() && !it.equals("N/A", ignoreCase = true) }
    }
}
