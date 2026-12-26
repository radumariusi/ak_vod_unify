package ro.ak.vodunify.scrobble

import android.content.SharedPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.db.MediaEntity
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.db.TrackingDao
import ro.ak.vodunify.core.db.WatchEventEntity
import ro.ak.vodunify.core.scrobble.ScrobbleEvent
import ro.ak.vodunify.core.scrobble.ScrobbleMatcher
import ro.ak.vodunify.core.scrobble.ScrobbleRepository
import ro.ak.vodunify.core.scrobble.ServiceTitleResolver
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ScrobbleRepositoryTest {

    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private class FakePreferences : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String> ?: defValues)
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Number)?.toInt() ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Number)?.toLong() ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Number)?.toFloat() ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(map)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private class FakeEditor(private val target: ConcurrentHashMap<String, Any>) : SharedPreferences.Editor {
            private val changes = HashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                if (key != null) changes[key] = values
                return this
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }
            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) changes[key] = null
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) target.clear()
                for ((k, v) in changes) {
                    if (v == null) target.remove(k) else target[k] = v
                }
            }
        }
    }

    private fun createFakeTrackingDao(): TrackingDao {
        return java.lang.reflect.Proxy.newProxyInstance(
            TrackingDao::class.java.classLoader,
            arrayOf(TrackingDao::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                List::class.java -> emptyList<Any>()
                Set::class.java -> emptySet<Any>()
                Map::class.java -> emptyMap<Any, Any>()
                Flow::class.java -> flowOf(emptyList<Any>())
                else -> null
            }
        } as TrackingDao
    }

    private class FakeCacheDao : TmdbCacheDao {
        override suspend fun get(key: String): TmdbCacheEntity? = null
        override suspend fun put(entry: TmdbCacheEntity) = Unit
        override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = emptyList()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) = Unit
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = Unit
    }

    private fun createRepository(
        prefs: SharedPreferences,
        nowMs: () -> Long = { System.currentTimeMillis() },
    ): ScrobbleRepository {
        val http = OkHttpClient()
        val client = TmdbClient(http, json, FakeCacheDao()).apply {
            overrideForTest("http://localhost:1234/", "test_key")
        }
        val matcher = ScrobbleMatcher(client, http, json)
        return ScrobbleRepository(
            prefs = prefs,
            matcher = matcher,
            trackingDao = createFakeTrackingDao(),
            serviceTitles = ServiceTitleResolver(http),
            json = json,
            nowMs = nowMs,
        )
    }

    @Test
    fun stripCorrectionLogSuffixesAndCorrectionKeyStripBracketedSuffixes() {
        val repo = createRepository(FakePreferences())

        // Bracketed suffixes are removed and trimmed
        assertEquals("The Matrix", repo.stripCorrectionLogSuffixes("The Matrix [minut estimat]"))
        assertEquals("Lord of the Rings", repo.stripCorrectionLogSuffixes("Lord of the Rings [Prime: 12345]"))
        assertEquals("Breaking Bad", repo.stripCorrectionLogSuffixes("Breaking Bad [minut estimat] [Netflix: 777]"))
        assertEquals("Inception", repo.stripCorrectionLogSuffixes("Inception"))

        // correctionKey generates normalized key with pkg and clean title
        assertEquals("com.netflix|the matrix", repo.correctionKey("com.netflix", "The Matrix [minut estimat]"))
        assertEquals("com.amazon|lord of the rings", repo.correctionKey("com.amazon", "Lord of the Rings [Prime: 12345]"))
    }

    @Test
    fun retryUnresolvedHonorsThirtyMinuteThrottleWhenForceIsFalseAndBypassesWhenForceIsTrue() = runTest {
        val prefs = FakePreferences()
        var currentClock = 1_000_000_000_000L
        val repo = createRepository(prefs, nowMs = { currentClock })

        // Initial last retry was 10 minutes ago
        prefs.edit().putLong("unresolved_last_retry", currentClock - TimeUnit.MINUTES.toMillis(10)).apply()

        // 1. With force = false and only 10 minutes elapsed, retry is throttled
        repo.retryUnresolved(force = false)
        assertEquals(currentClock - TimeUnit.MINUTES.toMillis(10), prefs.getLong("unresolved_last_retry", 0L))

        // 2. With force = true, throttle is bypassed and retry updates last_retry timestamp
        repo.retryUnresolved(force = true)
        assertEquals(currentClock, prefs.getLong("unresolved_last_retry", 0L))

        // 3. Advance time by 31 minutes: force = false now proceeds
        currentClock += TimeUnit.MINUTES.toMillis(31)
        repo.retryUnresolved(force = false)
        assertEquals(currentClock, prefs.getLong("unresolved_last_retry", 0L))
    }

    @Test
    fun pruneExpiredWatchedKeysRemovesKeysOlderThanFourteenDays() = runTest {
        val prefs = FakePreferences()
        val now = 1_000_000_000_000L
        val fifteenDaysAgo = now - TimeUnit.DAYS.toMillis(15)
        val fiveDaysAgo = now - TimeUnit.DAYS.toMillis(5)

        prefs.edit()
            .putLong("watched_movie:100", fifteenDaysAgo)
            .putString("watched_movie:100_package", "com.netflix.ninja")
            .putLong("watched_tv:200", fiveDaysAgo)
            .putString("watched_tv:200_package", "com.amazon.amazonvideo")
            .putInt("watched_pct", 85)
            .putLong("other_timestamp", fifteenDaysAgo)
            .apply()

        val repo = createRepository(prefs, nowMs = { now })
        // Calling retryUnresolved triggers pruneExpiredWatchedKeys
        repo.retryUnresolved(force = true)

        // Expired watched key (>14 days) and its companion package key were removed
        assertFalse(prefs.contains("watched_movie:100"))
        assertFalse(prefs.contains("watched_movie:100_package"))

        // Fresh watched key (<=14 days) and companion package key are preserved
        assertTrue(prefs.contains("watched_tv:200"))
        assertTrue(prefs.contains("watched_tv:200_package"))

        // Special keys and non-watched keys are preserved
        assertTrue(prefs.contains("watched_pct"))
        assertTrue(prefs.contains("other_timestamp"))
    }

    @Test
    fun readUnresolvedRemovesEntriesOlderThanThirtyDays() = runTest {
        val prefs = FakePreferences()
        val now = 1_000_000_000_000L
        val thirtyFiveDaysAgo = now - TimeUnit.DAYS.toMillis(35)
        val tenDaysAgo = now - TimeUnit.DAYS.toMillis(10)

        val expiredEvent = ScrobbleEvent(
            id = "e_expired",
            pkg = "com.netflix.ninja",
            app = "Netflix",
            reason = "tick",
            state = "playing",
            positionMs = 15 * 60_000L,
            durationMs = 90 * 60_000L,
            at = thirtyFiveDaysAgo,
            playId = "p1",
            estimated = false,
            fields = mapOf("title" to "Old Movie"),
        )
        val freshEvent = ScrobbleEvent(
            id = "e_fresh",
            pkg = "com.netflix.ninja",
            app = "Netflix",
            reason = "tick",
            state = "playing",
            positionMs = 15 * 60_000L,
            durationMs = 90 * 60_000L,
            at = tenDaysAgo,
            playId = "p2",
            estimated = false,
            fields = mapOf("title" to "Fresh Movie"),
        )

        prefs.edit()
            .putString("unresolved", json.encodeToString(listOf(expiredEvent, freshEvent)))
            .putLong("unresolved_last_retry", now - TimeUnit.MINUTES.toMillis(5))
            .apply()

        val repo = createRepository(prefs, nowMs = { now })
        repo.retryUnresolved(force = false)

        // Expired event was discarded; only fresh event remains in unresolved count and prefs
        assertEquals(1, repo.unresolved.value)
        val saved = json.decodeFromString<List<ScrobbleEvent>>(prefs.getString("unresolved", "[]")!!)
        assertEquals(1, saved.size)
        assertEquals("e_fresh", saved.single().id)
    }

    @Test
    fun stripCorrectionLogSuffixesAndCorrectionKeyBoundaryCases() {
        val repo = createRepository(FakePreferences())

        // Empty and blank strings
        assertEquals("", repo.stripCorrectionLogSuffixes(""))
        assertEquals("", repo.stripCorrectionLogSuffixes("   "))

        // Only bracketed suffix results in empty string
        assertEquals("", repo.stripCorrectionLogSuffixes("[minut estimat]"))
        assertEquals("", repo.stripCorrectionLogSuffixes("[Prime: 12345]"))

        // Suffix in the middle or multiple suffixes at the end
        assertEquals("Show Title", repo.stripCorrectionLogSuffixes("Show Title [tag1] [tag2]"))
        assertEquals("com.netflix|show title", repo.correctionKey("com.netflix", "Show [tag1] Title [tag2]"))

        // Unclosed bracket remains unchanged (not matched by regex)
        assertEquals("Movie [unclosed", repo.stripCorrectionLogSuffixes("Movie [unclosed"))

        // correctionKey uses package and normalizes cleaned title
        assertEquals("com.netflix|movie", repo.correctionKey("com.netflix", "  Movie [minut estimat]  "))
        assertEquals("com.netflix.ninja|the matrix", repo.correctionKey("com.netflix.ninja", "The Matrix [minut estimat] [Prime: 123]"))
    }

    @Test
    fun expirationTimestampsInFutureArePreserved() = runTest {
        val prefs = FakePreferences()
        val now = 1_000_000_000_000L
        val futureTime = now + TimeUnit.DAYS.toMillis(10)

        // Watched key in the future
        prefs.edit()
            .putLong("watched_movie:future", futureTime)
            .putString("watched_movie:future_package", "com.netflix.ninja")
            .apply()

        // Unresolved event in the future
        val futureEvent = ScrobbleEvent(
            id = "e_future",
            pkg = "com.netflix.ninja",
            app = "Netflix",
            reason = "tick",
            state = "playing",
            positionMs = 15 * 60_000L,
            durationMs = 90 * 60_000L,
            at = futureTime,
            playId = "p_future",
            estimated = false,
            fields = mapOf("title" to "Future Movie"),
        )
        prefs.edit()
            .putString("unresolved", json.encodeToString(listOf(futureEvent)))
            .putLong("unresolved_last_retry", now - TimeUnit.MINUTES.toMillis(5))
            .apply()

        val repo = createRepository(prefs, nowMs = { now })
        repo.retryUnresolved(force = false)

        // Future watched key is NOT pruned
        assertTrue(prefs.contains("watched_movie:future"))
        assertTrue(prefs.contains("watched_movie:future_package"))

        // Future unresolved event is NOT discarded
        assertEquals(1, repo.unresolved.value)
    }

    @Test
    fun concurrentCorrectionAndKeyAccessStressTest() {
        val prefs = FakePreferences()
        val repo = createRepository(prefs)

        val threads = (1..16).map { threadIdx ->
            Thread {
                repeat(500) { i ->
                    val rawTitle = "Title $i [minut estimat] [Prime: $threadIdx]"
                    val stripped = repo.stripCorrectionLogSuffixes(rawTitle)
                    assertEquals("Title $i", stripped)
                    val key = repo.correctionKey("com.pkg.$threadIdx", rawTitle)
                    assertEquals("com.pkg.$threadIdx|title $i", key)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(5000) }
        threads.forEach { assertFalse("Thread should have finished", it.isAlive) }
    }

    @Test
    fun skyShowtimeEpisodeWithoutDateDoesNotFallbackToUnrelatedMovie() = runTest {
        val server = okhttp3.mockwebserver.MockWebServer().apply { start() }
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): okhttp3.mockwebserver.MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.contains("/search/movie") -> okhttp3.mockwebserver.MockResponse().setBody(
                            """{"page":1,"total_pages":1,"results":[{"id":555,"title":"The Comedian","original_title":"The Comedian","release_date":"1957-02-14","adult":false}]}""",
                        )
                        path.endsWith("/movie/555") || path.startsWith("/movie/555?") -> okhttp3.mockwebserver.MockResponse().setBody(
                            """{"id":555,"title":"The Comedian","runtime":55}""",
                        )
                        path.endsWith("/movie/555/watch/providers") -> okhttp3.mockwebserver.MockResponse().setBody(
                            """{"id":555,"results":{}}""",
                        )
                        else -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                    }
                }
            }
            val prefs = FakePreferences()
            val http = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val host = chain.request().url.host
                    if (host.contains("wikidata.org") || host.contains("media-imdb.com")) {
                        throw java.io.IOException("skip external")
                    }
                    chain.proceed(chain.request())
                }
                .build()
            val client = TmdbClient(http, json, FakeCacheDao()).apply {
                overrideForTest(server.url("/").toString(), "test_key")
            }
            val repo = ScrobbleRepository(
                prefs = prefs,
                matcher = ScrobbleMatcher(client, http, json),
                trackingDao = createFakeTrackingDao(),
                serviceTitles = ServiceTitleResolver(http),
                json = json,
            )
            val event = ScrobbleEvent(
                id = "sky_1",
                pkg = "com.skyshowtime.skyshowtime.google",
                app = "SkyShowtime",
                reason = "tick",
                state = "playing",
                positionMs = 10 * 60_000L,
                durationMs = 55 * 60_000L,
                at = System.currentTimeMillis(),
                playId = "p_sky",
                estimated = false,
                fields = mapOf("title" to "The Comedian"),
            )
            val res = repo.handle(event)
            assertEquals(ro.ak.vodunify.core.scrobble.ScrobbleResult.UNMATCHED, res)
        } finally {
            server.shutdown()
        }
    }
}
