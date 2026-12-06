package ro.ak.vodunify.core.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ține minte ștergerile și timestamp-urile locale (marcat nevăzut, scos din Continuă / Lista mea,
 * marcări din Calendar) ca sincronizarea bidirecțională cu Google Drive să poată propaga și ștergerile,
 * nu doar adăugările.
 */
@Singleton
class SyncTombstoneStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    @Volatile private var state: TombstoneData = load()

    @Serializable
    data class TombstoneData(
        val historyDeletions: Map<String, Long> = emptyMap(),
        val resumeDeletions: Map<String, Long> = emptyMap(),
        val watchlistDeletions: Map<String, Long> = emptyMap(),
        val unhiddenTitles: Map<String, Long> = emptyMap(),
        val showMarks: Map<Int, SyncedCalendarMark> = emptyMap(),
        val movieMarks: Map<Int, SyncedCalendarMark> = emptyMap(),
        val calendarSettingsAt: Long = 0L,
        val serviceProfileAt: Long = 0L,
    )

    fun snapshot(): TombstoneData = state

    fun recordHistoryDeletion(scopeKey: String, at: Long = System.currentTimeMillis()) =
        recordHistoryDeletions(listOf(scopeKey), at)

    fun recordHistoryDeletions(scopeKeys: Collection<String>, at: Long = System.currentTimeMillis()) {
        if (scopeKeys.isEmpty()) return
        mutate { d ->
            val updated = d.historyDeletions.toMutableMap()
            scopeKeys.forEach { k -> updated[k] = maxOf(updated[k] ?: 0L, at) }
            d.copy(historyDeletions = updated)
        }
    }

    fun recordResumeDeletion(key: String, at: Long = System.currentTimeMillis()) {
        mutate { d ->
            val updated = d.resumeDeletions.toMutableMap()
            updated[key] = maxOf(updated[key] ?: 0L, at)
            d.copy(resumeDeletions = updated)
        }
    }

    fun recordWatchlistDeletion(mediaKey: String, at: Long = System.currentTimeMillis()) {
        mutate { d ->
            val updated = d.watchlistDeletions.toMutableMap()
            updated[mediaKey] = maxOf(updated[mediaKey] ?: 0L, at)
            d.copy(watchlistDeletions = updated)
        }
    }

    fun recordUnhiddenTitle(titleKey: String, at: Long = System.currentTimeMillis()) {
        mutate { d ->
            val updated = d.unhiddenTitles.toMutableMap()
            updated[titleKey] = maxOf(updated[titleKey] ?: 0L, at)
            d.copy(unhiddenTitles = updated)
        }
    }

    fun recordCalendarMarks(
        shows: Map<Int, SyncedCalendarMark>,
        movies: Map<Int, SyncedCalendarMark>,
        settingsAt: Long? = null,
    ) {
        mutate { d ->
            d.copy(
                showMarks = shows,
                movieMarks = movies,
                calendarSettingsAt = settingsAt?.let { maxOf(d.calendarSettingsAt, it) } ?: d.calendarSettingsAt,
            )
        }
    }

    fun recordCalendarSettingsChanged(at: Long = System.currentTimeMillis()) {
        mutate { d -> d.copy(calendarSettingsAt = maxOf(d.calendarSettingsAt, at)) }
    }

    fun recordServiceProfileChanged(at: Long = System.currentTimeMillis()) {
        mutate { d -> d.copy(serviceProfileAt = maxOf(d.serviceProfileAt, at)) }
    }

    fun replaceFromMerge(
        merged: SyncSnapshot,
        applyServiceProfileAt: Long? = null,
    ) {
        synchronized(lock) {
            val cal = merged.calendar
            val next = TombstoneData(
                historyDeletions = merged.historyDeletions,
                resumeDeletions = merged.resumeDeletions,
                watchlistDeletions = merged.watchlistDeletions,
                unhiddenTitles = merged.unhiddenTitles,
                showMarks = cal?.showMarks ?: state.showMarks,
                movieMarks = cal?.movieMarks ?: state.movieMarks,
                calendarSettingsAt = cal?.settingsUpdatedAt ?: state.calendarSettingsAt,
                serviceProfileAt = applyServiceProfileAt ?: merged.serviceProfile?.updatedAt ?: state.serviceProfileAt,
            )
            state = next
            save(next)
        }
    }

    private fun mutate(transform: (TombstoneData) -> TombstoneData) {
        synchronized(lock) {
            val next = transform(state)
            if (next != state) {
                state = next
                save(next)
            }
        }
    }

    private fun load(): TombstoneData =
        runCatching { prefs.getString(KEY_DATA, null)?.let { json.decodeFromString(TombstoneData.serializer(), it) } }
            .getOrNull() ?: TombstoneData()

    private fun save(data: TombstoneData) {
        prefs.edit().putString(KEY_DATA, json.encodeToString(TombstoneData.serializer(), data)).apply()
    }

    companion object {
        const val PREFS_NAME = "drive_sync_tombstones"
        private const val KEY_DATA = "data_json"
    }
}
