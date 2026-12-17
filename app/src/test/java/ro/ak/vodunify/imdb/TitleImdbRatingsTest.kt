package ro.ak.vodunify.imdb

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.calendar.android.OmdbAnswer
import ro.ak.vodunify.core.calendar.omdb.OmdbExtras
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.db.MediaDao
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.imdb.ImdbTsvRecord
import ro.ak.vodunify.core.imdb.TitleImdbRatings
import ro.ak.vodunify.core.imdb.formatImdbTsvLine
import ro.ak.vodunify.core.imdb.parseImdbTsvLine
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

class TitleImdbRatingsTest {
    @Test
    fun parsesLegacyThreeColumnAndFourColumnLinesWithTtl() {
        val now = 1_000_000_000_000L
        val legacy = parseImdbTsvLine("tt0133093\t8.7\t${now - 1_000L}", now)
        assertEquals(ImdbTsvRecord("tt0133093", 8.7, now - 1_000L, null, hasExtendedSchema = false), legacy)
        assertEquals(false, legacy?.hasExtendedSchema)

        val formatted = formatImdbTsvLine(ImdbTsvRecord("tt0133093", 8.7, now - 500L, "movie:603"))
        assertEquals("tt0133093\t8.7\t${now - 500L}\tmovie:603", formatted)
        val parsed = parseImdbTsvLine(formatted, now)
        assertEquals(
            ImdbTsvRecord("tt0133093", 8.7, now - 500L, "movie:603", hasExtendedSchema = false),
            parsed,
        )
        assertEquals(false, parsed?.hasExtendedSchema)
    }

    @Test
    fun expiresHitsAfterHitTtlAndMissesAfterMissTtl() {
        val now = 1_000_000_000_000L
        val staleMiss = parseImdbTsvLine("tt0000001\t0.0\t${now - TimeUnit.DAYS.toMillis(4)}", now)
        assertNull(staleMiss)

        val freshHit = parseImdbTsvLine("tt0000002\t7.5\t${now - TimeUnit.DAYS.toMillis(10)}", now)
        assertEquals(7.5, freshHit?.rating ?: 0.0, 0.0)

        val staleHit = parseImdbTsvLine("tt0000002\t7.5\t${now - TimeUnit.DAYS.toMillis(22)}", now)
        assertNull(staleHit)
    }

    @Test
    fun parsesAndFormatsEightColumnTsvWithSanitizedExtras() {
        val now = 1_000_000_000_000L
        val record = ImdbTsvRecord(
            imdbId = "tt0133093",
            rating = 8.7,
            fetchedAt = now - 500L,
            tmdbKey = "movie:603",
            rottenTomatoes = 88,
            metacritic = 73,
            rated = "R\t",
            awards = "Won 4 Oscars.\n42 wins\t& 52 nominations",
        )
        val formatted = formatImdbTsvLine(record)
        assertEquals(
            "tt0133093\t8.7\t${now - 500L}\tmovie:603\t88\t73\tR\tWon 4 Oscars. 42 wins & 52 nominations",
            formatted,
        )
        val parsed = parseImdbTsvLine(formatted, now)
        assertEquals(
            record.copy(rated = "R", awards = "Won 4 Oscars. 42 wins & 52 nominations", hasExtendedSchema = true),
            parsed,
        )
        assertEquals(true, parsed?.hasExtendedSchema)
    }

