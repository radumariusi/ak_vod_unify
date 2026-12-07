package ro.ak.vodunify.core.scrobble

import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import ro.ak.vodunify.core.connector.ConnectorAccount
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.ResumePoint
import ro.ak.vodunify.core.connector.WatchEvent
import ro.ak.vodunify.core.diagnostics.AppDiagLog
import ro.ak.vodunify.core.trakt.TraktAuthRequiredException
import ro.ak.vodunify.core.trakt.TraktConnector
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reguli pure de filtrare pentru vizionările aduse din Trakt (DebridStream v4).
 *
 * Scopul e să aducem exclusiv vizionările noi de după conectarea contului (plus o marjă mică
 * de 15 minute ca să prindem ce tocmai s-a pus pe pauză înainte de conectare), fără să inundăm
 * AK VOD Unify cu istoricul vechi din Trakt și fără să re-importăm aceleași pauze.
 */
object DebridStreamTraktRules {
    /** Ignorăm deschiderile accidentale sub 0.5%. */
    const val MIN_PROGRESS = 0.005f

    /** La prima conectare luăm doar ultimele 15 minute + tot ce apare de acum înainte. */
    const val INITIAL_LOOKBACK_MS = 15L * 60_000L

    const val MAX_TRACKED_PLAYBACK = 200
    const val MAX_SEEN_HISTORY_IDS = 120

    fun selectNewHistory(
        events: List<WatchEvent>,
        baselineMs: Long,
        cursorMs: Long,
        seenRemoteIds: Set<Long>,
    ): List<WatchEvent> {
        val floorMs = maxOf(baselineMs, cursorMs)
        return events
            .asSequence()
            .filter { it.media.type != MediaType.SHOW }
            .filter { e ->
                val at = e.watchedAt.toEpochMilli()
                if (at < baselineMs) return@filter false
                val id = e.remoteId
                if (id != null) id !in seenRemoteIds && at >= floorMs else at > floorMs
            }
            .sortedBy { it.watchedAt.toEpochMilli() }
            .toList()
    }

    fun selectNewPlayback(
        points: List<ResumePoint>,
        baselineMs: Long,
        lastImportedAt: Map<String, Long>,
    ): List<ResumePoint> {
        val newestByItem = LinkedHashMap<String, ResumePoint>()
        for (p in points) {
            if (p.media.type == MediaType.SHOW) continue
            val progress = p.progress ?: continue
            if (!progress.isFinite() || progress < MIN_PROGRESS) continue
            val at = p.updatedAt.toEpochMilli()
            if (at < baselineMs) continue
            val prevImported = lastImportedAt[p.media.itemKey] ?: 0L
            if (at <= prevImported) continue
            val existing = newestByItem[p.media.itemKey]
            if (existing == null || at > existing.updatedAt.toEpochMilli()) {
                newestByItem[p.media.itemKey] = p
            }
        }
        return newestByItem.values.sortedBy { it.updatedAt.toEpochMilli() }
    }

    fun prunePlaybackMap(map: Map<String, Long>, maxSize: Int = MAX_TRACKED_PLAYBACK): Map<String, Long> {
        if (map.size <= maxSize) return map
        return map.entries
            .sortedByDescending { it.value }
            .take(maxSize)
            .associate { it.key to it.value }
    }

    fun pruneHistoryIds(ids: Collection<Long>, maxSize: Int = MAX_SEEN_HISTORY_IDS): List<Long> =
        ids.distinct().takeLast(maxSize)
}

/**
 * Aduce automat în AK VOD Unify (local) pauzele și vizionările terminate din DebridStream v4
 * prin contul Trakt al utilizatorului, fără a activa modul global de trackere externe.
 */
