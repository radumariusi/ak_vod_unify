package ro.ak.vodunify.core.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Cache-ul brut TMDb și Calendar, stocat în `cacheDir/tmdb_cache.db` (separat de `vod.db`), cu plafon
 * de dimensiune, curățare după vechime și `auto_vacuum = INCREMENTAL` ca spațiul eliberat să se întoarcă
 * la sistem și să fie contabilizat la Cache, nu la Datele Utilizatorului.
 */
class DiskTmdbCacheDao(
    context: Context,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : SQLiteOpenHelper(
    context.applicationContext,
    File(context.applicationContext.cacheDir, DB_NAME).path,
    null,
    DB_VERSION,
), TmdbCacheDao {

    private val dbFile = File(context.applicationContext.cacheDir, DB_NAME)
    private val walFile = File(dbFile.path + "-wal")

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            runCatching { setIdleConnectionTimeout(15_000L) }
        }
        runCatching { db.execPragma("PRAGMA auto_vacuum = INCREMENTAL") }
        runCatching { db.enableWriteAheadLogging() }
        runCatching { db.execPragma("PRAGMA cache_size = -2048") }
        runCatching { db.execPragma("PRAGMA wal_autocheckpoint = 200") }
        runCatching { db.execPragma("PRAGMA journal_size_limit = 2097152") }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS tmdb_cache (`key` TEXT PRIMARY KEY NOT NULL, body TEXT NOT NULL, fetchedAt INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tmdb_cache_fetched ON tmdb_cache(fetchedAt)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS tmdb_cache")
        onCreate(db)
    }

    override suspend fun get(key: String): TmdbCacheEntity? = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery(
            "SELECT `key`, body, fetchedAt FROM tmdb_cache WHERE `key` = ?",
            arrayOf(key),
        ).use { c ->
            if (c.moveToFirst()) TmdbCacheEntity(c.getString(0), c.getString(1), c.getLong(2)) else null
        }
    }

    override suspend fun put(entry: TmdbCacheEntity) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.insertWithOnConflict("tmdb_cache", null, entry.toValues(), SQLiteDatabase.CONFLICT_REPLACE)
        Unit
    }

    override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = withContext(Dispatchers.IO) {
        val out = mutableListOf<TmdbCacheEntity>()
        readableDatabase.rawQuery(
            "SELECT `key`, body, fetchedAt FROM tmdb_cache WHERE `key` BETWEEN ? AND ? ORDER BY `key`",
            arrayOf(first, last),
        ).use { c ->
            while (c.moveToNext()) out += TmdbCacheEntity(c.getString(0), c.getString(1), c.getLong(2))
        }
        out
    }

    override suspend fun putAll(entries: List<TmdbCacheEntity>) {
        if (entries.isEmpty()) return
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                for (entry in entries) {
                    db.insertWithOnConflict("tmdb_cache", null, entry.toValues(), SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    override suspend fun prune(olderThan: Long) = withContext(Dispatchers.IO) {
        val db = writableDatabase
        val autoVacuumMode = runCatching {
            db.rawQuery("PRAGMA auto_vacuum", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 2 }
        }.getOrDefault(2)
        if (autoVacuumMode != 2) {
            runCatching {
                db.execPragma("PRAGMA auto_vacuum = INCREMENTAL")
                db.execSQL("VACUUM")
            }
        }
        val calendarOlderThan = (olderThan - CALENDAR_EXTRA_RETENTION_MS).coerceAtLeast(0L)
        var deleted = db.delete(
            "tmdb_cache",
            "(fetchedAt < ? AND `key` NOT LIKE ?) OR (fetchedAt < ? AND `key` LIKE ?)",
            arrayOf(olderThan.toString(), CALENDAR_LIKE, calendarOlderThan.toString(), CALENDAR_LIKE),
        )
        deleted += evictOverBudget(db, protectCalendar = true)
        if (stats(db).let { (c, b) -> c > maxEntries || b > maxBytes }) {
            deleted += evictOverBudget(db, protectCalendar = false)
        }
        if (deleted > 0) {
            runCatching { db.execPragma("PRAGMA incremental_vacuum(1000)") }
            runCatching { db.execPragma("PRAGMA wal_checkpoint(TRUNCATE)") }
        }
    }

    private fun evictOverBudget(db: SQLiteDatabase, protectCalendar: Boolean): Int {
        var totalDeleted = 0
        repeat(4) {
            val (count, bytes) = stats(db)
            if (count <= maxEntries && bytes <= maxBytes) return totalDeleted
            val excessRows = (count - maxEntries).coerceAtLeast(0)
            // Dacă depășim bugetul de octeți, ștergem întâi răspunsurile de catalog, păstrând lunile de Calendar.
            val batchDelete = maxOf(excessRows, if (bytes > maxBytes) maxOf(50, count / 4) else 0)
            if (batchDelete <= 0) return totalDeleted
            if (protectCalendar) {
                db.execSQL(
                    "DELETE FROM tmdb_cache WHERE `key` IN (SELECT `key` FROM tmdb_cache WHERE `key` NOT LIKE ? ORDER BY fetchedAt ASC LIMIT ?)",
                    arrayOf(CALENDAR_LIKE, batchDelete),
                )
            } else {
                db.execSQL(
                    "DELETE FROM tmdb_cache WHERE `key` IN (SELECT `key` FROM tmdb_cache ORDER BY fetchedAt ASC LIMIT ?)",
                    arrayOf(batchDelete),
                )
            }
            totalDeleted += batchDelete
            runCatching { db.execPragma("PRAGMA incremental_vacuum(1000)") }
            runCatching { db.execPragma("PRAGMA wal_checkpoint(TRUNCATE)") }
        }
        return totalDeleted
    }

    override suspend fun deleteStalePrefix(prefix: String, keepPrefix: String) =
        deleteStalePrefixes(prefix, listOf(keepPrefix))

    override suspend fun deleteStalePrefixes(prefix: String, keepPrefixes: Collection<String>) = withContext(Dispatchers.IO) {
        val keep = keepPrefixes.filter { it.isNotEmpty() }.distinct()
        if (prefix.isEmpty() || keep.isEmpty()) return@withContext
        val notLike = keep.joinToString(" AND ") { "SUBSTR(`key`, 1, ?) != ?" }
        val args = buildList<Any> {
            add(prefix.length)
            add(prefix)
            keep.forEach {
                add(it.length)
                add(it)
            }
        }.toTypedArray()
        writableDatabase.execSQL(
            "DELETE FROM tmdb_cache WHERE SUBSTR(`key`, 1, ?) = ? AND $notLike",
            args,
        )
    }

    override suspend fun clear() = withContext(Dispatchers.IO) {
        val db = writableDatabase
        db.delete("tmdb_cache", null, null)
        runCatching { db.execPragma("PRAGMA wal_checkpoint(TRUNCATE)") }
        runCatching { db.execSQL("VACUUM") }
        Unit
    }

    private fun SQLiteDatabase.execPragma(sql: String) {
        rawQuery(sql, null).use { it.moveToFirst() }
    }

    private fun stats(db: SQLiteDatabase): Pair<Int, Long> {
        val count = db.rawQuery("SELECT COUNT(*) FROM tmdb_cache", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        val bytes = (if (dbFile.exists()) dbFile.length() else 0L) + (if (walFile.exists()) walFile.length() else 0L)
        return count to bytes
    }

    private fun TmdbCacheEntity.toValues() = ContentValues(3).apply {
        put("key", key)
        put("body", body)
        put("fetchedAt", fetchedAt)
    }

    companion object {
        private const val DB_NAME = "tmdb_cache.db"
        private const val DB_VERSION = 1
        private const val DEFAULT_MAX_BYTES = 16L * 1024L * 1024L
        private const val DEFAULT_MAX_ENTRIES = 3_000
        private const val CALENDAR_LIKE = "calendar:v1:%"
        private val CALENDAR_EXTRA_RETENTION_MS = TimeUnit.DAYS.toMillis(16)
    }
}
