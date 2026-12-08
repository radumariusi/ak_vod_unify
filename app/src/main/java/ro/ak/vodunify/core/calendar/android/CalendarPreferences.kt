package ro.ak.vodunify.core.calendar.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import ro.ak.vodunify.core.calendar.model.CalendarSettings
import ro.ak.vodunify.core.calendar.model.Region
import ro.ak.vodunify.core.calendar.model.SavedShow
import ro.ak.vodunify.core.calendar.model.StreamingApp
import ro.ak.vodunify.core.calendar.model.StreamingCatalog
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.sync.CalendarMarkState
import ro.ak.vodunify.core.sync.SyncTombstoneStore
import ro.ak.vodunify.core.sync.SyncedCalendarMark
import ro.ak.vodunify.core.sync.SyncedCalendarState
import javax.inject.Inject
import javax.inject.Singleton

private val Context.calendarStore: DataStore<Preferences> by preferencesDataStore(name = "calendar_settings")

/**
 * Setările Calendarului (aplicațiile tale și țara lor, praguri, categorii, urmărite/ascunse,
 * notificări), salvate ca JSON în DataStore. La prima pornire, aplicațiile de streaming
 * instalate pe dispozitiv sunt bifate automat, cu piața din Setări → Redare.
 */
@Singleton
class CalendarPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playback: PlaybackPreferences,
    private val tombstones: SyncTombstoneStore,
) {
    private val store = context.calendarStore
    private val key = stringPreferencesKey("settings_json")

    val settings: Flow<CalendarSettings> = store.data
        .map { prefs -> prefs[key]?.let(::decode) }
        .map { it ?: firstRunDefaults() }
        .distinctUntilChanged()

    suspend fun update(transform: (CalendarSettings) -> CalendarSettings) {
        val current = settings.first()
        val next = transform(current).normalized()
        val now = System.currentTimeMillis()
        val marks = tombstones.snapshot()
        val nextShowMarks = diffMarks(
            currentFollowed = current.followedShows,
            currentHidden = current.hiddenShows,
            nextFollowed = next.followedShows,
            nextHidden = next.hiddenShows,
            existing = marks.showMarks,
            at = now,
        )
        val nextMovieMarks = diffMarks(
            currentFollowed = current.followedMovies,
            currentHidden = current.hiddenMovies,
            nextFollowed = next.followedMovies,
            nextHidden = next.hiddenMovies,
            existing = marks.movieMarks,
            at = now,
        )
        val settingsChanged = current.thresholds != next.thresholds ||
            current.movieThresholds != next.movieThresholds ||
            current.hiddenCategories != next.hiddenCategories ||
            current.onlyInstalledApps != next.onlyInstalledApps ||
            current.movieKinds != next.movieKinds
        tombstones.recordCalendarMarks(
            shows = nextShowMarks,
            movies = nextMovieMarks,
            settingsAt = if (settingsChanged) now else null,
        )
        store.edit { it[key] = encode(next) }
    }

    suspend fun toSyncedState(): SyncedCalendarState {
        val s = settings.first()
        val t = tombstones.snapshot()
        val showMarks = materializeMarks(s.followedShows, s.hiddenShows, t.showMarks)
        val movieMarks = materializeMarks(s.followedMovies, s.hiddenMovies, t.movieMarks)
        return SyncedCalendarState(
            settingsUpdatedAt = t.calendarSettingsAt,
            thresholds = s.thresholds,
            movieThresholds = s.movieThresholds,
            hiddenCategories = s.hiddenCategories,
            onlyInstalledApps = s.onlyInstalledApps,
            movieKinds = s.movieKinds,
            showMarks = showMarks,
            movieMarks = movieMarks,
        )
    }

    suspend fun applySynced(synced: SyncedCalendarState) {
        val current = settings.first()
        val followedShows = synced.showMarks.values.filter { it.state == CalendarMarkState.FOLLOWED }.map { it.toSavedShow() }
        val hiddenShows = synced.showMarks.values.filter { it.state == CalendarMarkState.HIDDEN }.map { it.toSavedShow() }
        val followedMovies = synced.movieMarks.values.filter { it.state == CalendarMarkState.FOLLOWED }.map { it.toSavedShow() }
        val hiddenMovies = synced.movieMarks.values.filter { it.state == CalendarMarkState.HIDDEN }.map { it.toSavedShow() }
        val applyGeneral = synced.settingsUpdatedAt >= tombstones.snapshot().calendarSettingsAt
        val next = current.copy(
            thresholds = if (applyGeneral) synced.thresholds else current.thresholds,
            movieThresholds = if (applyGeneral) synced.movieThresholds else current.movieThresholds,
            hiddenCategories = if (applyGeneral) synced.hiddenCategories else current.hiddenCategories,
            onlyInstalledApps = if (applyGeneral) synced.onlyInstalledApps else current.onlyInstalledApps,
            movieKinds = if (applyGeneral) synced.movieKinds else current.movieKinds,
            followedShows = followedShows,
            hiddenShows = hiddenShows,
            followedMovies = followedMovies,
            hiddenMovies = hiddenMovies,
        ).normalized()
        if (next != current) {
            store.edit { it[key] = encode(next) }
        }
    }

    private fun materializeMarks(
        followed: List<SavedShow>,
        hidden: List<SavedShow>,
        existing: Map<Int, SyncedCalendarMark>,
    ): Map<Int, SyncedCalendarMark> {
        val out = existing.toMutableMap()
        followed.forEach { s ->
            val prev = out[s.id]
            if (prev == null || prev.state != CalendarMarkState.FOLLOWED) {
                out[s.id] = SyncedCalendarMark(s.id, s.name, CalendarMarkState.FOLLOWED, prev?.updatedAt ?: 1L)
            }
        }
        hidden.forEach { s ->
            val prev = out[s.id]
            if (prev == null || prev.state != CalendarMarkState.HIDDEN) {
                out[s.id] = SyncedCalendarMark(s.id, s.name, CalendarMarkState.HIDDEN, prev?.updatedAt ?: 1L)
            }
        }
        return out
    }

    private fun diffMarks(
        currentFollowed: List<SavedShow>,
        currentHidden: List<SavedShow>,
        nextFollowed: List<SavedShow>,
        nextHidden: List<SavedShow>,
        existing: Map<Int, SyncedCalendarMark>,
        at: Long,
    ): Map<Int, SyncedCalendarMark> {
        val out = existing.toMutableMap()
        val prevF = currentFollowed.associateBy { it.id }
        val prevH = currentHidden.associateBy { it.id }
        val nextF = nextFollowed.associateBy { it.id }
        val nextH = nextHidden.associateBy { it.id }
        (prevF.keys + prevH.keys + nextF.keys + nextH.keys).forEach { id ->
            val wasF = id in prevF
            val wasH = id in prevH
            val isF = id in nextF
            val isH = id in nextH
            when {
                isF && !wasF -> out[id] = SyncedCalendarMark(id, nextF.getValue(id).name, CalendarMarkState.FOLLOWED, at)
                isH && !wasH -> out[id] = SyncedCalendarMark(id, nextH.getValue(id).name, CalendarMarkState.HIDDEN, at)
                !isF && !isH && (wasF || wasH) -> {
                    val name = (prevF[id] ?: prevH[id])?.name.orEmpty()
                    out[id] = SyncedCalendarMark(id, name, CalendarMarkState.NONE, at)
                }
            }
        }
        return out
    }

    private fun decode(raw: String): CalendarSettings? =
        runCatching { json.decodeFromString(CalendarSettings.serializer(), raw).normalized() }.getOrNull()

    /** Listele din Trakt / SIMKL se completează la rulare, nu se salvează. */
    private fun encode(s: CalendarSettings): String =
        json.encodeToString(CalendarSettings.serializer(), s.copy(trackedShows = emptyList(), trackedMovies = emptyList()))

    private suspend fun firstRunDefaults(): CalendarSettings {
        val region = if (playback.settings.first().playbackMarket == Market.US) Region.US else Region.RO
        val installed = withContext(Dispatchers.IO) { runCatching { detectInstalled(context) }.getOrDefault(emptySet()) }
        return installed.fold(CalendarSettings()) { s, app ->
            s.updateApp(app.id) { it.copy(installed = true, region = region) }
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
        private val APP_NAME_NON_ALNUM = Regex("[^a-z0-9+]")

        /** Aplicațiile din catalogul Calendarului găsite pe dispozitiv (după pachet sau după nume). */
        fun detectInstalled(context: Context): Set<StreamingApp> {
            val pm = context.packageManager
            val launchables = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER).flatMap { category ->
                val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            }.filter { it.first != context.packageName }.distinct()
            val packages = launchables.map { it.first }.toSet()
            fun norm(s: String) = s.lowercase().replace(APP_NAME_NON_ALNUM, "")
            return StreamingCatalog.all.filter { app ->
                app.androidTvPackages.any { it in packages } ||
                    (app.launcherNames + app.name).map(::norm).filter { it.isNotBlank() }.any { name ->
                        launchables.any { (_, label) -> norm(label) == name || norm(label).startsWith(name) }
                    }
            }.toSet()
        }
    }
}