@Singleton
class DebridStreamTraktSync @Inject constructor(
    @ApplicationContext private val context: Context,
    private val trakt: TraktConnector,
    private val repository: ScrobbleRepository,
    private val json: Json,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val syncMutex = Mutex()
    private val idsSerializer = ListSerializer(Long.serializer())
    private val playbackSerializer = MapSerializer(String.serializer(), Long.serializer())

    @Volatile private var lastAttemptElapsedMs = 0L

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _status = MutableStateFlow(prefs.getString(KEY_STATUS, null))
    val status: StateFlow<String?> = _status.asStateFlow()

    val connector: TraktConnector get() = trakt
    val isConfigured: Boolean get() = trakt.isConfigured
    val account: Flow<ConnectorAccount?> = trakt.account

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        _enabled.value = value
    }

    /**
     * Apelat imediat după conectarea contului Trakt din Setări → AK Scrobbler:
     * fixează pragul de start la „acum − 15 min”, ca să nu aducă niciodată istoricul vechi.
     */
    fun onAccountConnected() {
        val baseline = (System.currentTimeMillis() - DebridStreamTraktRules.INITIAL_LOOKBACK_MS).coerceAtLeast(1L)
        prefs.edit()
            .putBoolean(KEY_ENABLED, true)
            .putLong(KEY_BASELINE_MS, baseline)
            .putLong(KEY_HISTORY_CURSOR_MS, baseline)
            .remove(KEY_SEEN_HISTORY_IDS)
            .remove(KEY_PLAYBACK_AT)
            .apply()
        _enabled.value = true
        lastAttemptElapsedMs = 0L
        updateStatus("Cont conectat — aduc doar vizionările noi din DebridStream.")
    }

    suspend fun signOut() = syncMutex.withLock {
        runCatching { trakt.signOut() }
        prefs.edit()
            .remove(KEY_BASELINE_MS)
            .remove(KEY_HISTORY_CURSOR_MS)
            .remove(KEY_SEEN_HISTORY_IDS)
            .remove(KEY_PLAYBACK_AT)
            .remove(KEY_STATUS)
            .apply()
        lastAttemptElapsedMs = 0L
        _status.value = null
    }

    /**
     * Verifică Trakt (`/sync/history` și `/sync/playback`) și importă local vizionările noi.
     * Returnează numărul de elemente noi importate în Unify.
     */
    suspend fun sync(force: Boolean = false): Int = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!repository.enabled.value || !_enabled.value) return@withContext 0
            if (!trakt.isConfigured || !trakt.isAuthenticated()) return@withContext 0

            val elapsed = SystemClock.elapsedRealtime()
            if (!force && lastAttemptElapsedMs > 0L && elapsed - lastAttemptElapsedMs < COOLDOWN_MS) {
                return@withContext 0
            }
            lastAttemptElapsedMs = elapsed

            val now = System.currentTimeMillis()
            val baselineMs = ensureBaseline(now)
            var cursorMs = prefs.getLong(KEY_HISTORY_CURSOR_MS, baselineMs).coerceAtLeast(baselineMs)
            val seenIds = readSeenHistoryIds().toMutableList()
            val playbackMap = readPlaybackMap().toMutableMap()
            val pkg = resolveDebridStreamPackage()

            var historyImported = 0
            var playbackImported = 0

            try {
                // 1. Vizionări terminate (/sync/history) — le importăm primele, ca să închidă eventuale pauze vechi.
                val rawHistory = trakt.readHistory(since = Instant.ofEpochMilli(cursorMs))
                val newHistory = DebridStreamTraktRules.selectNewHistory(
                    events = rawHistory,
                    baselineMs = baselineMs,
                    cursorMs = cursorMs,
                    seenRemoteIds = seenIds.toSet(),
                )
                for (event in newHistory) {
                    val atMs = event.watchedAt.toEpochMilli()
                    val result = repository.importTraktWatched(event.media, atMs, pkg, DEBRIDSTREAM_LABEL)
                    if (result == ScrobbleResult.WATCHED) {
                        historyImported++
                    }
                    if (atMs > cursorMs) cursorMs = atMs
                    event.remoteId?.let { seenIds.add(it) }
                }
                if (newHistory.isNotEmpty()) {
                    writeHistoryState(cursorMs, seenIds)
                }

                // 2. Pauze / vizionări în curs (/sync/playback).
                val rawPlayback = trakt.readResume()
                val newPlayback = DebridStreamTraktRules.selectNewPlayback(
                    points = rawPlayback,
                    baselineMs = baselineMs,
                    lastImportedAt = playbackMap,
                )
                for (point in newPlayback) {
                    val progress = point.progress ?: continue
                    val atMs = point.updatedAt.toEpochMilli()
                    val result = repository.importTraktProgress(point.media, progress, atMs, pkg, DEBRIDSTREAM_LABEL)
                    if (result == ScrobbleResult.SAVED || result == ScrobbleResult.WATCHED) {
                        playbackImported++
                    }
                    playbackMap[point.media.itemKey] = atMs
                }
                if (newPlayback.isNotEmpty()) {
                    writePlaybackMap(playbackMap)
                }

                val total = historyImported + playbackImported
                val time = formatTime(now)
                if (total > 0) {
                    val noun = if (total == 1) "vizionare adusă" else "vizionări aduse"
                    updateStatus("$time · $total $noun din Trakt")
                    AppDiagLog.add("DebridStream Trakt: aduse $total (văzute=$historyImported, pauze=$playbackImported, pkg=$pkg)")
                } else {
                    updateStatus("$time · la zi (nicio vizionare nouă)")
                }
                total
            } catch (e: CancellationException) {
                throw e
            } catch (_: TraktAuthRequiredException) {
                updateStatus("${formatTime(now)} · sesiunea Trakt a expirat — reconectează contul")
                AppDiagLog.add("DebridStream Trakt: sesiune expirată / revocată")
                0
            } catch (e: Exception) {
                val msg = e.message?.take(120) ?: e.javaClass.simpleName
                updateStatus("${formatTime(now)} · eroare Trakt: $msg")
                AppDiagLog.add("DebridStream Trakt eroare: ${e.javaClass.simpleName}: ${e.message}")
                0
            }
        }
    }

    private fun ensureBaseline(nowMs: Long): Long {
        val stored = prefs.getLong(KEY_BASELINE_MS, 0L)
        if (stored > 0L) return stored
        val baseline = (nowMs - DebridStreamTraktRules.INITIAL_LOOKBACK_MS).coerceAtLeast(1L)
        prefs.edit()
            .putLong(KEY_BASELINE_MS, baseline)
            .putLong(KEY_HISTORY_CURSOR_MS, baseline)
            .apply()
        return baseline
    }

    private fun resolveDebridStreamPackage(): String {
        val pm = context.packageManager
        for (pkg in DEBRIDSTREAM_PACKAGES) {
            if (runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess) return pkg
        }
        return DEBRIDSTREAM_PACKAGES.first()
    }

    private fun readSeenHistoryIds(): List<Long> = runCatching {
        prefs.getString(KEY_SEEN_HISTORY_IDS, null)?.let { json.decodeFromString(idsSerializer, it) }
    }.getOrNull().orEmpty()

    private fun writeHistoryState(cursorMs: Long, seenIds: List<Long>) {
        val trimmed = DebridStreamTraktRules.pruneHistoryIds(seenIds)
        prefs.edit()
            .putLong(KEY_HISTORY_CURSOR_MS, cursorMs)
            .putString(KEY_SEEN_HISTORY_IDS, json.encodeToString(idsSerializer, trimmed))
            .apply()
    }

    private fun readPlaybackMap(): Map<String, Long> = runCatching {
        prefs.getString(KEY_PLAYBACK_AT, null)?.let { json.decodeFromString(playbackSerializer, it) }
    }.getOrNull().orEmpty()

    private fun writePlaybackMap(map: Map<String, Long>) {
        val trimmed = DebridStreamTraktRules.prunePlaybackMap(map)
        prefs.edit()
            .putString(KEY_PLAYBACK_AT, json.encodeToString(playbackSerializer, trimmed))
            .apply()
    }

    private fun updateStatus(line: String) {
        prefs.edit().putString(KEY_STATUS, line).apply()
        _status.value = line
    }

    private fun formatTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    private companion object {
        const val PREFS_NAME = "debridstream_trakt"
        const val KEY_ENABLED = "enabled"
        const val KEY_BASELINE_MS = "baseline_ms"
        const val KEY_HISTORY_CURSOR_MS = "history_cursor_ms"
        const val KEY_SEEN_HISTORY_IDS = "seen_history_ids"
        const val KEY_PLAYBACK_AT = "playback_at"
        const val KEY_STATUS = "status"
        const val COOLDOWN_MS = 8_000L
        const val DEBRIDSTREAM_LABEL = "DebridStream"
        val DEBRIDSTREAM_PACKAGES = listOf("com.debridstream.tv", "com.debridstream.app", "com.debridstream")
    }
}