    @Test
    fun parseImdbTsvLineHandlesMalformedLinesZeroOneTwoColumnsAndInvalidDataGracefully() {
        val now = 1_000_000_000_000L

        // 0 columns (empty line or whitespace)
        assertNull(parseImdbTsvLine("", now))
        assertNull(parseImdbTsvLine("   ", now))

        // 1 column
        assertNull(parseImdbTsvLine("tt0133093", now))

        // 2 columns
        assertNull(parseImdbTsvLine("tt0133093\t8.7", now))

        // 3 columns with blank id
        assertNull(parseImdbTsvLine("   \t8.7\t$now", now))

        // 3 columns with invalid rating (non-double)
        assertNull(parseImdbTsvLine("tt0133093\tN/A\t$now", now))
        assertNull(parseImdbTsvLine("tt0133093\tnot_a_number\t$now", now))

        // 3 columns with invalid timestamp
        assertNull(parseImdbTsvLine("tt0133093\t8.7\tnot_a_timestamp", now))

        // 4 columns with whitespace-only tmdbKey
        val fourColBlankKey = parseImdbTsvLine("tt0133093\t8.7\t${now - 100L}\t   ", now)
        assertEquals("tt0133093", fourColBlankKey?.imdbId)
        assertNull(fourColBlankKey?.tmdbKey)
        assertEquals(false, fourColBlankKey?.hasExtendedSchema)

        // 5 columns (partial legacy) -> parts.size < 8, so hasExtendedSchema is false
        val fiveCol = parseImdbTsvLine("tt0133093\t8.7\t${now - 100L}\tmovie:603\t85", now)
        assertEquals(false, fiveCol?.hasExtendedSchema)
        assertEquals(85, fiveCol?.rottenTomatoes)

        // 8 columns with invalid / out-of-range RT and Metacritic (RT must be in 0..100)
        val eightColInvalidScores = parseImdbTsvLine(
            "tt0133093\t8.7\t${now - 100L}\tmovie:603\t-5\t150\tPG-13\tNominated",
            now,
        )
        assertEquals(true, eightColInvalidScores?.hasExtendedSchema)
        assertNull(eightColInvalidScores?.rottenTomatoes)
        assertNull(eightColInvalidScores?.metacritic)
        assertEquals("PG-13", eightColInvalidScores?.rated)
        assertEquals("Nominated", eightColInvalidScores?.awards)

        // 8 columns with empty extras fields
        val eightColEmptyExtras = parseImdbTsvLine(
            "tt0133093\t8.7\t${now - 100L}\tmovie:603\t\t\t\t",
            now,
        )
        assertEquals(true, eightColEmptyExtras?.hasExtendedSchema)
        assertNull(eightColEmptyExtras?.rottenTomatoes)
        assertNull(eightColEmptyExtras?.metacritic)
        assertNull(eightColEmptyExtras?.rated)
        assertNull(eightColEmptyExtras?.awards)

        // Timestamp in future is preserved (not expired)
        val futureRecord = parseImdbTsvLine("tt0133093\t8.7\t${now + 100_000L}", now)
        assertEquals(8.7, futureRecord?.rating ?: 0.0, 0.0)

        // Timestamp far in the past (> 21 days for hit) expires
        val expiredRecord = parseImdbTsvLine("tt0133093\t8.7\t${now - TimeUnit.DAYS.toMillis(25)}", now)
        assertNull(expiredRecord)
    }

