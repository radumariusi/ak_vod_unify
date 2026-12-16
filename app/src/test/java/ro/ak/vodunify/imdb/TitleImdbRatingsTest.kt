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
        assertEquals(ImdbTsvRecord("tt0133093", 8.7, now - 1_000L, null), legacy)

        val formatted = formatImdbTsvLine(ImdbTsvRecord("tt0133093", 8.7, now - 500L, "movie:603"))
        assertEquals("tt0133093\t8.7\t${now - 500L}\tmovie:603", formatted)
        assertEquals(
            ImdbTsvRecord("tt0133093", 8.7, now - 500L, "movie:603"),
            parseImdbTsvLine(formatted, now),
        )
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
            record.copy(rated = "R", awards = "Won 4 Oscars. 42 wins & 52 nominations"),
            parsed,
        )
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
}
