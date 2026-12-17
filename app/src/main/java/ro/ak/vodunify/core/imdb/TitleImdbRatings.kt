package ro.ak.vodunify.core.imdb

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.calendar.android.CalendarRepository
import ro.ak.vodunify.core.calendar.android.OmdbAnswer
import ro.ak.vodunify.core.calendar.omdb.OmdbExtras
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.mediaKey
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.core.tmdb.TmdbExternalIds
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Nota IMDb a unui titlu din TMDb, prin cheia OMDb (Setări → Calendar): id-ul IMDb din TMDb (păstrat 7 zile),
 * nota din OMDb. Notele se păstrează pe dispozitiv câteva zile, ca rândurile de postere să nu consume
 * limita zilnică OMDb (1.000 de cereri pe zi la cheia gratuită) la fiecare pornire a aplicației.
 */
@Singleton
class TitleImdbRatings internal constructor(
    private val filesDir: File,
    private val legacyPrefsProvider: () -> SharedPreferences?,
    private val tmdb: TmdbClient,
    private val fetchImdbRating: suspend (String) -> OmdbAnswer,
    private val mediaDao: MediaDao,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        tmdb: TmdbClient,
        calendar: CalendarRepository,
        mediaDao: MediaDao,
    ) : this(
        filesDir = context.applicationContext.filesDir,
        legacyPrefsProvider = { context.applicationContext.getSharedPreferences("omdb_ratings", Context.MODE_PRIVATE) },
        tmdb = tmdb,
        fetchImdbRating = { imdb -> calendar.imdbRating(imdb) },
        mediaDao = mediaDao,
    )

    private val diskFile = File(filesDir, "omdb_ratings.tsv")
    private val diskTmp = File(filesDir, "omdb_ratings.tsv.tmp")
    private val storeLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val ids = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > MAX_SESSION_CACHE
        },
    )
    /** Notele aflate în sesiunea asta, după titlul TMDb (0 = fără notă), ca posterele să le arate pe loc. */
    private val known = Collections.synchronizedMap(
        object : LinkedHashMap<String, Double>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Double>?) = size > MAX_SESSION_CACHE
        },
    )
    private val knownExtras = Collections.synchronizedMap(
        object : LinkedHashMap<String, ExtrasSlot>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ExtrasSlot>?) = size > MAX_SESSION_CACHE
        },
    )
    private val inFlight = ConcurrentHashMap<String, Deferred<LookupResult?>>()
    private val diskCache = HashMap<String, DiskEntry>()

    @Volatile private var loaded = false
    private var saveJob: Job? = null

    private class ExtrasSlot(val value: OmdbExtras?, val extended: Boolean)

    private data class LookupResult(
        val rating: Double,
        val extras: OmdbExtras?,
        val hasExtendedSchema: Boolean,
    )

    private data class DiskEntry(
        val rating: Double,
        val at: Long,
        val tmdbKey: String? = null,
        val rottenTomatoes: Int? = null,
        val metacritic: Int? = null,
        val rated: String? = null,
        val awards: String? = null,
        val hasExtendedSchema: Boolean = false,
    ) {
        fun hasExtras(): Boolean =
            rottenTomatoes != null || metacritic != null || !rated.isNullOrBlank() || !awards.isNullOrBlank()

        fun toExtras(): OmdbExtras? {
            val imdb = rating.takeIf { it > 0 }
            if (imdb == null && !hasExtras()) return null
            return OmdbExtras(
                imdbRating = imdb,
                rottenTomatoes = rottenTomatoes,
                metacritic = metacritic,
                rated = rated?.takeIf { it.isNotBlank() },
                awards = awards?.takeIf { it.isNotBlank() },
            )
        }
    }

    init {
        ioScope.launch { ensureLoaded() }
    }

    fun peek(kind: TitleKind, id: Long): Double? = known["${kind.path}:$id"]?.takeIf { it > 0 }

    private val gate = Semaphore(4)

    suspend fun rating(kind: TitleKind, id: Long): Double? {
        val key = "${kind.path}:$id"
        known[key]?.let { return it.takeIf { r -> r > 0 } }
        return resolveLookup(kind, id, key, requireExtended = false)?.rating?.takeIf { it > 0 }
    }

    /** Datele extinse OMDb (RT, Metacritic, clasificare vârstă, premii) partajate cu [rating]; upgradează o singură dată intrările legacy. */
    suspend fun extras(kind: TitleKind, id: Long): OmdbExtras? {
        val key = "${kind.path}:$id"
        knownExtras[key]?.takeIf { it.extended }?.let { return it.value }
        return resolveLookup(kind, id, key, requireExtended = true)?.extras
    }

    private suspend fun resolveLookup(
        kind: TitleKind,
        id: Long,
        key: String,
        requireExtended: Boolean,
    ): LookupResult? {
        val flightKey = "$key|$requireExtended"
        val existing = inFlight[flightKey]
        if (existing != null) return existing.await()

        val deferred = CompletableDeferred<LookupResult?>()
        val winner = inFlight.putIfAbsent(flightKey, deferred)
        if (winner != null) return winner.await()

        return try {
            val result = withContext(Dispatchers.IO) {
                lookup(kind, id, key, requireExtended)?.also { res ->
                    known[key] = res.rating
                    if (res.hasExtendedSchema || knownExtras[key]?.extended != true) {
                        knownExtras[key] = ExtrasSlot(res.extras, extended = res.hasExtendedSchema)
                    }
                }
            }
            deferred.complete(result)
            result
        } catch (t: Throwable) {
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(flightKey, deferred)
        }
    }

    /** Nota (0 = OMDb nu are notă) + datele extinse, sau null = nu se știe încă (fără cheie, fără rețea). */
    private suspend fun lookup(
        kind: TitleKind,
        id: Long,
        key: String,
        requireExtended: Boolean,
    ): LookupResult? {
        if (!tmdb.isConfigured) return null
        val imdb = resolveImdbId(kind, id, key) ?: return null
        val entry = cached(imdb, tmdbKey = key)
        if (entry != null) {
            if (!requireExtended || entry.hasExtendedSchema) {
                return LookupResult(entry.rating, entry.toExtras(), entry.hasExtendedSchema)
            }
            val answer = fetchImdbSafe(imdb)
            if (answer == null || !answer.answered) {
                return LookupResult(entry.rating, entry.toExtras(), hasExtendedSchema = false)
            }
            val upgraded = DiskEntry(
                rating = answer.rating ?: entry.rating.takeIf { it > 0 } ?: 0.0,
                at = System.currentTimeMillis(),
                tmdbKey = entry.tmdbKey?.takeIf { it.isNotBlank() } ?: key,
                rottenTomatoes = answer.rottenTomatoes,
                metacritic = answer.metacritic,
                rated = answer.rated?.takeIf { it.isNotBlank() },
                awards = answer.awards?.takeIf { it.isNotBlank() },
                hasExtendedSchema = true,
            )
            putCached(imdb, upgraded, immediate = true)
            return LookupResult(upgraded.rating, upgraded.toExtras(), hasExtendedSchema = true)
        }
        val answer = fetchImdbSafe(imdb) ?: return null
        if (!answer.answered) return null
        val rating = answer.rating ?: 0.0
        val created = DiskEntry(
            rating = rating,
            at = System.currentTimeMillis(),
            tmdbKey = key,
            rottenTomatoes = answer.rottenTomatoes,
            metacritic = answer.metacritic,
            rated = answer.rated?.takeIf { it.isNotBlank() },
            awards = answer.awards?.takeIf { it.isNotBlank() },
            hasExtendedSchema = true,
        )
        putCached(imdb, created, immediate = requireExtended)
        return LookupResult(rating, created.toExtras(), hasExtendedSchema = true)
    }

    private suspend fun fetchImdbSafe(imdb: String): OmdbAnswer? = gate.withPermit {
        try {
            fetchImdbRating(imdb)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun resolveImdbId(kind: TitleKind, id: Long, key: String): String? {
        ids[key]?.let { return it }
        val fromDb = try {
            mediaDao.imdbId(mediaKey(kind, id))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }?.takeIf { it.isNotBlank() }
        if (fromDb != null) {
            ids[key] = fromDb
            return fromDb
        }
        val fromTmdb = gate.withPermit {
            runCatching {
                tmdb.get("${kind.path}/$id/external_ids", emptyMap(), TmdbExternalIds.serializer(), TmdbClient.LONG_TTL).imdbId
            }.getOrNull()
        }?.takeIf { it.isNotBlank() }
        if (fromTmdb != null) {
            ids[key] = fromTmdb
        }
        return fromTmdb
    }

    /** Intrarea păstrată, dacă nu e prea veche. */
    private fun cached(imdb: String, tmdbKey: String): DiskEntry? {
        ensureLoaded()
        val now = System.currentTimeMillis()
        synchronized(storeLock) {
            val e = diskCache[imdb] ?: return null
            val ttl = if (e.rating > 0 || e.hasExtras()) HIT_TTL_MS else MISS_TTL_MS
            if (now - e.at < ttl) {
                if (e.tmdbKey.isNullOrBlank() && tmdbKey.isNotBlank()) {
                    val updated = e.copy(tmdbKey = tmdbKey)
                    diskCache[imdb] = updated
                    scheduleSaveLocked()
                    return updated
                }
                return e
            }
            diskCache.remove(imdb)
            return null
        }
    }

    private fun putCached(imdb: String, entry: DiskEntry, immediate: Boolean = false) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        synchronized(storeLock) {
            diskCache[imdb] = entry
            if (immediate) {
                saveJob?.cancel()
                saveJob = null
                flushLocked(now)
            } else {
                scheduleSaveLocked()
            }
        }
    }

    private fun scheduleSaveLocked() {
        saveJob?.cancel()
        saveJob = ioScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            flushToDisk()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(storeLock) {
            if (loaded) return
            // Setul IMDb descărcat de versiunea anterioară nu mai e folosit.
            runCatching { File(filesDir, "imdb_ratings.bin").delete() }
            val now = System.currentTimeMillis()
            if (diskFile.exists()) {
                runCatching {
                    diskFile.forEachLine { line ->
                        val parsed = parseImdbTsvLine(line, now, HIT_TTL_MS, MISS_TTL_MS) ?: return@forEachLine
                        val entry = DiskEntry(
                            rating = parsed.rating,
                            at = parsed.fetchedAt,
                            tmdbKey = parsed.tmdbKey,
                            rottenTomatoes = parsed.rottenTomatoes,
                            metacritic = parsed.metacritic,
                            rated = parsed.rated,
                            awards = parsed.awards,
                            hasExtendedSchema = parsed.hasExtendedSchema,
                        )
                        diskCache[parsed.imdbId] = entry
                        val key = parsed.tmdbKey
                        if (!key.isNullOrBlank()) {
                            known.putIfAbsent(key, parsed.rating)
                            if (entry.hasExtendedSchema) {
                                knownExtras.putIfAbsent(key, ExtrasSlot(entry.toExtras(), extended = true))
                            }
                            ids.putIfAbsent(key, parsed.imdbId)
                        }
                    }
                }
            } else {
                // Migrare o singură dată din SharedPreferences-ul vechi (omdb_ratings.xml).
                val prefs = legacyPrefsProvider()
                val all = prefs?.all.orEmpty()
                if (prefs != null && all.isNotEmpty()) {
                    all.forEach { (imdb, raw) ->
                        val text = raw as? String ?: return@forEach
                        val r = text.substringBefore('|').toDoubleOrNull() ?: return@forEach
                        val at = text.substringAfter('|').toLongOrNull() ?: return@forEach
                        val ttl = if (r > 0) HIT_TTL_MS else MISS_TTL_MS
                        if (now - at < ttl) diskCache[imdb] = DiskEntry(r, at)
                    }
                    flushLocked(now)
                    prefs.edit().clear().apply()
                }
            }
            loaded = true
        }
    }

    private fun flushToDisk() {
        val now = System.currentTimeMillis()
        synchronized(storeLock) { flushLocked(now) }
    }

    private fun flushLocked(now: Long) {
        val iter = diskCache.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next().value
            val ttl = if (e.rating > 0 || e.hasExtras()) HIT_TTL_MS else MISS_TTL_MS
            if (now - e.at >= ttl) iter.remove()
        }
        runCatching {
            diskTmp.bufferedWriter().use { out ->
                diskCache.forEach { (imdb, e) ->
                    out.append(
                        formatImdbTsvLine(
                            ImdbTsvRecord(
                                imdbId = imdb,
                                rating = e.rating,
                                fetchedAt = e.at,
                                tmdbKey = e.tmdbKey,
                                rottenTomatoes = e.rottenTomatoes,
                                metacritic = e.metacritic,
                                rated = e.rated,
                                awards = e.awards,
                                hasExtendedSchema = e.hasExtendedSchema,
                            ),
                        ),
                    ).append('\n')
                }
            }
            if (!diskTmp.renameTo(diskFile)) diskTmp.copyTo(diskFile, overwrite = true)
            diskTmp.delete()
        }
    }

    private companion object {
        const val MAX_SESSION_CACHE = 1_500
        const val SAVE_DEBOUNCE_MS = 1_500L
        // Notele IMDb se schimbă încet: 3 săptămâni, ca limita zilnică OMDb să ajungă la titlurile noi.
        val HIT_TTL_MS = TimeUnit.DAYS.toMillis(21)
        val MISS_TTL_MS = TimeUnit.DAYS.toMillis(3)
    }
}

