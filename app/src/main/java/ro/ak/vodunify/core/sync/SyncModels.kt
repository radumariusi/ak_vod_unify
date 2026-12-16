package ro.ak.vodunify.core.sync

import kotlinx.serialization.Serializable
import ro.ak.vodunify.core.calendar.model.ContentFilter
import ro.ak.vodunify.core.calendar.model.DefaultMovieThresholds
import ro.ak.vodunify.core.calendar.model.MovieReleaseKind
import ro.ak.vodunify.core.calendar.model.QualityThresholds
import ro.ak.vodunify.core.calendar.model.SavedShow
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.db.WatchEventEntity
import ro.ak.vodunify.core.db.WatchedTitleEntity
import ro.ak.vodunify.core.db.WatchlistEntity
import ro.ak.vodunify.core.playback.BadgePriority
import ro.ak.vodunify.core.playback.PosterBadgeMode
import ro.ak.vodunify.core.playback.PosterBadgePolicy
import ro.ak.vodunify.core.playback.PosterBadgeSettings
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.core.prefs.HomeRowsConfig
import ro.ak.vodunify.core.prefs.Market

@Serializable
data class SyncSnapshot(
    val version: Int = CURRENT_VERSION,
    val updatedAt: Long = 0L,
    val history: List<SyncedWatchEvent> = emptyList(),
    val watchedTitles: List<SyncedWatchedTitle> = emptyList(),
    val resumes: List<SyncedResumePoint> = emptyList(),
    val watchlist: List<SyncedWatchlistItem> = emptyList(),
    val hiddenTitles: Map<String, Long> = emptyMap(),
    val unhiddenTitles: Map<String, Long> = emptyMap(),
    val historyDeletions: Map<String, Long> = emptyMap(),
    val resumeDeletions: Map<String, Long> = emptyMap(),
    val watchlistDeletions: Map<String, Long> = emptyMap(),
    val calendar: SyncedCalendarState? = null,
    val serviceProfile: SyncedServiceProfile? = null,
    val homeRows: HomeRowsConfig? = null,
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

@Serializable
data class SyncedRef(
    val mediaKey: String,
    val type: String,
    val title: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val tmdbId: Long? = null,
    val imdbId: String? = null,
    val traktId: Long? = null,
    val tvdbId: Long? = null,
    val simklId: Long? = null,
) {
    fun toEntity() = TrackedRef(
        mediaKey = mediaKey,
        type = type,
        title = title,
        year = year,
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        tmdbId = tmdbId,
        imdbId = imdbId,
        traktId = traktId,
        tvdbId = tvdbId,
        simklId = simklId,
    )

    companion object {
        fun from(r: TrackedRef) = SyncedRef(
            mediaKey = r.mediaKey,
            type = r.type,
            title = r.title,
            year = r.year,
            season = r.season,
            episode = r.episode,
            episodeTitle = r.episodeTitle,
            tmdbId = r.tmdbId,
            imdbId = r.imdbId,
            traktId = r.traktId,
            tvdbId = r.tvdbId,
            simklId = r.simklId,
        )
    }
}

@Serializable
data class SyncedWatchEvent(
    val id: String,
    val source: String,
    val ref: SyncedRef,
    val watchedAt: Long,
    val appPackage: String? = null,
    val playbackAt: Long? = null,
) {
    fun toEntity() = WatchEventEntity(
        id = id,
        source = source,
        ref = ref.toEntity(),
        watchedAt = watchedAt,
        appPackage = appPackage,
        playbackAt = playbackAt,
    )

    companion object {
        fun from(e: WatchEventEntity) = SyncedWatchEvent(
            id = e.id,
            source = e.source,
            ref = SyncedRef.from(e.ref),
            watchedAt = e.watchedAt,
            appPackage = e.appPackage,
            playbackAt = e.playbackAt,
        )
    }
}

@Serializable
data class SyncedWatchedTitle(
    val id: String,
    val source: String,
    val ref: SyncedRef,
    val lastWatchedAt: Long,
) {
    fun toEntity() = WatchedTitleEntity(
        id = id,
        source = source,
        ref = ref.toEntity(),
        lastWatchedAt = lastWatchedAt,
    )

    companion object {
        fun from(e: WatchedTitleEntity) = SyncedWatchedTitle(
            id = e.id,
            source = e.source,
            ref = SyncedRef.from(e.ref),
            lastWatchedAt = e.lastWatchedAt,
        )
    }
}

@Serializable
data class SyncedResumePoint(
    val id: String,
    val source: String,
    val ref: SyncedRef,
    val progress: Float? = null,
    val updatedAt: Long,
    val remoteId: Long? = null,
    val positionMs: Long? = null,
    val appPackage: String? = null,
) {
    fun toEntity() = ResumePointEntity(
        id = id,
        source = source,
        ref = ref.toEntity(),
        progress = progress,
        updatedAt = updatedAt,
        remoteId = remoteId,
        positionMs = positionMs,
        appPackage = appPackage,
    )

    companion object {
        fun from(e: ResumePointEntity) = SyncedResumePoint(
            id = e.id,
            source = e.source,
            ref = SyncedRef.from(e.ref),
            progress = e.progress,
            updatedAt = e.updatedAt,
            remoteId = e.remoteId,
            positionMs = e.positionMs,
            appPackage = e.appPackage,
        )
    }
}

@Serializable
data class SyncedWatchlistItem(
    val id: String,
    val source: String,
    val ref: SyncedRef,
    val listedAt: Long,
) {
    fun toEntity() = WatchlistEntity(
        id = id,
        source = source,
        ref = ref.toEntity(),
        listedAt = listedAt,
    )

    companion object {
        fun from(e: WatchlistEntity) = SyncedWatchlistItem(
            id = e.id,
            source = e.source,
            ref = SyncedRef.from(e.ref),
            listedAt = e.listedAt,
        )
    }
}

@Serializable
enum class CalendarMarkState { FOLLOWED, HIDDEN, NONE }

@Serializable
data class SyncedCalendarMark(
    val id: Int,
    val name: String,
    val state: CalendarMarkState,
    val updatedAt: Long,
) {
    fun toSavedShow() = SavedShow(id, name)
}

@Serializable
data class SyncedCalendarState(
    val settingsUpdatedAt: Long = 0L,
    val thresholds: QualityThresholds = QualityThresholds(),
    val movieThresholds: QualityThresholds = DefaultMovieThresholds,
    val hiddenCategories: Set<ContentFilter> = ContentFilter.defaultHidden,
    val onlyInstalledApps: Boolean = false,
    val movieKinds: Set<MovieReleaseKind> = MovieReleaseKind.entries.toSet(),
    val showMarks: Map<Int, SyncedCalendarMark> = emptyMap(),
    val movieMarks: Map<Int, SyncedCalendarMark> = emptyMap(),
)

@Serializable
data class SyncedServiceApp(
    val serviceId: String? = null,
    val appId: String,
    val packageName: String,
    val displayName: String,
    val customProviderId: Int? = null,
)

@Serializable
data class SyncedBadgePolicy(
    val mode: PosterBadgeMode,
    val priorities: List<BadgePriority>,
)

@Serializable
data class SyncedPosterBadges(
    val policies: Map<PosterStage, SyncedBadgePolicy> = emptyMap(),
    val serviceOrder: List<String> = PosterBadgeSettings.defaultServiceOrder,
) {
    fun toSettings() = PosterBadgeSettings(
        policies = policies.mapValues { (_, p) -> PosterBadgePolicy(p.mode, p.priorities) },
        serviceOrder = serviceOrder,
    )

    companion object {
        fun from(settings: PosterBadgeSettings) = SyncedPosterBadges(
            policies = PosterStage.entries.associateWith { stage ->
                val p = settings.policy(stage)
                SyncedBadgePolicy(p.mode, p.priorities)
            },
            serviceOrder = settings.serviceOrder,
        )
    }
}

@Serializable
data class SyncedServiceProfile(
    val updatedAt: Long = 0L,
    val fromTv: Boolean = false,
    val services: List<SyncedServiceApp> = emptyList(),
    val playbackMarket: Market = Market.RO,
    val serviceMarkets: Map<String, Market> = emptyMap(),
    val preferredApps: Map<String, String> = emptyMap(),
    val defaultPlayer: String? = null,
    val posterBadges: SyncedPosterBadges? = null,
)