    @Test
    fun ratingPersistsExtrasAndSubsequentExtrasCallMakesZeroOmdbCalls() = runBlocking {
        val dir = createTempDirectory("title-imdb-ratings-test").toFile()
        try {
            val calls = AtomicInteger(0)
            val cacheDao = object : TmdbCacheDao {
                override suspend fun get(key: String): TmdbCacheEntity? = null
                override suspend fun put(entry: TmdbCacheEntity) = Unit
                override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = emptyList()
                override suspend fun putAll(entries: List<TmdbCacheEntity>) = Unit
                override suspend fun prune(olderThan: Long) = Unit
                override suspend fun clear() = Unit
            }
            val tmdb = TmdbClient(OkHttpClient(), Json { ignoreUnknownKeys = true }, cacheDao).apply {
                overrideForTest("https://api.themoviedb.org/3/", "test_key")
            }
            val mediaDao = object : MediaDao {
                override suspend fun upsert(items: List<MediaEntity>) = Unit
                override suspend fun get(key: String): MediaEntity? = null
                override suspend fun imdbId(key: String): String? =
                    if (key == "movie:tmdb:603") "tt0133093" else null
                override fun count(): Flow<Int> = flowOf(0)
            }
            val ratings = TitleImdbRatings(
                filesDir = dir,
                legacyPrefsProvider = { null },
                tmdb = tmdb,
                fetchImdbRating = { imdb ->
                    calls.incrementAndGet()
                    if (imdb == "tt0133093") {
                        OmdbAnswer(
                            rating = 8.7,
                            answered = true,
                            rottenTomatoes = 88,
                            metacritic = 73,
                            rated = "R",
                            awards = "Won 4 Oscars",
                        )
                    } else {
                        OmdbAnswer(null, answered = false)
                    }
                },
                mediaDao = mediaDao,
            )

            val rating = ratings.rating(TitleKind.MOVIE, 603L)
            val extras = ratings.extras(TitleKind.MOVIE, 603L)

            assertEquals(8.7, rating ?: 0.0, 0.0)
            assertEquals(
                OmdbExtras(
                    imdbRating = 8.7,
                    imdbVotes = 0,
                    rottenTomatoes = 88,
                    metacritic = 73,
                    rated = "R",
                    awards = "Won 4 Oscars",
                ),
                extras,
            )
            assertEquals(1, calls.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ratingUsesLegacyCacheWithoutCallingOmdb() = runBlocking {
        val dir = createTempDirectory("title-imdb-legacy-rating").toFile()
        try {
            val now = System.currentTimeMillis()
            // Write legacy 4-column record on disk
            File(dir, "omdb_ratings.tsv").writeText("tt0133093\t8.7\t${now - 1000L}\tmovie:603\n")

            val calls = AtomicInteger(0)
            val cacheDao = object : TmdbCacheDao {
                override suspend fun get(key: String): TmdbCacheEntity? = null
                override suspend fun put(entry: TmdbCacheEntity) = Unit
                override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = emptyList()
                override suspend fun putAll(entries: List<TmdbCacheEntity>) = Unit
                override suspend fun prune(olderThan: Long) = Unit
                override suspend fun clear() = Unit
            }
            val tmdb = TmdbClient(OkHttpClient(), Json { ignoreUnknownKeys = true }, cacheDao).apply {
                overrideForTest("https://api.themoviedb.org/3/", "test_key")
            }
            val mediaDao = object : MediaDao {
                override suspend fun upsert(items: List<MediaEntity>) = Unit
                override suspend fun get(key: String): MediaEntity? = null
                override suspend fun imdbId(key: String): String? =
                    if (key == "movie:tmdb:603") "tt0133093" else null
                override fun count(): Flow<Int> = flowOf(0)
            }
            val ratings = TitleImdbRatings(
                filesDir = dir,
                legacyPrefsProvider = { null },
                tmdb = tmdb,
                fetchImdbRating = {
                    calls.incrementAndGet()
                    OmdbAnswer(8.7, answered = true, rottenTomatoes = 88)
                },
                mediaDao = mediaDao,
            )

            val rating = ratings.rating(TitleKind.MOVIE, 603L)
            assertEquals(8.7, rating ?: 0.0, 0.0)
            // rating() uses legacy disk entry without making OMDb calls!
            assertEquals(0, calls.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun extrasUpgradesLegacyRecordToExtendedSchemaWithSingleOmdbCallAndPersistsImmediately() = runBlocking {
        val dir = createTempDirectory("title-imdb-legacy-upgrade").toFile()
        try {
            val now = System.currentTimeMillis()
            // Write legacy 4-column record on disk (hasExtendedSchema == false)
            File(dir, "omdb_ratings.tsv").writeText("tt0133093\t8.7\t${now - 1000L}\tmovie:603\n")

            val calls = AtomicInteger(0)
            val cacheDao = object : TmdbCacheDao {
                override suspend fun get(key: String): TmdbCacheEntity? = null
                override suspend fun put(entry: TmdbCacheEntity) = Unit
                override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = emptyList()
                override suspend fun putAll(entries: List<TmdbCacheEntity>) = Unit
                override suspend fun prune(olderThan: Long) = Unit
                override suspend fun clear() = Unit
            }
            val tmdb = TmdbClient(OkHttpClient(), Json { ignoreUnknownKeys = true }, cacheDao).apply {
                overrideForTest("https://api.themoviedb.org/3/", "test_key")
            }
            val mediaDao = object : MediaDao {
                override suspend fun upsert(items: List<MediaEntity>) = Unit
                override suspend fun get(key: String): MediaEntity? = null
                override suspend fun imdbId(key: String): String? =
                    if (key == "movie:tmdb:603") "tt0133093" else null
                override fun count(): Flow<Int> = flowOf(0)
            }
            val ratings = TitleImdbRatings(
                filesDir = dir,
                legacyPrefsProvider = { null },
                tmdb = tmdb,
                fetchImdbRating = { imdb ->
                    calls.incrementAndGet()
                    if (imdb == "tt0133093") {
                        OmdbAnswer(
                            rating = 8.7,
                            answered = true,
                            rottenTomatoes = 88,
                            metacritic = 73,
                            rated = "R",
                            awards = "Won 4 Oscars",
                        )
                    } else {
                        OmdbAnswer(null, answered = false)
                    }
                },
                mediaDao = mediaDao,
            )

            // extras() detects hasExtendedSchema == false, performs single OMDb call, and upgrades
            val extras = ratings.extras(TitleKind.MOVIE, 603L)
            assertEquals(1, calls.get())
            assertEquals(
                OmdbExtras(
                    imdbRating = 8.7,
                    imdbVotes = 0,
                    rottenTomatoes = 88,
                    metacritic = 73,
                    rated = "R",
                    awards = "Won 4 Oscars",
                ),
                extras,
            )

            // Verify disk persistence has 8 columns and hasExtendedSchema == true
            val tsvContent = File(dir, "omdb_ratings.tsv").readText()
            val parsedRecord = parseImdbTsvLine(tsvContent.trim(), System.currentTimeMillis())
            assertEquals(true, parsedRecord?.hasExtendedSchema)
            assertEquals(88, parsedRecord?.rottenTomatoes)
            assertEquals(73, parsedRecord?.metacritic)
            assertEquals("R", parsedRecord?.rated)
            assertEquals("Won 4 Oscars", parsedRecord?.awards)

            // Subsequent extras() call in memory makes zero additional OMDb calls
            val extrasCached = ratings.extras(TitleKind.MOVIE, 603L)
            assertEquals(extras, extrasCached)
            assertEquals(1, calls.get())

            // A fresh TitleImdbRatings instance reloading from disk does not call OMDb again
            val reloadedRatings = TitleImdbRatings(
                filesDir = dir,
                legacyPrefsProvider = { null },
                tmdb = tmdb,
                fetchImdbRating = {
                    calls.incrementAndGet()
                    OmdbAnswer(null, answered = false)
                },
                mediaDao = mediaDao,
            )
            val extrasFromDisk = reloadedRatings.extras(TitleKind.MOVIE, 603L)
            assertEquals(extras, extrasFromDisk)
            assertEquals(1, calls.get())
        } finally {
            dir.deleteRecursively()
        }
    }
}