internal data class ImdbTsvRecord(
    val imdbId: String,
    val rating: Double,
    val fetchedAt: Long,
    val tmdbKey: String? = null,
    val rottenTomatoes: Int? = null,
    val metacritic: Int? = null,
    val rated: String? = null,
    val awards: String? = null,
    val hasExtendedSchema: Boolean =
        rottenTomatoes != null || metacritic != null || !rated.isNullOrBlank() || !awards.isNullOrBlank(),
)

internal fun parseImdbTsvLine(
    line: String,
    now: Long,
    hitTtlMs: Long = TimeUnit.DAYS.toMillis(21),
    missTtlMs: Long = TimeUnit.DAYS.toMillis(3),
): ImdbTsvRecord? {
    val parts = line.split('\t')
    if (parts.size < 3) return null
    val id = parts[0].takeIf { it.isNotBlank() } ?: return null
    val rating = parts[1].toDoubleOrNull() ?: return null
    val at = parts[2].toLongOrNull() ?: return null
    val tmdbKey = parts.getOrNull(3)?.takeIf { it.isNotBlank() }
    val rottenTomatoes = parts.getOrNull(4)?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
    val metacritic = parts.getOrNull(5)?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
    val rated = parts.getOrNull(6)?.trim()?.takeIf { it.isNotBlank() }
    val awards = parts.getOrNull(7)?.trim()?.takeIf { it.isNotBlank() }
    val hasExtras = rottenTomatoes != null || metacritic != null || rated != null || awards != null
    val hasExtendedSchema = parts.size >= 8
    val ttl = if (rating > 0 || hasExtras) hitTtlMs else missTtlMs
    if (now - at >= ttl) return null
    return ImdbTsvRecord(
        imdbId = id,
        rating = rating,
        fetchedAt = at,
        tmdbKey = tmdbKey,
        rottenTomatoes = rottenTomatoes,
        metacritic = metacritic,
        rated = rated,
        awards = awards,
        hasExtendedSchema = hasExtendedSchema,
    )
}

private fun sanitizeTsvText(raw: String?): String =
    raw?.replace('\t', ' ')?.replace('\r', ' ')?.replace('\n', ' ')?.trim().orEmpty()

internal fun formatImdbTsvLine(record: ImdbTsvRecord): String = buildString {
    append(record.imdbId).append('\t').append(record.rating).append('\t').append(record.fetchedAt)
    val key = record.tmdbKey
    val hasExtras = record.rottenTomatoes != null ||
        record.metacritic != null ||
        !record.rated.isNullOrBlank() ||
        !record.awards.isNullOrBlank()
    if (!record.hasExtendedSchema && !hasExtras) {
        if (!key.isNullOrBlank()) append('\t').append(key)
    } else {
        append('\t').append(key.orEmpty())
        append('\t').append(record.rottenTomatoes?.toString().orEmpty())
        append('\t').append(record.metacritic?.toString().orEmpty())
        append('\t').append(sanitizeTsvText(record.rated))
        append('\t').append(sanitizeTsvText(record.awards))
    }
}
