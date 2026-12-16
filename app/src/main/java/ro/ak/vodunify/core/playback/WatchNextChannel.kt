package ro.ak.vodunify.core.playback

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.BaseColumns
import android.util.Log
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import ro.ak.vodunify.MainActivity
import ro.ak.vodunify.core.calendar.android.TodayChannel
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.mediaKey
import ro.ak.vodunify.ui.home.PersonalItem

data class WatchNextEntry(
    val internalProviderId: String,
    val targetItem: String,
    val mediaKey: String,
    val item: PersonalItem,
    val watchNextType: Int,
)

/**
 * Sincronizează rândul „Watch Next” (Continuă / Următorul) pe ecranul principal Android TV,
 * cu reconciliere completă (insert / update / delete pentru titlurile terminate sau scoase).
 */
@SuppressLint("WrongConstant", "RestrictedApi")
object WatchNextChannel {
    private const val TAG = "WatchNextChannel"
    private const val PREFS = "watch_next_channel"
    private const val KEY_PREFIX = "prog:"
    private const val PROVIDER_ID_PREFIX = "wn:"
    const val MAX_PROGRAMS = 15

    // Constante TvContractCompat.PreviewProgramColumns / WatchNextPrograms.
    private const val TYPE_MOVIE = 0
    private const val TYPE_TV_SERIES = 1
    private const val TYPE_TV_EPISODE = 3
    private const val ASPECT_RATIO_16_9 = 0
    private const val ASPECT_RATIO_2_3 = 4
    private const val COLUMN_INTERNAL_PROVIDER_ID = "internal_provider_id"
    const val WATCH_NEXT_TYPE_CONTINUE = TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE
    const val WATCH_NEXT_TYPE_NEXT = TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT

    private val syncLock = Any()

    fun isSupported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    /**
     * Construiește lista deduplicată (max [maxItems]) cu prioritate:
     * 1. Continuă vizionarea (filme + seriale, cele mai recente primele) -> [WATCH_NEXT_TYPE_CONTINUE]
     * 2. Următorul episod local -> [WATCH_NEXT_TYPE_NEXT]
     */
    fun buildEntries(
        continueMovies: List<PersonalItem>,
        continueShows: List<PersonalItem>,
        upNextShows: List<PersonalItem>,
        maxItems: Int = MAX_PROGRAMS,
    ): List<WatchNextEntry> {
        if (maxItems <= 0) return emptyList()
        val seenKeys = HashSet<String>()
        val result = ArrayList<WatchNextEntry>(maxItems)

        fun append(item: PersonalItem, watchNextType: Int) {
            if (result.size >= maxItems) return
            val tmdbId = item.tmdbId ?: return
            val mKey = mediaKey(item.kind, tmdbId)
            if (!seenKeys.add(mKey)) return
            val targetItem = targetItemFor(item.kind, tmdbId, item.season, item.episode)
            result += WatchNextEntry(
                internalProviderId = "$PROVIDER_ID_PREFIX$mKey",
                targetItem = targetItem,
                mediaKey = mKey,
                item = item,
                watchNextType = watchNextType,
            )
        }

        val continueItems = (continueMovies + continueShows)
            .sortedByDescending { it.watchedAt ?: 0L }
        for (item in continueItems) {
            append(item, WATCH_NEXT_TYPE_CONTINUE)
        }
        for (item in upNextShows) {
            append(item, WATCH_NEXT_TYPE_NEXT)
        }
        return result
    }

    internal fun targetItemFor(
        kind: TitleKind,
        tmdbId: Long,
        season: Int?,
        episode: Int?,
    ): String = when {
        kind == TitleKind.MOVIE -> "movie-$tmdbId"
        season != null && episode != null -> "episode-$tmdbId-$season-$episode"
        else -> "tv-$tmdbId"
    }

    fun buildLaunchIntent(context: Context, targetItem: String): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(TodayChannel.EXTRA_ITEM, targetItem)

