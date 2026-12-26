package ro.ak.vodunify.core.scrobble

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import ro.ak.vodunify.BuildConfig
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.WatchEvent
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TrackingDao
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.publish.PublishRepository
import ro.ak.vodunify.core.tmdb.TmdbHttpException
import ro.ak.vodunify.core.tracking.TrackingEntities
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Primește ce redă televizorul (de la AK Scrobbler), găsește titlul în TMDb și îl salvează ca
 * poziție locală — aceeași sursă ca „Setează minutul”, deci apare în „Continuă vizionarea”,
 * în „Alege unde vezi” (cu minutul exact) și, după profilul de publicare, ajunge în Trakt/SIMKL.
 *
 * Peste pragul „văzut” (implicit 90%, se schimbă din Setări) îl trece ca văzut și în istoric,
 * local. Vizionările pe care nu le putem recunoaște încă nu se pierd: le păstrăm și le completăm
 * automat (alt eveniment al aceleiași vizionări sau o reîncercare).
 */
@Singleton
class ScrobbleRepository internal constructor(
    private val prefs: SharedPreferences,
    private val matcher: ScrobbleMatcher,
    private val trackingDao: TrackingDao,
    private val serviceTitles: ServiceTitleResolver,
    private val json: Json,
    private val setManualPosition: suspend (
        media: MediaRef,
        positionMs: Long,
        durationMs: Long?,
        publish: Boolean,
        appPackage: String?,
        recordedAt: Long,
    ) -> Unit = { _, _, _, _, _, _ -> },
    private val confirmLaunchHint: (ScrobbleEvent) -> ScrobbleMatch? = { null },
    private val isScrobblerInstalledCheck: () -> Boolean = { false },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        matcher: ScrobbleMatcher,
        publisher: PublishRepository,
        trackingDao: TrackingDao,
        serviceTitles: ServiceTitleResolver,
        json: Json,
        launchHints: LaunchHints,
    ) : this(
        prefs = context.getSharedPreferences(SCROBBLE_PREFS, Context.MODE_PRIVATE),
        matcher = matcher,
        trackingDao = trackingDao,
        serviceTitles = serviceTitles,
        json = json,
        setManualPosition = { media, positionMs, durationMs, publish, appPackage, recordedAt ->
            publisher.setManualPosition(
                media,
                positionMs,
                durationMs,
                publish = publish,
                appPackage = appPackage,
                recordedAt = recordedAt,
            )
        },
        confirmLaunchHint = { event -> launchHints.confirm(event) },
        isScrobblerInstalledCheck = {
            try {
                val pkg = if (BuildConfig.DEBUG) "ro.ak.vodscrobbler.debug" else "ro.ak.vodscrobbler"
                context.packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        },
        nowMs = { System.currentTimeMillis() },
    )

    private val mutex = Mutex()
    private val loadLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var loaded = false
    private val logSerializer = ListSerializer(ScrobbleLogEntry.serializer())
    private var batchingLog = false
    private var logDirty = false

    private val _log = MutableStateFlow<List<ScrobbleLogEntry>>(emptyList())
    val log: StateFlow<List<ScrobbleLogEntry>> = _log.asStateFlow()
    private val _unresolved = MutableStateFlow(0)
    val unresolved = _unresolved.asStateFlow()
    private val _netflix = MutableStateFlow<List<String>>(emptyList())
    val netflix = _netflix.asStateFlow()

    private val proofSerializer = MapSerializer(String.serializer(), AppProof.serializer())
    private val _proofs = MutableStateFlow<Map<String, AppProof>>(emptyMap())
    private val processedIdsSerializer = ListSerializer(String.serializer())
    private var processedIds: ArrayDeque<String>? = null

    /**
     * Dovada, pe fiecare aplicație (pachet), că „Continuă vizionarea” merge: ultima vizionare recunoscută
     * și metoda prin care am aflat titlul. Se completează singură, din vizionările reale.
     */
    val proofs: StateFlow<Map<String, AppProof>> = _proofs.asStateFlow()

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _watchedPercent = MutableStateFlow(prefs.getInt(KEY_WATCHED_PCT, (ScrobbleRules.WATCHED_AT * 100).toInt()))

    /** De la ce procent un film / episod e trecut automat ca văzut. */
    val watchedPercent: StateFlow<Int> = _watchedPercent.asStateFlow()

    /** Pachetul AK Scrobbler care se potrivește cu acest build (debug ↔ debug). */
    val scrobblerPackage: String = if (BuildConfig.DEBUG) "ro.ak.vodscrobbler.debug" else "ro.ak.vodscrobbler"

    /** Vizionările deja recunoscute (după play_id): evenimentele lor fără titlu merg tot acolo. */
    private val byPlay = object : LinkedHashMap<String, ScrobbleMatch>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ScrobbleMatch>?) = size > 200
    }

    private val correctionSerializer = MapSerializer(String.serializer(), Correction.serializer())
    private val correctionsLock = Any()
    @Volatile private var correctionsCache: Map<String, Correction>? = null

    @Volatile private var unresolvedCache: List<ScrobbleEvent>? = null
    private val unresolvedLock = Any()

    private val appHistoryLock = Any()
    private val appHistorySerializer = MapSerializer(String.serializer(), String.serializer())
    private var appHistory: LinkedHashMap<String, String>? = null

    init {
        ioScope.launch { ensureLoaded() }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            pruneExpiredWatchedKeys(nowMs())
            _log.value = readLog()
            _unresolved.value = readUnresolved().size
            _netflix.value = readNetflixStatus()
            _proofs.value = readProofs()
            loaded = true
        }
    }

    fun isScrobblerInstalled(): Boolean = isScrobblerInstalledCheck()

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        _enabled.value = value
    }

    fun clearLog() {
        ensureLoaded()
        prefs.edit().remove(SCROBBLE_LOG).apply()
        _log.value = emptyList()
    }

    fun setWatchedPercent(value: Int) {
        val v = value.coerceIn(50, 99)
        prefs.edit().putInt(KEY_WATCHED_PCT, v).apply()
        _watchedPercent.value = v
    }

    private data class CoalescedGroup(
        val event: ScrobbleEvent,
        val ids: List<String>,
    )

    /** Importă cronologic un lot tras din coada locală a AK Scrobbler; întoarce ID-urile salvate durabil. */
    suspend fun importBatch(events: List<ScrobbleEvent>): List<String> = mutex.withLock {
        ensureLoaded()
        val seen = ensureProcessedIds()
        val confirmed = ArrayList<String>(events.size)
        val seenInBatch = HashSet<String>(events.size)
        val unseen = ArrayList<ScrobbleEvent>(events.size)
        for (event in events.sortedBy { it.at }) {
            if (event.id.isNotBlank() && (event.id in seen || !seenInBatch.add(event.id))) {
                confirmed.add(event.id)
                continue
            }
            unseen.add(event)
        }
        val groups = ArrayList<CoalescedGroup>(unseen.size)
        for (event in unseen) {
            val isActiveTick = event.reason == "tick" && event.state != "paused" && event.state != "stopped"
            if (isActiveTick && event.playId.isNotEmpty()) {
                val prevIdx = groups.indexOfLast { it.event.playId == event.playId }
                if (prevIdx >= 0) {
                    val prevEvent = groups[prevIdx].event
                    val prevIsActiveTick = prevEvent.reason == "tick" &&
                        prevEvent.state != "paused" &&
                        prevEvent.state != "stopped"
                    if (prevIsActiveTick) {
                        val prev = groups.removeAt(prevIdx)
                        val mergedFields = prev.event.fields + event.fields.filterValues { it.isNotBlank() }
                        val mergedIds = if (event.id.isNotBlank()) prev.ids + event.id else prev.ids
                        groups.add(CoalescedGroup(event.copy(fields = mergedFields), mergedIds))
                        continue
                    }
                }
            }
            groups.add(CoalescedGroup(event, listOfNotNull(event.id.takeIf { it.isNotBlank() })))
        }
        batchingLog = true
        logDirty = false
        var processedIdsDirty = false
        try {
            for (group in groups) {
                process(group.event, fromQueue = false)
                for (id in group.ids) {
                    if (id !in seen) {
                        seen.addLast(id)
                        while (seen.size > MAX_PROCESSED_IDS) seen.removeFirst()
                        processedIdsDirty = true
                    }
                    confirmed.add(id)
                }
            }
        } finally {
            batchingLog = false
            if (logDirty) {
                logDirty = false
                prefs.edit().putString(SCROBBLE_LOG, json.encodeToString(logSerializer, _log.value)).apply()
            }
            if (processedIdsDirty) {
                saveProcessedIds(seen)
            }
        }
        confirmed
    }

    fun hasRecentUnresolvedNetflix(): Boolean {
        ensureLoaded()
        val now = nowMs()
        return readUnresolved().any { NetflixActivity.isNetflix(it.pkg) && now - it.at < TimeUnit.DAYS.toMillis(2) }
    }

    /** ID-urile TMDb ale serialelor locale ale utilizatorului, prioritizate pentru aplicația curentă. */
    private suspend fun localCandidateShowIds(pkg: String): List<Long> = runCatching {
        val ids = LinkedHashSet<Long>()
        fun addIfTv(type: String, tmdbId: Long?) {
            if (tmdbId != null && (type == "EPISODE" || type == "SHOW")) ids += tmdbId
        }
        val resumes = trackingDao.readResume()
        resumes.filter { it.appPackage == pkg }.forEach { addIfTv(it.ref.type, it.ref.tmdbId) }
        resumes.filter { it.appPackage != pkg }.forEach { addIfTv(it.ref.type, it.ref.tmdbId) }
        trackingDao.upNext().forEach { addIfTv(it.ref.type, it.ref.tmdbId) }
        trackingDao.watchlist().forEach { addIfTv(it.ref.type, it.ref.tmdbId) }
        val watches = trackingDao.latestWatches().sortedByDescending { it.watchedAt }
        watches.filter { it.appPackage == pkg }.forEach { addIfTv(it.ref.type, it.ref.tmdbId) }
        watches.filter { it.appPackage != pkg }.forEach { addIfTv(it.ref.type, it.ref.tmdbId) }
        ids.take(25)
    }.getOrDefault(emptyList())

    /**
     * Caută întâi în serialele locale, apoi după data/Wikidata pe serviciu; cade pe film doar dacă
     * filmul e confirmat pe serviciul respectiv (sau foarte recent fără date de streaming).
     */
    private suspend fun episodeOnlyServiceMatch(
        guesses: List<TitleGuess>,
        event: ScrobbleEvent,
        reportedDuration: Long?,
        providerIds: Set<Int>,
        region: String,
        lookbackDays: Long,
        label: String,
    ): ScrobbleMatch? {
        val name = (guesses.first() as TitleGuess.Movie).title
        val localMatch = matcher.episodeInShows(name, reportedDuration, localCandidateShowIds(event.pkg), region)
        val epMatch = localMatch ?: matcher.episodeOnly(
            name, reportedDuration, providerIds, region,
            airDate = MatchRules.metadataDate(event.fields["date"]),
            lookbackDays = lookbackDays,
        )
        ro.ak.vodunify.core.diagnostics.AppDiagLog.add(
            "$label episod fără serial „$name” (data ${event.fields["date"] ?: "-"}) → ${epMatch?.media?.title ?: "negăsit"}",
        )
        return epMatch ?: matcher.matchMovieOnService(guesses, reportedDuration, providerIds, region)
    }

    /** Procesează un eveniment (ex. apel direct legacy). */
    suspend fun handle(event: ScrobbleEvent): ScrobbleResult = mutex.withLock {
        ensureLoaded()
        process(event, fromQueue = false)
    }

    private suspend fun process(original: ScrobbleEvent, fromQueue: Boolean): ScrobbleResult {
        // Fără titlu, dar cu codul titlului (Prime Video GTI, Netflix id): îl aflăm de pe pagina serviciului.
        // Codul e mai sigur decât textele aplicației, deci are prioritate.
        val extra = serviceTitles.fieldsFor(original)
        val event = if (extra.isEmpty()) original else original.copy(fields = original.fields + extra)
        val raw = ScrobbleRules.rawLabel(event.fields) + (serviceTitles.noteFor(original)?.let { " [$it]" } ?: "")
        fun done(result: ScrobbleResult, media: MediaRef? = null, duration: Long? = event.duration, position: Long = event.positionMs): ScrobbleResult {
            val e = entry(event, raw, media, duration, result, position, fromQueue)
            val duplicateRetryMiss = fromQueue &&
                (result == ScrobbleResult.UNMATCHED || result == ScrobbleResult.PENDING) &&
                _log.value.any { prev ->
                    prev.at == e.at && prev.pkg == e.pkg && prev.positionMs == e.positionMs &&
                        prev.raw == e.raw && prev.result == e.result
                }
            // În timpul redării păstrăm o singură linie pe titlu; nu dublăm liniile „unmatched/pending” la reîncercări.
            if (!duplicateRetryMiss) {
                if (event.isTick && !fromQueue) replaceLastTick(e) else appendLog(e)
            }
            if (media != null && (result == ScrobbleResult.SAVED || result == ScrobbleResult.WATCHED)) {
                recordProof(original, extra.isNotEmpty(), media)
            }
            return result
        }

        if (!_enabled.value) return done(ScrobbleResult.DISABLED)
        if (ScrobbleRules.isIgnoredPackage(event.pkg)) return done(ScrobbleResult.IGNORED)
        val reportedDuration = event.duration
        if (reportedDuration != null && reportedDuration < ScrobbleRules.minDurationFor(event.pkg, event.fields)) {
            return done(ScrobbleResult.TOO_SHORT)
        }
        val guesses = TitleParser.guesses(event.fields, event.app)
        // Peacock trimite la episoade doar numele episodului („Growing Pains”), fără serial: căutăm
        // serialul după numele episodului (doar seriale de pe Peacock US), nu un film cu același nume.
        // Fără limită de durată: unele episoade au peste 70 min (Yellowstone S1E1 „Daybreak”, 92 min,
        // luat ca filmul „Daybreak (2000)” la 28.11). Întâi episodul; doar dacă nu e găsit, film.
        val peacockEpisodeName = event.pkg.startsWith("com.peacocktv.") &&
            guesses.isNotEmpty() && guesses.all { it is TitleGuess.Movie }
        // SkyShowtime (ca Peacock) trimite adesea doar numele episodului, cu sau fără DATE.
        // Verificăm întâi episoadele; filmul se acceptă doar dacă există pe SkyShowtime RO.
        val skyEpisodeName = event.pkg.startsWith("com.skyshowtime.") &&
            guesses.isNotEmpty() && guesses.all { it is TitleGuess.Movie }
        val corrected = if (guesses.isNotEmpty()) correctionFor(event.pkg, ScrobbleRules.rawLabel(event.fields)) else null
        var match = when {
            corrected != null -> corrected.let { c ->
                if (c.runtimeMs != null || reportedDuration != null) c
                else ScrobbleMatch(c.media, matcher.runtimeFor(c.media))
            }
            !matcher.isConfigured || guesses.isEmpty() -> null
            peacockEpisodeName -> episodeOnlyServiceMatch(
                guesses, event, reportedDuration, PEACOCK_PROVIDERS, "US",
                lookbackDays = 3L, label = "Peacock",
            )
            skyEpisodeName -> episodeOnlyServiceMatch(
                guesses, event, reportedDuration, SKYSHOWTIME_PROVIDERS, "RO",
                lookbackDays = SKY_LOOKBACK_DAYS, label = "SkyShowtime",
            )
            else -> matcher.match(guesses, reportedDuration)
        }
        if (match == null && event.playId.isNotEmpty()) match = byPlay[event.playId]
        // Playerul nu dă niciun titlu: ce a pornit Unify, doar dacă durata redării îl confirmă.
        if (match == null && guesses.isEmpty()) match = confirmLaunchHint(event)
        if (match == null) {
            // Nu aruncăm nimic: păstrăm vizionarea și o completăm când aflăm titlul (alt eveniment
            // al aceleiași vizionări) sau la o reîncercare în prim-plan.
            if (!fromQueue) keepUnresolved(event)
            return done(if (guesses.isEmpty()) ScrobbleResult.PENDING else ScrobbleResult.UNMATCHED)
        }
        if (event.playId.isNotEmpty()) {
            byPlay[event.playId] = match
            resolveSiblings(event.playId)
        }
        val media = match.media
        // Durata citită de pe ecran poate fi greșită (ex. ora din zi luată drept minut): dacă e mult
        // sub durata din TMDb, ne luăm după TMDb, ca să nu trecem ca văzut un episod abia început.
        val runtime = match.runtimeMs
        val duration = when {
            reportedDuration == null -> runtime
            runtime != null && event.fields["title_source"] == "screen" && reportedDuration < runtime * 6 / 10 -> runtime
            else -> reportedDuration
        }
        val position = if (event.estimated && !fromQueue) ScrobbleRules.mergeEstimated(event.positionMs, knownPosition(media)) else event.positionMs
        val progress = ScrobbleRules.progress(position, duration)

        if (ScrobbleRules.isFinished(progress, _watchedPercent.value / 100f)) {
            rememberApp(media, event.pkg)
            markWatchedLocally(media, event.at, event.pkg)
            return done(ScrobbleResult.WATCHED, media, duration, position)
        }
        // Pauza / oprirea se publică (în modul automat); punctele intermediare doar se salvează.
        rememberApp(media, event.pkg)
        setManualPosition(media, position, duration, !event.isTick && !fromQueue, event.pkg, event.at)
        return done(ScrobbleResult.SAVED, media, duration, position)
    }

    // ---------- „Titlu greșit”: corecturile tale, folosite și la vizionările următoare ----------

    @Serializable
    private data class Correction(
        val type: String,
        val tmdb: Long? = null,
        val imdb: String? = null,
        val title: String,
        val year: Int? = null,
        val season: Int? = null,
        val episode: Int? = null,
        val episodeTitle: String? = null,
        val runtimeMs: Long? = null,
    ) {
        fun toMatch() = ScrobbleMatch(
            MediaRef(
                MediaType.entries.firstOrNull { it.name == type } ?: MediaType.MOVIE,
                ro.ak.vodunify.core.connector.ExternalIds(tmdb = tmdb, imdb = imdb),
                title, year, season, episode, episodeTitle,
            ),
            runtimeMs,
        )
    }

    internal fun stripCorrectionLogSuffixes(raw: String): String =
        raw.replace(LOG_SUFFIX_RE, " ").trim()

    internal fun correctionKey(pkg: String, raw: String) =
        "$pkg|${TitleParser.normalize(stripCorrectionLogSuffixes(raw))}"

    private fun readCorrections(): Map<String, Correction> {
        correctionsCache?.let { return it }
        synchronized(correctionsLock) {
            correctionsCache?.let { return it }
            return runCatching {
                prefs.getString(KEY_CORRECTIONS, null)?.let { json.decodeFromString(correctionSerializer, it) }
            }.getOrNull().orEmpty().also { correctionsCache = it }
        }
    }

    private fun correctionFor(pkg: String, raw: String): ScrobbleMatch? = readCorrections()[correctionKey(pkg, raw)]?.toMatch()

    /** Ce a citit AK Scrobbler (aplicația + textul) pentru ultima vizionare potrivită la [titleKey]. */
    fun lastRawFor(titleKey: String): Pair<String, String>? {
        ensureLoaded()
        return _log.value.firstOrNull { e ->
            e.itemKey != null && (e.itemKey == titleKey || e.itemKey.startsWith("$titleKey:")) && e.raw.isNotBlank() && e.raw != "(fără titlu)"
        }?.let { it.pkg to it.raw }
    }

    /** De acum, același text din aceeași aplicație înseamnă [media] (alegerea ta, nu ghicitul automat). */
    fun rememberCorrection(pkg: String, raw: String, media: MediaRef, runtimeMs: Long? = null) {
        synchronized(correctionsLock) {
            val map = readCorrections().toMutableMap()
            map[correctionKey(pkg, raw)] = Correction(
                media.type.name, media.ids.tmdb, media.ids.imdb, media.title, media.year,
                media.season, media.episode, media.episodeTitle, runtimeMs,
            )
            val immutable = map.toMap()
            correctionsCache = immutable
            prefs.edit().putString(KEY_CORRECTIONS, json.encodeToString(correctionSerializer, immutable)).apply()
        }
        ro.ak.vodunify.core.diagnostics.AppDiagLog.add("Titlu corectat de tine: „$raw” ($pkg) → ${media.title}" +
            (if (media.type == MediaType.EPISODE) " S${media.season}E${media.episode}" else media.year?.let { " ($it)" } ?: ""))
    }

    // ---------- Netflix: titlul din „Activitate de vizionare” ----------

    /**
     * Activitatea profilului Netflix: potrivim vizionările Netflix fără titlu după zi + minut și le
     * procesăm ca pe orice vizionare (minut salvat / văzut).
     */
    suspend fun applyNetflixRecent(result: NetflixRecentResult) {
        ensureLoaded()
        var matched = 0
        if (result.status == "ok") {
            val (pending, initialClaims) = mutex.withLock { readUnresolved() to readNetflixClaims().toMutableMap() }
            for (e in pending.filter { NetflixActivity.isNetflix(it.pkg) }.sortedBy { it.at }) {
                val item = NetflixActivity.match(e, result.items, initialClaims) ?: continue
                val bookmark = item.bookmark?.takeIf { it > 0 && e.estimated }?.times(1_000)
                val recovered = e.copy(
                    fields = NetflixActivity.fields(item),
                    durationMs = item.duration?.takeIf { it > 0 }?.times(1_000) ?: e.durationMs,
                    positionMs = bookmark ?: e.positionMs,
                    estimated = bookmark == null && e.estimated,
                )
                mutex.withLock {
                    if (e !in readUnresolved()) return@withLock
                    val r = process(recovered, fromQueue = true)
                    if (r == ScrobbleResult.SAVED || r == ScrobbleResult.WATCHED || r == ScrobbleResult.IGNORED || r == ScrobbleResult.TOO_SHORT) {
                        matched++
                        val key = NetflixActivity.viewedKey(item)
                        val claim = NetflixClaim(key, item.watchedAt ?: item.date, e.at, e.playId)
                        initialClaims[key] = claim
                        writeNetflixClaims(initialClaims)
                        writeUnresolved(readUnresolved().filterNot { unresolvedKey(it) == unresolvedKey(e) })
                    } else {
                        keepUnresolved(recovered)
                    }
                }
            }
        }
        val time = java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.ROOT).format(java.util.Date())
        val line = when (result.status) {
            "ok" -> "$time · ${result.items.size} titluri citite, $matched vizionări recunoscute"
            "not_logged_in" -> "$time · ${result.message ?: "neconectat"}"
            else -> "$time · eroare: ${result.message ?: "-"}"
        }
        ro.ak.vodunify.core.diagnostics.AppDiagLog.add("Netflix applyNetflixRecent: $line")
        if (result.status == "ok" && matched == 0 && result.items.isNotEmpty()) {
            val sampleItems = result.items.take(3).joinToString(" | ") { "${it.title}@${it.watchedAt}" }
            val sampleUnres = readUnresolved().filter { NetflixActivity.isNetflix(it.pkg) }.take(2).joinToString(" | ") { "at=${it.at},pos=${it.positionMs}" }
            ro.ak.vodunify.core.diagnostics.AppDiagLog.add("Netflix zero-match debug: items=[$sampleItems] pending=[$sampleUnres]")
        }
        mutex.withLock {
            prefs.edit().putString(KEY_NETFLIX_STATUS + result.route.ifBlank { "?" }, line).apply()
            _netflix.value = readNetflixStatus()
        }
    }

    private fun readNetflixStatus(): List<String> = listOfNotNull(prefs.getString(KEY_NETFLIX_STATUS + "RO", null))

    private fun readNetflixClaims(): Map<String, NetflixClaim> = runCatching {
        prefs.getString(KEY_NETFLIX_CLAIMS, null)?.let { json.decodeFromString(claimsSerializer, it) }
    }.getOrNull().orEmpty()

    private fun writeNetflixClaims(claims: Map<String, NetflixClaim>) {
        val trimmed = if (claims.size <= 100) claims else claims.entries.sortedBy { it.value.eventAt }.takeLast(100).associate { it.toPair() }
        prefs.edit().putString(KEY_NETFLIX_CLAIMS, json.encodeToString(claimsSerializer, trimmed)).apply()
    }

    private suspend fun knownPosition(media: MediaRef): Long? =
        trackingDao.resumeById("$LOCAL_SOURCE|${media.itemKey}")?.positionMs

    // ---------- Vizionări neidentificate încă ----------

    private fun readUnresolved(): List<ScrobbleEvent> {
        val now = nowMs()
        synchronized(unresolvedLock) {
            val loadedList = unresolvedCache ?: runCatching {
                prefs.getString(KEY_UNRESOLVED, null)?.let { json.decodeFromString(eventsSerializer, it) }
            }.getOrNull().orEmpty()
            val hasExpired = loadedList.any { now - it.at > UNRESOLVED_MAX_AGE_MS }
            val result = if (hasExpired) loadedList.filter { now - it.at <= UNRESOLVED_MAX_AGE_MS } else loadedList
            unresolvedCache = result
            if (hasExpired) {
                prefs.edit().putString(KEY_UNRESOLVED, json.encodeToString(eventsSerializer, result)).apply()
                _unresolved.value = result.size
            }
            return result
        }
    }

    private fun pruneExpiredWatchedKeys(now: Long = nowMs()) {
        val all = prefs.all
        if (all.isEmpty()) return
        val toRemove = ArrayList<String>()
        for ((key, value) in all) {
            if (key.startsWith("watched_") && key != KEY_WATCHED_PCT && !key.endsWith("_package") && value is Long) {
                if (now - value > WATCHED_KEY_MAX_AGE_MS) {
                    toRemove.add(key)
                    val pkgKey = "${key}_package"
                    if (all.containsKey(pkgKey)) {
                        toRemove.add(pkgKey)
                    }
                }
            }
        }
        if (toRemove.isNotEmpty()) {
            val editor = prefs.edit()
            toRemove.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private fun writeUnresolved(list: List<ScrobbleEvent>) {
        synchronized(unresolvedLock) {
            unresolvedCache = list
        }
        prefs.edit().putString(KEY_UNRESOLVED, json.encodeToString(eventsSerializer, list)).apply()
        _unresolved.value = list.size
    }

    private fun unresolvedKey(e: ScrobbleEvent) = e.playId.ifEmpty { "${e.pkg}|${e.at}" }

    /** Păstrăm ultimul eveniment al fiecărei vizionări neidentificate (cu minutul cel mai nou). */
    private fun keepUnresolved(event: ScrobbleEvent) {
        val key = unresolvedKey(event)
        val pending = readUnresolved()
        if (pending.any { unresolvedKey(it) == key && it.at > event.at }) return
        val list = pending.filterNot { unresolvedKey(it) == key } + event
        writeUnresolved(list.sortedBy { it.at }.takeLast(MAX_UNRESOLVED))
    }

    /** Vizionarea a fost recunoscută: evenimentul ei păstrat nu mai e nevoie. */
    private fun resolveSiblings(playId: String) {
        val list = readUnresolved()
        val left = list.filterNot { it.playId == playId }
        if (left.size != list.size) writeUnresolved(left)
    }

    /**
     * Reîncercăm, cel mult o dată la 30 de minute, vizionările păstrate care au un text de titlu
     * (TMDb poate fi fost indisponibil). Cele fără niciun titlu așteaptă alt eveniment al vizionării.
     */
    suspend fun retryUnresolved(force: Boolean = false) {
        if (!matcher.isConfigured) return
        ensureLoaded()
        val now = nowMs()
        if (!force) {
            val lastRetry = prefs.getLong(KEY_LAST_RETRY, 0L)
            if (now - lastRetry < RETRY_INTERVAL_MS) return
        }
        pruneExpiredWatchedKeys(now)
        val list = mutex.withLock { readUnresolved() }
        var transientFailure = false
        for (e in list.sortedByDescending { it.at }) {
            if (TitleParser.guesses(e.fields, e.app).isEmpty()) continue
            val retryNow = mutex.withLock {
                if (e !in readUnresolved()) return@withLock false
                val r = try {
                    process(e, fromQueue = true)
                } catch (_: IOException) {
                    transientFailure = true
                    return@withLock true
                } catch (http: TmdbHttpException) {
                    if (http.code == 429 || http.code >= 500) {
                        transientFailure = true
                        return@withLock true
                    }
                    throw http
                }
                if (r == ScrobbleResult.SAVED || r == ScrobbleResult.WATCHED || r == ScrobbleResult.IGNORED || r == ScrobbleResult.TOO_SHORT) {
                    writeUnresolved(readUnresolved().filterNot { unresolvedKey(it) == unresolvedKey(e) })
                }
                false
            }
            if (retryNow) break
        }
        // La erori trecătoare de rețea/rată, scurtăm pauza la 5 minute în loc de 30.
        val nextRetryMark = if (transientFailure) now - TimeUnit.MINUTES.toMillis(25) else now
        prefs.edit().putLong(KEY_LAST_RETRY, nextRetryMark).apply()
    }

    /** Importă o vizionare terminată adusă din Trakt (ex. DebridStream v4) direct în istoricul local. */
    suspend fun importTraktWatched(
        media: MediaRef,
        atMs: Long,
        pkg: String,
        appLabel: String,
    ): ScrobbleResult {
        ensureLoaded()
        if (!_enabled.value) return ScrobbleResult.DISABLED
        if (media.type == MediaType.SHOW) return ScrobbleResult.IGNORED
        val duration = runCatching { matcher.runtimeFor(media) }.getOrNull()
        return mutex.withLock {
            if (!_enabled.value) return@withLock ScrobbleResult.DISABLED
            rememberApp(media, pkg)
            markWatchedLocally(media, atMs, pkg)
            val synthetic = ScrobbleEvent(
                pkg = pkg,
                app = appLabel,
                reason = "trakt",
                state = "stopped",
                positionMs = duration ?: 0L,
                durationMs = duration ?: -1L,
                at = atMs,
                fields = mapOf("title_source" to "trakt"),
            )
            appendLog(entry(synthetic, "Trakt (văzut)", media, duration, ScrobbleResult.WATCHED, duration ?: 0L, fromQueue = false))
            recordProof(synthetic, fromServiceCode = false, media = media)
            ScrobbleResult.WATCHED
        }
    }

    /** Importă o poziție de pauză adusă din Trakt (ex. DebridStream v4) în „Continuă vizionarea” local. */
    suspend fun importTraktProgress(
        media: MediaRef,
        progress: Float,
        atMs: Long,
        pkg: String,
        appLabel: String,
    ): ScrobbleResult {
        ensureLoaded()
        if (!_enabled.value) return ScrobbleResult.DISABLED
        if (media.type == MediaType.SHOW) return ScrobbleResult.IGNORED
        val pct = progress.coerceIn(0f, 1f)
        if (ScrobbleRules.isFinished(pct, _watchedPercent.value / 100f)) {
            return importTraktWatched(media, atMs, pkg, appLabel)
        }
        val duration = runCatching { matcher.runtimeFor(media) }.getOrNull()
        val posMs = duration?.let { (it * pct).toLong().coerceAtLeast(1_000L) }
        return mutex.withLock {
            if (!_enabled.value) return@withLock ScrobbleResult.DISABLED
            if (trackingDao.hasWatchAtOrAfter(LOCAL_SOURCE, media.titleKey, media.season, media.episode, atMs)) {
                return@withLock ScrobbleResult.IGNORED
            }
            rememberApp(media, pkg)
            if (posMs != null && duration != null) {
                setManualPosition(media, posMs, duration, false, pkg, atMs)
            } else {
                trackingDao.upsertResumeIfNewer(
                    ResumePointEntity(
                        id = "$LOCAL_SOURCE|${media.itemKey}",
                        source = LOCAL_SOURCE,
                        ref = TrackingEntities.ref(media),
                        progress = pct,
                        updatedAt = atMs,
                        remoteId = null,
                        positionMs = null,
                        appPackage = pkg,
                    ),
                )
            }
            val synthetic = ScrobbleEvent(
                pkg = pkg,
                app = appLabel,
                reason = "trakt",
                state = "paused",
                positionMs = posMs ?: 0L,
                durationMs = duration ?: -1L,
                at = atMs,
                fields = mapOf("title_source" to "trakt"),
            )
            val pctLabel = (pct * 100f).toInt().coerceIn(0, 100)
            appendLog(entry(synthetic, "Trakt ($pctLabel%)", media, duration, ScrobbleResult.SAVED, posMs ?: 0L, fromQueue = false))
            recordProof(synthetic, fromServiceCode = false, media = media)
            ScrobbleResult.SAVED
        }
    }

    private suspend fun markWatchedLocally(media: MediaRef, at: Long, appPackage: String) {
        val key = "watched_${media.itemKey}"
        val packageKey = "${key}_package"
        val last = prefs.getLong(key, 0L)
        val lastPackage = prefs.getString(packageKey, null)
        val resumeId = "$LOCAL_SOURCE|${media.itemKey}"
        if (at < last) {
            trackingDao.deleteResumeByIdBefore(resumeId, at)
            return
        }
        val replay = trackingDao.resumeById(resumeId)?.updatedAt?.let { it > last && it <= at } == true
        val duplicate = kotlin.math.abs(at - last) < TimeUnit.HOURS.toMillis(6) &&
            (at <= last || (lastPackage == appPackage && !replay))
        if (duplicate && (at <= last ||
                trackingDao.hasWatchAtOrAfter(LOCAL_SOURCE, media.titleKey, media.season, media.episode, last))
        ) {
            trackingDao.deleteResumeByIdBefore(resumeId, at)
            return
        }
        val event = WatchEvent(media, Instant.ofEpochMilli(at), LOCAL_SOURCE)
        val history = TrackingEntities.history(event).copy(appPackage = appPackage, playbackAt = at)
        val watched = if (at >= last && media.type != MediaType.EPISODE) TrackingEntities.watched(event) else null
        if (trackingDao.completePlayback(resumeId, history, watched) && at >= last) {
            prefs.edit().putLong(key, at).putString(packageKey, appPackage).apply()
        }
    }

    private fun recordProof(event: ScrobbleEvent, fromServiceCode: Boolean, media: MediaRef) {
        val proof = AppProof(
            pkg = event.pkg,
            app = event.app,
            at = event.at,
            method = AppProof.method(event.fields["title_source"], fromServiceCode, event.estimated),
            title = label(media),
        )
        val current = _proofs.value[event.pkg]
        if (current != null) {
            if (proof.at < current.at) return
            if (current.method == proof.method && current.title == proof.title &&
                proof.at - current.at < TimeUnit.MINUTES.toMillis(10)
            ) return
        }
        val next = _proofs.value + (event.pkg to proof)
        _proofs.value = next
        prefs.edit().putString(KEY_PROOFS, json.encodeToString(proofSerializer, next)).apply()
    }

    private fun readProofs(): Map<String, AppProof> = runCatching {
        prefs.getString(KEY_PROOFS, null)?.let { json.decodeFromString(proofSerializer, it) }
    }.getOrNull().orEmpty()

    private fun label(media: MediaRef?): String? = media?.let {
        if (it.type == MediaType.EPISODE) {
            "${it.title} S${it.season}E${it.episode}" + (it.episodeTitle?.let { t -> " · $t" } ?: "")
        } else {
            it.title + (it.year?.let { y -> " ($y)" } ?: "")
        }
    }

    private fun entry(
        event: ScrobbleEvent,
        raw: String,
        media: MediaRef?,
        duration: Long?,
        result: ScrobbleResult,
        position: Long,
        fromQueue: Boolean,
    ) = ScrobbleLogEntry(
        at = event.at,
        app = event.app,
        pkg = event.pkg,
        reason = if (fromQueue) "${event.reason} (reîncercat)" else event.reason,
        raw = raw + if (event.estimated) " [minut estimat]" else "",
        matched = label(media),
        positionMs = position,
        durationMs = duration,
        result = result.wire,
        itemKey = media?.itemKey,
    )

    private fun appendLog(e: ScrobbleLogEntry) {
        writeLog((listOf(e) + _log.value).take(MAX_LOG))
    }

    /** În timpul redării păstrăm o singură linie „în redare” pentru titlul curent, actualizată. */
    private fun replaceLastTick(e: ScrobbleLogEntry) {
        val current = _log.value
        val first = current.firstOrNull()
        val rest = if (first != null && first.reason == "tick" && first.pkg == e.pkg && first.raw == e.raw) current.drop(1) else current
        writeLog((listOf(e) + rest).take(MAX_LOG))
    }

    private fun writeLog(list: List<ScrobbleLogEntry>) {
        _log.value = list
        if (batchingLog) {
            logDirty = true
        } else {
            prefs.edit().putString(SCROBBLE_LOG, json.encodeToString(logSerializer, list)).apply()
        }
    }

    private fun rememberApp(media: MediaRef, pkg: String) {
        if (pkg.isBlank()) return
        synchronized(appHistoryLock) {
            val map = appHistory ?: runCatching {
                prefs.getString(SCROBBLE_APP_HISTORY, null)?.let {
                    LinkedHashMap(json.decodeFromString(appHistorySerializer, it))
                }
            }.getOrNull() ?: LinkedHashMap()
            appHistory = map
            val changed = map[media.itemKey] != pkg || map[media.titleKey] != pkg
            map.remove(media.itemKey)
            map[media.itemKey] = pkg
            map.remove(media.titleKey)
            map[media.titleKey] = pkg
            while (map.size > MAX_APP_HISTORY) {
                val firstKey = map.keys.firstOrNull() ?: break
                map.remove(firstKey)
            }
            if (changed) {
                prefs.edit().putString(SCROBBLE_APP_HISTORY, json.encodeToString(appHistorySerializer, map)).apply()
            }
        }
    }

    private fun readLog(): List<ScrobbleLogEntry> = runCatching {
        prefs.getString(SCROBBLE_LOG, null)?.let { json.decodeFromString(logSerializer, it) }
    }.getOrNull().orEmpty()

    private fun ensureProcessedIds(): ArrayDeque<String> {
        processedIds?.let { return it }
        val loadedIds = runCatching {
            prefs.getString(KEY_PROCESSED_IDS, null)?.let { json.decodeFromString(processedIdsSerializer, it) }
        }.getOrNull().orEmpty()
        return ArrayDeque(loadedIds).also { processedIds = it }
    }

    private fun saveProcessedIds(ids: ArrayDeque<String>) {
        prefs.edit().putString(KEY_PROCESSED_IDS, json.encodeToString(processedIdsSerializer, ids.toList())).apply()
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_WATCHED_PCT = "watched_percent"
        const val KEY_UNRESOLVED = "unresolved"
        const val KEY_LAST_RETRY = "unresolved_last_retry"
        const val KEY_NETFLIX_STATUS = "netflix_status_"
        const val KEY_CORRECTIONS = "title_corrections"
        const val KEY_NETFLIX_CLAIMS = "netflix_claims"
        const val KEY_PROOFS = "proofs"
        const val KEY_PROCESSED_IDS = "processed_ids"
        const val MAX_UNRESOLVED = 2_000
        const val MAX_APP_HISTORY = 2_000
        const val MAX_PROCESSED_IDS = 500
        val RETRY_INTERVAL_MS = TimeUnit.MINUTES.toMillis(30)
        val UNRESOLVED_MAX_AGE_MS = TimeUnit.DAYS.toMillis(30)
        val WATCHED_KEY_MAX_AGE_MS = TimeUnit.DAYS.toMillis(14)
        val LOG_SUFFIX_RE = Regex("""\[[^\[\]]*]""")
        val eventsSerializer = ListSerializer(ScrobbleEvent.serializer())
        val claimsSerializer = MapSerializer(String.serializer(), NetflixClaim.serializer())
        const val MAX_LOG = 400
    }
}

/** O vizionare recunoscută dintr-o aplicație: dovada că metoda merge (vezi [ScrobbleRepository.proofs]). */
@Serializable
data class AppProof(
    val pkg: String,
    val app: String,
    val at: Long,
    val method: String,
    val title: String? = null,
) {

    companion object {
        fun method(titleSource: String?, fromServiceCode: Boolean, estimated: Boolean): String {
            val base = when {
                titleSource == "trakt" -> "Trakt (DebridStream)"
                titleSource == "netflix_activity" -> "Activitatea Netflix"
                fromServiceCode -> "Sesiune media + codul titlului din serviciu"
                titleSource == "screen" -> "Cititor de ecran"
                titleSource == "notification" -> "Notificare"
                else -> "Sesiune media"
            }
            return if (estimated) "$base, minut estimat" else base
        }
    }
}

private val PEACOCK_PROVIDERS = setOf(386, 387)
private val SKYSHOWTIME_PROVIDERS = setOf(1773)

/** SkyShowtime RO primește serialele cu luni după premieră (The Agency: 1.12.2024 → 10.02.2025 pe Sky). */
private const val SKY_LOOKBACK_DAYS = 400L
