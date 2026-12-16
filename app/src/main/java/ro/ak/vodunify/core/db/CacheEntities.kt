package ro.ak.vodunify.core.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert

/**
 * Cache brut pentru răspunsurile TMDb (păstrat în `cacheDir/tmdb_cache.db`, separat de `vod.db`).
 * Cheia include calea, limba și piața (regiunea), deci același titlu are intrări separate pe RO/US și pe limbă.
 */
data class TmdbCacheEntity(
    val key: String,
    val body: String,
    val fetchedAt: Long,
)

/** Disponibilitate (TMDb Watch Providers / JustWatch) pe titlu și piață. */
@Entity(tableName = "availability", primaryKeys = ["mediaKey", "market"])
data class AvailabilityEntity(
    val mediaKey: String, // ex. "movie:tmdb:603"
    val market: String, // "RO" / "US"
    val link: String?,
    /** Furnizori pe abonament, separați prin „|” (ex. "8:Netflix|337:Disney Plus"). */
    val flatrate: String,
    val free: String,
    val rent: String,
    val buy: String,
    val updatedAt: Long,
)

interface TmdbCacheDao {
    suspend fun get(key: String): TmdbCacheEntity?

    suspend fun put(entry: TmdbCacheEntity)

    suspend fun window(first: String, last: String): List<TmdbCacheEntity>

    suspend fun putAll(entries: List<TmdbCacheEntity>)

    suspend fun prune(olderThan: Long)

    suspend fun deleteStalePrefix(prefix: String, keepPrefix: String) = Unit

    suspend fun deleteStalePrefixes(prefix: String, keepPrefixes: Collection<String>) {
        keepPrefixes.firstOrNull()?.let { deleteStalePrefix(prefix, it) }
    }

    suspend fun clear()
}

@Dao
interface AvailabilityDao {
    @Upsert
    suspend fun upsert(items: List<AvailabilityEntity>)

    @Query("SELECT * FROM availability WHERE mediaKey = :mediaKey")
    suspend fun forMedia(mediaKey: String): List<AvailabilityEntity>

    @Query("SELECT * FROM availability ORDER BY updatedAt DESC LIMIT :limit")
    suspend fun recent(limit: Int = 400): List<AvailabilityEntity>
}
