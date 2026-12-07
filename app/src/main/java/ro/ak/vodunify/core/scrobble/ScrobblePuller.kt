package ro.ak.vodunify.core.scrobble

import android.content.ContentProviderClient
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Base64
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
import ro.ak.vodimport.NetflixRecent
import ro.ak.vodunify.core.diagnostics.AppDiagLog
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
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pullMutex = Mutex()
    private val eventsSerializer = ListSerializer(ScrobbleEvent.serializer())
    @Volatile private var foregroundActive = false
    private var delayedNetflixJob: kotlinx.coroutines.Job? = null

    fun onForegroundChanged(active: Boolean) {
        foregroundActive = active
        if (!active) {
            delayedNetflixJob?.cancel()
            delayedNetflixJob = null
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

    suspend fun pullInForeground(forceRetryUnresolved: Boolean = false): Int = pullMutex.withLock {
        withContext(Dispatchers.IO) {
            val scrobblerInstalled = repository.isScrobblerInstalled()
            val auth = "${repository.scrobblerPackage}.diag"
            var totalAcked = 0
            if (scrobblerInstalled) {
                for (round in 0 until MAX_BATCHES) {
                    val batch = queryQueue(auth, BATCH_SIZE) ?: break
                    if (batch.isEmpty()) break
                    val confirmedIds = repository.importBatch(batch)
                    if (confirmedIds.isNotEmpty()) {
                        val acked = ackQueue(auth, confirmedIds)
                        totalAcked += acked
                        AppDiagLog.add("ScrobblePuller: lot ${batch.size} -> confirmate=${confirmedIds.size}, șterse din Scrobbler=$acked")
                    }
                    if (batch.size < BATCH_SIZE || confirmedIds.isEmpty()) break
                }
                totalAcked += runCatching { pullOcrFrames(auth) }
                    .onFailure { AppDiagLog.add("ScrobblePuller OCR eroare: ${it.javaClass.simpleName}: ${it.message}") }
                    .getOrDefault(0)
            }
            if (forceRetryUnresolved || repository.unresolved.value > 0) {
                if (repository.hasRecentUnresolvedNetflix()) {
                    runCatching { scanNetflixInForeground(auth) }
                        .onFailure { AppDiagLog.add("Netflix scan eroare: ${it.javaClass.simpleName}: ${it.message}") }
                    // Dacă abia ai închis Netflix TV, serverul Netflix poate actualiza activitatea după 20–40s.
                    if (foregroundActive && repository.hasRecentUnresolvedNetflix()) {
                        scheduleForegroundNetflixRecheck(auth)
                    }
                }
                runCatching { repository.retryUnresolved() }
                    .onFailure { AppDiagLog.add("retryUnresolved eroare: ${it.javaClass.simpleName}: ${it.message}") }
            }
            totalAcked
        }
    }

    private fun scheduleForegroundNetflixRecheck(auth: String) {
        if (delayedNetflixJob?.isActive == true) return
        delayedNetflixJob = scope.launch {
            delay(30_000L)
            if (!foregroundActive || !repository.hasRecentUnresolvedNetflix()) return@launch
            pullMutex.withLock {
                withContext(Dispatchers.IO) {
                    if (foregroundActive && repository.hasRecentUnresolvedNetflix()) {
                        runCatching { scanNetflixInForeground(auth) }
                    }
                }
            }
        }
    }

    private suspend fun scanNetflixInForeground(auth: String = "${repository.scrobblerPackage}.diag") {
        if (!repository.hasRecentUnresolvedNetflix()) return
        val hasLocalSession = NetflixRecent.hasSession()
        var source = "Unify"
        var payload = if (hasLocalSession) {
            AppDiagLog.add("Netflix scan: pornesc din sesiunea Unify")
            NetflixRecent.scan(context)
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

    private suspend fun pullOcrFrames(authority: String): Int {
        val metas = queryOcrFrames(authority) ?: return 0
        if (metas.isEmpty()) return 0
        val loaded = ArrayList<Pair<OcrFrameMeta, ByteArray>>(metas.size)
        val missingIds = mutableListOf<String>()
        for (meta in metas) {
            val bytes = queryOcrFrameBytes(authority, meta.id)
            if (bytes != null && bytes.isNotEmpty()) {
                loaded.add(meta to bytes)
            } else {
                missingIds.add(meta.id)
            }
        }
        val result = OcrFrameProcessor.recognizeBatch(loaded)
        val events = OcrSessionReplayer.buildEvents(result.recognized)
        var imported = 0
        if (events.isNotEmpty()) {
            val confirmed = repository.importBatch(events)
            imported = confirmed.size
            AppDiagLog.add("ScrobblePuller OCR: ${loaded.size} cadre -> ${events.size} evenimente, importate=$imported")
        } else if (result.processedIds.isNotEmpty()) {
            AppDiagLog.add("ScrobblePuller OCR: ${result.processedIds.size} cadre citite, niciun player activ detectat")
        }
        val toAck = (missingIds + result.processedIds).distinct()
        if (toAck.isNotEmpty()) {
            ackOcrFrames(authority, toAck)
        }
        return imported
    }

    private fun queryOcrFrames(authority: String): List<OcrFrameMeta>? {
        val uri = Uri.parse("content://$authority/ocr_frames")
        val raw = withUnstableClient(uri) { client ->
            client.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } ?: return null
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isBlank()) continue
                    add(
                        OcrFrameMeta(
                            id = id,
                            sessionId = o.optString("session_id").ifBlank { id },
                            pkg = o.optString("pkg"),
                            app = o.optString("app").ifBlank { o.optString("pkg") },
                            at = o.optLong("at"),
                            elapsedMs = o.optLong("elapsed_ms"),
                            lastSeenAt = o.optLong("last_seen_at", o.optLong("at")),
                            ended = o.optBoolean("ended", false),
                        ),
                    )
                }
            }
        }.onFailure { AppDiagLog.add("ScrobblePuller: JSON invalid din /ocr_frames: ${it.message}") }.getOrNull()
    }

    private fun queryOcrFrameBytes(authority: String, id: String): ByteArray? {
        val uri = Uri.parse("content://$authority/ocr_frame").buildUpon().appendQueryParameter("id", id).build()
        val b64 = withUnstableClient(uri) { client ->
            client.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } ?: return null
        return runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
    }

    private fun ackOcrFrames(authority: String, ids: List<String>): Int {
        val uri = Uri.parse("content://$authority/ocr_ack")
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
    }
}
