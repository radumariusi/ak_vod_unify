package ro.ak.vodunify.core.scrobble

import android.content.ContentProviderClient
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import ro.ak.vodunify.core.diagnostics.AppDiagLog
import ro.ak.vodunify.core.imports.WebImportProcess
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Citește în loturi coada locală din AK Scrobbler atunci când AK VOD Unify intră în prim-plan.
 * Folosește exclusiv `acquireUnstableContentProviderClient` închis imediat după fiecare apel,
 * ca o eventuală oprire a unui proces să nu provoace niciodată `DEPENDENCY DIED` în celălalt.
 */
@Singleton
class ScrobblePuller @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: ScrobbleRepository,
    private val debridTraktSync: DebridStreamTraktSync,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pullMutex = Mutex()
    private val netflixMutex = Mutex()
    private val eventsSerializer = ListSerializer(ScrobbleEvent.serializer())
    @Volatile private var foregroundActive = false
    @Volatile private var lastNetflixScanAt = 0L
    private val processStartedAt = android.os.SystemClock.elapsedRealtime()
    private var immediateNetflixJob: kotlinx.coroutines.Job? = null
    private var delayedNetflixJob: kotlinx.coroutines.Job? = null
    private var startupNetflixJob: kotlinx.coroutines.Job? = null

    fun onForegroundChanged(active: Boolean) {
        foregroundActive = active
        if (!active) {
            immediateNetflixJob?.cancel()
            immediateNetflixJob = null
            delayedNetflixJob?.cancel()
            delayedNetflixJob = null
            startupNetflixJob?.cancel()
            startupNetflixJob = null
        } else {
            pullInForegroundAsync()
        }
    }

    fun pullInForegroundAsync(forceRetryUnresolved: Boolean = false) {
        scope.launch {
            try {
                pullInForeground(forceRetryUnresolved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppDiagLog.add("ScrobblePuller EROARE: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    suspend fun pullInForeground(forceRetryUnresolved: Boolean = false): Int = withContext(Dispatchers.IO) {
        val auth = "${repository.scrobblerPackage}.diag"
        val totalAcked = pullMutex.withLock {
            val scrobblerInstalled = repository.isScrobblerInstalled()
            var ackedTotal = 0
            if (scrobblerInstalled) {
                for (round in 0 until MAX_BATCHES) {
                    val batch = queryQueue(auth, BATCH_SIZE) ?: break
                    if (batch.isEmpty()) break
                    val confirmedIds = repository.importBatch(batch)
                    if (confirmedIds.isNotEmpty()) {
                        val acked = ackQueue(auth, confirmedIds)
                        ackedTotal += acked
                        AppDiagLog.add("ScrobblePuller: lot ${batch.size} -> confirmate=${confirmedIds.size}, șterse din Scrobbler=$acked")
                    }
                    if (batch.size < BATCH_SIZE || confirmedIds.isEmpty()) break
                }
            }
            ackedTotal += runCatching { debridTraktSync.sync(force = forceRetryUnresolved) }
                .onFailure { AppDiagLog.add("ScrobblePuller Trakt (DebridStream) eroare: ${it.javaClass.simpleName}: ${it.message}") }
                .getOrDefault(0)
            if (forceRetryUnresolved || repository.unresolved.value > 0) {
                runCatching { repository.retryUnresolved(force = forceRetryUnresolved) }
                    .onFailure { AppDiagLog.add("retryUnresolved eroare: ${it.javaClass.simpleName}: ${it.message}") }
            }
            ackedTotal
        }
        if (forceRetryUnresolved || repository.unresolved.value > 0) {
            val now = System.currentTimeMillis()
            if (repository.hasRecentUnresolvedNetflix() &&
                (forceRetryUnresolved || now - lastNetflixScanAt >= NETFLIX_SCAN_COOLDOWN_MS)
            ) {
                val sinceStart = android.os.SystemClock.elapsedRealtime() - processStartedAt
                if (forceRetryUnresolved) {
                    runNetflixScanLocked(auth, force = true)
                    // Dacă abia ai închis Netflix TV, serverul Netflix poate actualiza activitatea după 20–40s.
                    if (foregroundActive && repository.hasRecentUnresolvedNetflix()) {
                        scheduleForegroundNetflixRecheck(auth)
                    }
                } else if (sinceStart >= STARTUP_NETFLIX_GRACE_MS) {
                    if (immediateNetflixJob?.isActive != true) {
                        immediateNetflixJob = scope.launch {
                            runNetflixScanLocked(auth, force = false)
                            if (foregroundActive && repository.hasRecentUnresolvedNetflix()) {
                                scheduleForegroundNetflixRecheck(auth)
                            }
                        }
                    }
                } else {
                    scheduleStartupNetflixCheck(auth, STARTUP_NETFLIX_GRACE_MS - sinceStart)
                }
            }
        }
        totalAcked
    }

    private suspend fun runNetflixScanLocked(auth: String, force: Boolean) {
        netflixMutex.withLock {
            withContext(Dispatchers.IO) {
                if (!repository.hasRecentUnresolvedNetflix()) return@withContext
                if (!force && System.currentTimeMillis() - lastNetflixScanAt < NETFLIX_SCAN_COOLDOWN_MS) {
                    return@withContext
                }
                runCatching { scanNetflixInForeground(auth) }
                    .onFailure { AppDiagLog.add("Netflix scan eroare: ${it.javaClass.simpleName}: ${it.message}") }
            }
        }
    }

    private fun scheduleStartupNetflixCheck(auth: String, waitMs: Long) {
        if (startupNetflixJob?.isActive == true) return
        startupNetflixJob = scope.launch {
            delay(waitMs)
            if (!foregroundActive || !repository.hasRecentUnresolvedNetflix()) return@launch
            netflixMutex.withLock {
                withContext(Dispatchers.IO) {
                    if (foregroundActive && repository.hasRecentUnresolvedNetflix() &&
                        System.currentTimeMillis() - lastNetflixScanAt >= NETFLIX_SCAN_COOLDOWN_MS
                    ) {
                        runCatching { scanNetflixInForeground(auth) }
                            .onFailure { AppDiagLog.add("Netflix scan eroare: ${it.javaClass.simpleName}: ${it.message}") }
                        if (foregroundActive && repository.hasRecentUnresolvedNetflix()) {
                            scheduleForegroundNetflixRecheck(auth)
                        }
                    }
                }
            }
        }
    }

    private fun scheduleForegroundNetflixRecheck(auth: String) {
        if (delayedNetflixJob?.isActive == true) return
        delayedNetflixJob = scope.launch {
            delay(30_000L)
            if (!foregroundActive || !repository.hasRecentUnresolvedNetflix()) return@launch
            netflixMutex.withLock {
                withContext(Dispatchers.IO) {
                    if (foregroundActive && repository.hasRecentUnresolvedNetflix()) {
                        runCatching { scanNetflixInForeground(auth) }
                            .onFailure { AppDiagLog.add("Netflix scan eroare: ${it.javaClass.simpleName}: ${it.message}") }
                    }
                }
            }
        }
    }

    private suspend fun scanNetflixInForeground(auth: String = "${repository.scrobblerPackage}.diag") {
        if (!repository.hasRecentUnresolvedNetflix()) return
        lastNetflixScanAt = System.currentTimeMillis()
        val hasLocalSession = WebImportProcess.hasLocalNetflixCookieFile(context)
        var source = "Unify"
        var payload = if (hasLocalSession) {
            AppDiagLog.add("Netflix scan: pornesc izolat din sesiunea Unify")
            WebImportProcess.scanNetflixInIsolatedProcess(context)
        } else {
            null
        }
        val localOk = payload?.optString("status") == "ok" && (payload.optJSONArray("items")?.length() ?: 0) > 0
        if (!localOk && repository.isScrobblerInstalled()) {
            AppDiagLog.add(
                if (hasLocalSession) "Netflix scan: Unify nu a adus titluri (${payload?.optString("status")}), încerc sesiunea AK Scrobbler"
                else "Netflix scan: Unify fără cookie Netflix, întreb AK Scrobbler",
            )
            val fromScrobbler = queryNetflixFromScrobbler(auth)
            if (fromScrobbler != null) {
                payload = fromScrobbler
                source = "Scrobbler"
            } else if (payload == null) {
                AppDiagLog.add("Netflix scan: AK Scrobbler nu a răspuns la /netflix_recent")
                return
            }
        }
        val finalJson = payload ?: return
        val parsed = runCatching {
            json.decodeFromString(NetflixRecentResult.serializer(), finalJson.toString())
        }.onFailure {
            AppDiagLog.add("Netflix scan: JSON invalid: ${it.message}")
        }.getOrNull() ?: return
        AppDiagLog.add(
            "Netflix scan ($source): status=${parsed.status} · items=${parsed.items.size} · msg=${parsed.message ?: "-"}",
        )
        repository.applyNetflixRecent(parsed)
    }

    private fun queryQueue(authority: String, limit: Int): List<ScrobbleEvent>? {
        val uri = Uri.parse("content://$authority/queue?limit=$limit")
        val raw = withUnstableClient(uri) { client ->
            client.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } ?: return null
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching { json.decodeFromString(eventsSerializer, raw) }
            .onFailure { AppDiagLog.add("ScrobblePuller: JSON invalid din coadă: ${it.message}") }
            .getOrNull()
    }

    private fun ackQueue(authority: String, ids: List<String>): Int {
        val uri = Uri.parse("content://$authority/ack")
        val values = ContentValues().apply {
            val arr = JSONArray()
            ids.forEach { arr.put(it) }
            put("ids", arr.toString())
        }
        val res = withUnstableClient(uri) { client ->
            client.insert(uri, values)?.lastPathSegment?.toIntOrNull()
        }
        return res ?: 0
    }

    private fun queryNetflixFromScrobbler(authority: String): JSONObject? {
        val uri = Uri.parse("content://$authority/netflix_recent?trigger=1")
        val raw = withUnstableClient(uri) { client ->
            client.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    private inline fun <T> withUnstableClient(uri: Uri, block: (ContentProviderClient) -> T): T? {
        val client = runCatching { context.contentResolver.acquireUnstableContentProviderClient(uri) }
            .onFailure { AppDiagLog.add("ScrobblePuller: client provider eșuat (${it.message})") }
            .getOrNull() ?: return null
        return try {
            block(client)
        } catch (e: Exception) {
            AppDiagLog.add("ScrobblePuller: eroare apel provider ${uri.lastPathSegment}: ${e.javaClass.simpleName}: ${e.message}")
            null
        } finally {
            closeClient(client)
        }
    }

    private fun closeClient(client: ContentProviderClient) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { client.close() }
        } else {
            @Suppress("DEPRECATION")
            runCatching { client.release() }
        }
    }

    companion object {
        private const val BATCH_SIZE = 20
        private const val MAX_BATCHES = 20
        private const val STARTUP_NETFLIX_GRACE_MS = 15_000L
        private const val NETFLIX_SCAN_COOLDOWN_MS = 3 * 60_000L
    }
}
