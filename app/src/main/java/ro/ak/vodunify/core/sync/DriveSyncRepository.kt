package ro.ak.vodunify.core.sync

import android.content.Context
import android.content.Intent
import androidx.room.invalidationTrackerFlow
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import ro.ak.vodunify.core.backup.BackupRepository
import ro.ak.vodunify.core.backup.DriveClient
import ro.ak.vodunify.core.backup.GoogleAuth
import ro.ak.vodunify.core.calendar.android.CalendarPreferences
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.db.TrackingDao
import ro.ak.vodunify.core.db.VodDatabase
import ro.ak.vodunify.core.device.DeviceInfo
import ro.ak.vodunify.core.playback.AppRegistry
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.tracking.HiddenTitles
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sincronizare bidirecțională TV ↔ Telefon prin Google Drive (`ak-vod-unify-sync.json`):
 * îmbină automat istoricul, punctele de reluare, Lista mea, Calendarul și profilul de servicii/etichete
 * de pe TV, fără restart de aplicație și fără să suprascrie modificările recente de pe celălalt dispozitiv.
 */
@Singleton
class DriveSyncRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val auth: GoogleAuth,
    private val drive: DriveClient,
    private val db: VodDatabase,
    private val dao: TrackingDao,
    private val hidden: HiddenTitles,
    private val tombstones: SyncTombstoneStore,
    private val calendarPrefs: CalendarPreferences,
    private val playbackPrefs: PlaybackPreferences,
    private val resolver: TargetResolver,
    private val serviceProfileStore: SyncedServiceProfileStore,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
    private val isTv: Boolean by lazy { DeviceInfo.isTv(context) }
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(prefs.getString(KEY_STATUS, null))
    val status: StateFlow<String?> = _status.asStateFlow()

    private val _auto = MutableStateFlow(prefs.getBoolean(KEY_AUTO, true))
    val auto: StateFlow<Boolean> = _auto.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    @Volatile private var lastSyncAt = prefs.getLong(KEY_LAST_SYNC_AT, 0L)
    @Volatile private var applyingRemote = false
    @Volatile private var lastRemoteAppliedAt = 0L
    @Volatile private var autoJob: Job? = null

    fun setAuto(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO, value).apply()
        _auto.value = value
        schedule(context, value && auth.connected.value)
    }

    fun onConnected() {
        schedule(context, _auto.value && auth.connected.value)
        scope.launch { runCatching { syncNow() } }
    }

    fun onDisconnected() {
        schedule(context, false)
    }

    fun onForeground() {
        if (!auth.connected.value || !_auto.value) return
        scope.launch { runCatching { syncIfStale(FOREGROUND_STALE_MS) } }
    }

    /** Pornește observarea modificărilor locale ca schimbările noi să urce automat în Drive. */
    @OptIn(FlowPreview::class)
    fun startAutoSync() {
        schedule(context, _auto.value && auth.connected.value)
        if (autoJob != null) return
        autoJob = scope.launch {
            merge(
                db.invalidationTrackerFlow("resume_points", "watch_events", "watched_titles", "watchlist").drop(1),
                hidden.all.drop(1),
                calendarPrefs.settings.drop(1),
                playbackPrefs.settings.drop(1),
                UiPrefs.posterBadges.drop(1),
                UiPrefs.homeRows.drop(1),
                AppRegistry.version.drop(1),
            ).debounce(AUTO_SYNC_DEBOUNCE_MS).collect {
                if (applyingRemote || System.currentTimeMillis() - lastRemoteAppliedAt < 3_500L) return@collect
                if (auth.connected.value && _auto.value) {
                    runCatching { syncNow() }
                }
            }
        }
    }

    suspend fun syncIfStale(minIntervalMs: Long = FOREGROUND_STALE_MS) {
        if (!auth.connected.value) return
        val now = System.currentTimeMillis()
        if (now - lastSyncAt < minIntervalMs) return
        syncNow()
    }

    suspend fun syncNow(): SyncSnapshot = mutex.withLock {
        if (!auth.connected.value) throw IllegalStateException("Google Drive nu e conectat")
        _busy.value = true
        try {
            val now = System.currentTimeMillis()
            val local = withContext(Dispatchers.IO) { buildLocalSnapshot(now) }
            val folder = drive.folderId()
            val existing = drive.findFile(folder, DriveClient.SYNC_FILE)
            val remote = existing?.let { f ->
                runCatching {
                    val raw = drive.downloadText(f.id)
                    if (raw.isBlank()) SyncSnapshot() else json.decodeFromString(SyncSnapshot.serializer(), raw)
                }.getOrElse { SyncSnapshot() }
            } ?: SyncSnapshot()

            val outcome = SyncMerge.merge(local, remote, now)
            if (outcome.localNeedsUpdate) {
                withContext(Dispatchers.IO) { applyMergedLocally(outcome.merged) }
            }
            if (outcome.remoteNeedsUpload) {
                val payload = json.encodeToString(SyncSnapshot.serializer(), outcome.merged)
                drive.uploadText(folder, existing?.id, DriveClient.SYNC_FILE, payload)
            }
            lastSyncAt = System.currentTimeMillis()
            prefs.edit().putLong(KEY_LAST_SYNC_AT, lastSyncAt).apply()
            val summary = when {
                outcome.localNeedsUpdate && outcome.remoteNeedsUpload -> "sincronizat (îmbinat)"
                outcome.localNeedsUpdate -> "actualizat de pe alt dispozitiv"
                outcome.remoteNeedsUpload -> "trimis în Drive"
                else -> "la zi"
            }
            note(summary)
            outcome.merged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            note("eroare sync: ${e.message ?: e.javaClass.simpleName}")
            throw e
        } finally {
            _busy.value = false
        }
    }

    private suspend fun buildLocalSnapshot(now: Long): SyncSnapshot {
        fun <T> List<T>.visible(source: (T) -> String): List<T> =
            if (ExternalTrackers.ENABLED) this else filter { ExternalTrackers.isVisible(source(it)) }

        val history = dao.allHistory().visible { it.source }.map(SyncedWatchEvent::from)
        val watched = dao.watchedTitles().visible { it.source }.map(SyncedWatchedTitle::from)
        val resumes = dao.readResume().visible { it.source }.map(SyncedResumePoint::from)
        val watchlist = dao.watchlist().visible { it.source }.map(SyncedWatchlistItem::from)
        val tomb = tombstones.snapshot()
        val cal = calendarPrefs.toSyncedState()
        val profile = if (isTv) buildTvServiceProfile(now, tomb.serviceProfileAt) else serviceProfileStore.profile.value
        val homeRows = UiPrefs.homeRows.value

        return SyncSnapshot(
            version = SyncSnapshot.CURRENT_VERSION,
            updatedAt = maxOf(tomb.calendarSettingsAt, tomb.serviceProfileAt, homeRows.updatedAt),
            history = history,
            watchedTitles = watched,
            resumes = resumes,
            watchlist = watchlist,
            hiddenTitles = hidden.all.value,
            unhiddenTitles = tomb.unhiddenTitles,
            historyDeletions = tomb.historyDeletions,
            resumeDeletions = tomb.resumeDeletions,
            watchlistDeletions = tomb.watchlistDeletions,
            calendar = cal,
            serviceProfile = profile,
            homeRows = homeRows,
        )
    }

    private suspend fun buildTvServiceProfile(now: Long, recordedAt: Long): SyncedServiceProfile {
        val installed = resolver.installedApps(includeServicesWithoutLauncher = true)
        val playback = playbackPrefs.settings.first()
        val badges = SyncedPosterBadges.from(UiPrefs.posterBadges.value)
        val services = StreamingService.owned(installed.keys).mapNotNull { svc ->
            val app = TargetApp.byId(svc.appId) ?: return@mapNotNull null
            val inst = installed[app] ?: return@mapNotNull null
            SyncedServiceApp(
                serviceId = svc.id,
                appId = app.id,
                packageName = inst.packageName,
                displayName = svc.displayName,
                customProviderId = if (svc.isCustom) AppRegistry.customProvider(svc.id) else null,
            )
        }
        val content = SyncedServiceProfile(
            updatedAt = 0L,
            fromTv = true,
            services = services.sortedBy { it.serviceId ?: it.appId },
            playbackMarket = playback.playbackMarket,
            serviceMarkets = playback.serviceMarkets.mapKeys { it.key }.toSortedMap(),
            preferredApps = playback.preferredApps.toSortedMap(),
            defaultPlayer = playback.defaultPlayer,
            posterBadges = badges,
        )
        val hash = json.encodeToString(SyncedServiceProfile.serializer(), content).hashCode().toString()
        val prevHash = prefs.getString(KEY_TV_PROFILE_HASH, null)
        val at = if (prevHash != hash || recordedAt == 0L) {
            prefs.edit().putString(KEY_TV_PROFILE_HASH, hash).apply()
            tombstones.recordServiceProfileChanged(now)
            now
        } else {
            recordedAt
        }
        return content.copy(updatedAt = at)
    }

    private suspend fun applyMergedLocally(merged: SyncSnapshot) {
        applyingRemote = true
        try {
            val protectedSources = if (ExternalTrackers.ENABLED) emptyList() else ExternalTrackers.SOURCES.toList()
            dao.applySyncSnapshot(
                protectedSources = protectedSources,
                history = merged.history.map { it.toEntity() },
                watched = merged.watchedTitles.map { it.toEntity() },
                resumes = merged.resumes.map { it.toEntity() },
                watchlist = merged.watchlist.map { it.toEntity() },
            )
            hidden.replaceAll(merged.hiddenTitles)
            merged.calendar?.let { calendarPrefs.applySynced(it) }
            merged.homeRows?.let { UiPrefs.applyHomeRows(it) }
            if (!isTv && merged.serviceProfile != null) {
                serviceProfileStore.updateFromSync(merged.serviceProfile)
                if (serviceProfileStore.useTvProfile.value) {
                    val p = merged.serviceProfile
                    playbackPrefs.applySyncedProfile(p.playbackMarket, p.serviceMarkets, p.preferredApps, p.defaultPlayer)
                    p.posterBadges?.let { UiPrefs.applyPosterBadges(it.toSettings()) }
                    serviceProfileStore.syncCustomServicesToRegistry()
                }
            }
            tombstones.replaceFromMerge(merged)
            lastRemoteAppliedAt = System.currentTimeMillis()
        } finally {
            applyingRemote = false
        }
    }

    private fun note(text: String) {
        val line = SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(Date()) + " · " + text
        prefs.edit().putString(KEY_STATUS, line).apply()
        _status.value = line
    }

    companion object {
        const val PREFS_NAME = "drive_sync_prefs"
        private const val KEY_STATUS = "sync_status"
        private const val KEY_AUTO = "sync_auto"
        private const val KEY_LAST_SYNC_AT = "sync_last_at"
        private const val KEY_TV_PROFILE_HASH = "tv_profile_hash"
        private const val WORK = "drive_sync_periodic"
        private const val AUTO_SYNC_DEBOUNCE_MS = 15_000L
        private const val FOREGROUND_STALE_MS = 60_000L

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK)
                return
            }
            val request = PeriodicWorkRequestBuilder<DriveSyncWorker>(2, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(15, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DriveSyncEntryPoint {
    fun driveSync(): DriveSyncRepository
}

/** Sincronizare periodică în fundal între dispozitive, când există rețea. */
class DriveSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repo = EntryPointAccessors.fromApplication(applicationContext, DriveSyncEntryPoint::class.java).driveSync()
        if (!repo.auto.value) return Result.success()
        return try {
            repo.syncIfStale(minIntervalMs = TimeUnit.MINUTES.toMillis(5))
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }
}
