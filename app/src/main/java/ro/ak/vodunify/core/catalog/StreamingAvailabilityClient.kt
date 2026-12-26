package ro.ak.vodunify.core.catalog

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.Market
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fallback opțional prin **Streaming Availability API** (Movie of the Night / RapidAPI) pentru piețele RO și US.
 * Se apelează doar din pagina de Detalii, când TMDb + `networks` nu găsesc titlul pe serviciile instalate.
 * Rezultatele se salvează 24h în tabela `tmdb_cache` existentă (zero migrări Room).
 */
@Singleton
class StreamingAvailabilityClient @Inject constructor(
    http: OkHttpClient,
    private val cache: TmdbCacheDao,
    private val json: Json,
) {
    private val client = http.newBuilder()
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    @Volatile private var baseUrl: String = BASE_URL
    @Volatile private var rateLimitedUntilMs: Long = 0L
    @Volatile private var authBlockedKey: String? = null
    @Volatile private var authBlockedUntilMs: Long = 0L

    @VisibleForTesting
    internal var nowMs: () -> Long = { System.currentTimeMillis() }

    @VisibleForTesting
    internal fun overrideBaseUrl(url: String) {
        baseUrl = if (url.endsWith("/")) url else "$url/"
    }

    suspend fun fetch(kind: TitleKind, tmdbId: Long, apiKey: String): List<MarketAvailability>? = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext null
        val now = nowMs()
        if (now < rateLimitedUntilMs) return@withContext null
        if (authBlockedKey == key && now < authBlockedUntilMs) return@withContext null

        val cacheKey = "sa:v1:${kind.path}:$tmdbId"
        val cached = runCatching { cache.get(cacheKey) }.getOrNull()
        if (cached != null) {
            if (cached.body == EMPTY_MARKER) {
                if (now - cached.fetchedAt < EMPTY_TTL_MS) return@withContext null
            } else if (now - cached.fetchedAt < CACHE_TTL_MS) {
                return@withContext parse(cached.body)
            }
        }

        val url = "${baseUrl}shows/${kind.path}/$tmdbId"
        val request = Request.Builder()
            .url(url)
            .header("X-RapidAPI-Key", key)
            .header("X-RapidAPI-Host", RAPIDAPI_HOST)
            .header("Accept", "application/json")
            .build()

        try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> {
                        val body = response.body?.string() ?: return@withContext null
                        val parsed = parse(body)
                        runCatching { cache.put(TmdbCacheEntity(cacheKey, body, now)) }
                        parsed
                    }
                    404 -> {
                        runCatching { cache.put(TmdbCacheEntity(cacheKey, EMPTY_MARKER, now)) }
                        null
                    }
                    429 -> {
                        rateLimitedUntilMs = now + RATE_LIMIT_COOLDOWN_MS
                        null
                    }
                    401, 403 -> {
                        authBlockedKey = key
                        authBlockedUntilMs = now + AUTH_COOLDOWN_MS
                        null
                    }
                    else -> null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    internal fun parse(body: String): List<MarketAvailability> {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
        val options = root["streamingOptions"] as? JsonObject ?: return emptyList()
        return Market.entries.mapNotNull { market ->
            val entries = (options[market.code.lowercase()] as? JsonArray) ?: return@mapNotNull null
            val flatrate = mutableListOf<Pair<StreamingService, ProviderInfo>>()
            val free = mutableListOf<Pair<StreamingService, ProviderInfo>>()
            val rent = mutableListOf<Pair<StreamingService, ProviderInfo>>()
            val buy = mutableListOf<Pair<StreamingService, ProviderInfo>>()
            for (el in entries) {
                val obj = el as? JsonObject ?: continue
                val type = obj.text("type")?.lowercase() ?: continue
                if (type == "addon") continue
                val serviceObj = obj["service"] as? JsonObject ?: continue
                val serviceId = serviceObj.text("id")?.lowercase().orEmpty()
                val serviceName = serviceObj.text("name")?.takeIf { it.isNotBlank() } ?: serviceId
                val service = mapService(serviceId, serviceName) ?: continue
                val providerId = service.tmdbProviderIds.firstOrNull() ?: -1
                val directUrl = obj.text("link")?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                val info = ProviderInfo(
                    id = providerId,
                    name = service.displayName,
                    logoUrl = null,
                    directUrl = directUrl,
                )
                val target = when (type) {
                    "subscription", "sub" -> flatrate
                    "free" -> free
                    "rent" -> rent
                    "buy" -> buy
                    else -> continue
                }
                target += service to info
            }
            fun dedupe(list: List<Pair<StreamingService, ProviderInfo>>): List<ProviderInfo> =
                list.groupBy { it.first }.values.map { group ->
                    group.firstOrNull { !it.second.directUrl.isNullOrBlank() }?.second ?: group.first().second
                }
            val f = dedupe(flatrate)
            val fr = dedupe(free)
            val r = dedupe(rent)
            val b = dedupe(buy)
            if (f.isEmpty() && fr.isEmpty() && r.isEmpty() && b.isEmpty()) null
            else MarketAvailability(market = market, link = null, flatrate = f, free = fr, rent = r, buy = b)
        }
    }

    private fun mapService(id: String, name: String): StreamingService? = when (id) {
        "netflix" -> StreamingService.NETFLIX
        "prime" -> StreamingService.PRIME_VIDEO
        "disney" -> StreamingService.DISNEY_PLUS
        "hbo", "max", "hbomax" -> StreamingService.HBO_MAX
        "skyshowtime" -> StreamingService.SKYSHOWTIME
        "apple" -> StreamingService.APPLE_TV
        "peacock" -> StreamingService.PEACOCK
        "tubi" -> StreamingService.TUBI
        "plutotv", "pluto" -> StreamingService.PLUTO
        "plex" -> StreamingService.PLEX
        "curiosity" -> StreamingService.CURIOSITY
        "arte" -> StreamingService.ARTE
        else -> StreamingService.fromProvider(-1, name)
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val BASE_URL = "https://streaming-availability.p.rapidapi.com/"
        const val RAPIDAPI_HOST = "streaming-availability.p.rapidapi.com"
        const val EMPTY_MARKER = "EMPTY"
        val CACHE_TTL_MS = TimeUnit.HOURS.toMillis(24)
        val EMPTY_TTL_MS = TimeUnit.HOURS.toMillis(6)
        val RATE_LIMIT_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(15)
        val AUTH_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(5)
    }
}