    fun sync(context: Context, entries: List<WatchNextEntry>, enabled: Boolean) {
        if (!isSupported(context)) return
        synchronized(syncLock) {
            try {
                val helper = PreviewChannelHelper(context)
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val existing = loadTrackedPrograms(context, prefs)

                if (!enabled) {
                    existing.values.forEach { programId ->
                        deleteWatchNextProgram(context, programId)
                    }
                    clearTrackedPrograms(prefs)
                    return
                }

                val desiredIds = entries.mapTo(HashSet()) { it.internalProviderId }
                val updatedMap = LinkedHashMap<String, Long>()

                for ((providerId, programId) in existing) {
                    if (providerId !in desiredIds) {
                        deleteWatchNextProgram(context, programId)
                    }
                }

                for (entry in entries) {
                    val program = buildProgram(context, entry)
                    val existingId = existing[entry.internalProviderId]
                    if (existingId != null) {
                        val stillPresent = runCatching { helper.getWatchNextProgram(existingId) }.getOrNull() != null
                        if (stillPresent) {
                            val updated = runCatching {
                                helper.updateWatchNextProgram(program, existingId)
                            }.isSuccess
                            if (updated) {
                                updatedMap[entry.internalProviderId] = existingId
                                continue
                            }
                        }
                    }
                    val publishedId = runCatching { helper.publishWatchNextProgram(program) }
                        .onFailure { Log.w(TAG, "publishWatchNextProgram failed for ${entry.internalProviderId}", it) }
                        .getOrNull()
                    if (publishedId != null && publishedId > 0L) {
                        updatedMap[entry.internalProviderId] = publishedId
                    }
                }

                saveTrackedPrograms(prefs, updatedMap)
            } catch (e: SecurityException) {
                Log.w(TAG, "Watch Next permission unavailable", e)
            } catch (e: Exception) {
                Log.w(TAG, "Watch Next sync failed", e)
            }
        }
    }

    private fun buildProgram(context: Context, entry: WatchNextEntry): WatchNextProgram {
        val item = entry.item
        val type = when {
            item.kind == TitleKind.MOVIE -> TYPE_MOVIE
            item.season != null && item.episode != null -> TYPE_TV_EPISODE
            else -> TYPE_TV_SERIES
        }
        val builder = WatchNextProgram.Builder()
            .setType(type)
            .setWatchNextType(entry.watchNextType)
            .setTitle(item.title)
            .setInternalProviderId(entry.internalProviderId)
            .setLastEngagementTimeUtcMillis(item.watchedAt ?: System.currentTimeMillis())
            .setIntentUri(Uri.parse(buildLaunchIntent(context, entry.targetItem).toUri(Intent.URI_INTENT_SCHEME)))

        if (item.kind == TitleKind.TV) {
            item.season?.let { builder.setSeasonNumber(it) }
            item.episode?.let { builder.setEpisodeNumber(it) }
            val epTitle = item.episodeTitle?.takeIf { it.isNotBlank() } ?: item.episodeCode
            epTitle?.takeIf { it.isNotBlank() }?.let { builder.setEpisodeTitle(it) }
        }
        val description = item.subtitle?.takeIf { it.isNotBlank() } ?: item.overview.takeIf { it.isNotBlank() }
        description?.let { builder.setDescription(it) }

        val backdrop = item.backdropUrl?.replace("/w1280/", "/w780/")
        val poster = item.posterUrl
        when {
            backdrop != null -> builder.setPosterArtUri(Uri.parse(backdrop)).setPosterArtAspectRatio(ASPECT_RATIO_16_9)
            poster != null -> builder.setPosterArtUri(Uri.parse(poster)).setPosterArtAspectRatio(ASPECT_RATIO_2_3)
        }
        return builder.build()
    }

    private fun loadTrackedPrograms(context: Context, prefs: SharedPreferences): MutableMap<String, Long> {
        val result = LinkedHashMap<String, Long>()
        for ((key, value) in prefs.all) {
            if (!key.startsWith(KEY_PREFIX)) continue
            val providerId = key.removePrefix(KEY_PREFIX)
            val id = (value as? Number)?.toLong() ?: continue
            if (id > 0L) result[providerId] = id
        }
        // Fallback: interrogăm WatchNextPrograms.CONTENT_URI ca să recuperăm și intrările neînregistrate local.
        runCatching {
            context.contentResolver.query(
                TvContractCompat.WatchNextPrograms.CONTENT_URI,
                arrayOf(BaseColumns._ID, COLUMN_INTERNAL_PROVIDER_ID),
                null,
                null,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(BaseColumns._ID)
                val pidIdx = cursor.getColumnIndex(COLUMN_INTERNAL_PROVIDER_ID)
                if (idIdx >= 0 && pidIdx >= 0) {
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val pid = cursor.getString(pidIdx)
                        if (id > 0L && !pid.isNullOrBlank() && pid.startsWith(PROVIDER_ID_PREFIX)) {
                            result.putIfAbsent(pid, id)
                        }
                    }
                }
            }
        }
        return result
    }

    private fun deleteWatchNextProgram(context: Context, programId: Long) {
        runCatching {
            context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(programId), null, null)
        }.onFailure {
            Log.w(TAG, "deleteWatchNextProgram($programId) failed", it)
        }
    }

    private fun saveTrackedPrograms(prefs: SharedPreferences, map: Map<String, Long>) {
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith(KEY_PREFIX)) editor.remove(key)
        }
        for ((providerId, programId) in map) {
            editor.putLong("$KEY_PREFIX$providerId", programId)
        }
        editor.apply()
    }

    private fun clearTrackedPrograms(prefs: SharedPreferences) {
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith(KEY_PREFIX)) editor.remove(key)
        }
        editor.apply()
    }
}
