package ro.ak.vodunify.core.sync

import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.connector.seasonTrackingKey
import ro.ak.vodunify.core.prefs.HomeRowsConfig
import java.util.concurrent.TimeUnit

data class SyncMergeOutcome(
    val merged: SyncSnapshot,
    val localNeedsUpdate: Boolean,
    val remoteNeedsUpload: Boolean,
)

/**
 * Motor pur (testabil fără Android / rețea) pentru îmbinarea bidirecțională a stării între dispozitive:
 * păstrează cea mai nouă acțiune per titlu/episod și propagă ștergerile recente fără să suprascrie
 * modificările făcute pe celălalt dispozitiv.
 */
object SyncMerge {
    val TOMBSTONE_TTL_MS: Long = TimeUnit.DAYS.toMillis(60)

    fun itemKeyOf(ref: SyncedRef): String =
        if (ref.type == MediaType.EPISODE.name) {
            "${ref.mediaKey}:s${ref.season ?: 0}e${ref.episode ?: 0}"
        } else {
            ref.mediaKey
        }

    private fun SyncedWatchEvent.logicalKey(): String =
        "${source}|${ref.mediaKey}|${ref.season ?: -1}|${ref.episode ?: -1}|$watchedAt"

    private fun isHistoryDeleted(ref: SyncedRef, at: Long, deletions: Map<String, Long>): Boolean {
        val titleDeleted = deletions[ref.mediaKey]
        if (titleDeleted != null && titleDeleted >= at) return true
        val seasonDeleted = ref.season?.let { deletions[seasonTrackingKey(ref.mediaKey, it)] }
        if (seasonDeleted != null && seasonDeleted >= at) return true
        val itemDeleted = deletions[itemKeyOf(ref)]
        return itemDeleted != null && itemDeleted >= at
    }

    private fun isResumeDeleted(resume: SyncedResumePoint, historyDeletions: Map<String, Long>, resumeDeletions: Map<String, Long>, latestWatchesByItem: Map<String, Long>): Boolean {
        val itemKey = itemKeyOf(resume.ref)
        val histDel = maxOf(
            historyDeletions[resume.ref.mediaKey] ?: -1L,
            resume.ref.season?.let { historyDeletions[seasonTrackingKey(resume.ref.mediaKey, it)] } ?: -1L,
            historyDeletions[itemKey] ?: -1L,
        )
        if (histDel >= resume.updatedAt) return true
        val resDel = maxOf(
            resumeDeletions[resume.ref.mediaKey] ?: -1L,
            resumeDeletions[itemKey] ?: -1L,
            resumeDeletions[resume.id] ?: -1L,
        )
        if (resDel >= resume.updatedAt) return true
        val watchedAt = latestWatchesByItem["${resume.source}|$itemKey"] ?: -1L
        return watchedAt >= resume.updatedAt
    }

    fun merge(localRaw: SyncSnapshot, remoteRaw: SyncSnapshot, nowMs: Long = System.currentTimeMillis()): SyncMergeOutcome {
        val local = normalize(localRaw)
        val remote = normalize(remoteRaw)
        val cutoff = nowMs - TOMBSTONE_TTL_MS

        fun mergeMapsMax(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> =
            (a.keys + b.keys).associateWith { k -> maxOf(a[k] ?: 0L, b[k] ?: 0L) }
                .filterValues { it >= cutoff }
                .toSortedMap()

        val historyDeletions = mergeMapsMax(local.historyDeletions, remote.historyDeletions)
        val resumeDeletions = mergeMapsMax(local.resumeDeletions, remote.resumeDeletions)
        val watchlistDeletions = mergeMapsMax(local.watchlistDeletions, remote.watchlistDeletions)
        val hiddenTitles = mergeMapsMax(local.hiddenTitles, remote.hiddenTitles)
        val unhiddenTitles = mergeMapsMax(local.unhiddenTitles, remote.unhiddenTitles)

        val effectiveHidden = hiddenTitles.filter { (key, hiddenAt) ->
            val unhiddenAt = unhiddenTitles[key] ?: -1L
            hiddenAt > unhiddenAt
        }.toSortedMap()

        // 1. Istoric vizionări (union fără dubluri, filtrat după ștergerile mai noi).
        val mergedHistory = (local.history + remote.history)
            .filterNot { isHistoryDeleted(it.ref, it.watchedAt, historyDeletions) }
            .groupBy { it.logicalKey() }
            .values
            .map { group ->
                val bestPkg = group.firstNotNullOfOrNull { it.appPackage?.takeIf { p -> p.isNotBlank() } }
                val bestPlaybackAt = group.mapNotNull { it.playbackAt }.maxOrNull()
                group.first().copy(appPackage = bestPkg, playbackAt = bestPlaybackAt)
            }
            .sortedWith(compareByDescending<SyncedWatchEvent> { it.watchedAt }.thenBy { it.id })

        val latestWatchesByItem = mergedHistory.groupBy { "${it.source}|${itemKeyOf(it.ref)}" }
            .mapValues { (_, list) -> list.maxOf { it.watchedAt } }

        // 2. Titluri văzute (max lastWatchedAt, filtrat după ștergeri complete).
        val mergedWatched = (local.watchedTitles + remote.watchedTitles)
            .filterNot {
                val del = historyDeletions[it.ref.mediaKey]
                del != null && del >= it.lastWatchedAt
            }
            .groupBy { it.id }
            .values
            .map { group -> group.maxBy { it.lastWatchedAt } }
            .sortedWith(compareByDescending<SyncedWatchedTitle> { it.lastWatchedAt }.thenBy { it.id })

        // 3. Puncte de reluare (cel mai nou updatedAt per id, eliminând cele terminate/șterse).
        val mergedResumes = (local.resumes + remote.resumes)
            .groupBy { it.id }
            .values
            .map { group ->
                val best = group.maxBy { it.updatedAt }
                val pkg = best.appPackage?.takeIf { it.isNotBlank() }
                    ?: group.firstNotNullOfOrNull { it.appPackage?.takeIf { p -> p.isNotBlank() } }
                best.copy(appPackage = pkg)
            }
            .filterNot { isResumeDeleted(it, historyDeletions, resumeDeletions, latestWatchesByItem) }
            .sortedWith(compareByDescending<SyncedResumePoint> { it.updatedAt }.thenBy { it.id })

        // 4. Lista mea (watchlist): păstrată dacă nu există ștergere mai nouă.
        val mergedWatchlist = (local.watchlist + remote.watchlist)
            .groupBy { it.id }
            .values
            .map { group -> group.maxBy { it.listedAt } }
            .filter { item ->
                val deletedAt = watchlistDeletions[item.ref.mediaKey] ?: -1L
                item.listedAt > deletedAt
            }
            .sortedWith(compareByDescending<SyncedWatchlistItem> { it.listedAt }.thenBy { it.id })

        // 5. Calendar (setări generale LWW + marcări urmărit/ascuns per ID).
        val mergedCalendar = mergeCalendar(local.calendar, remote.calendar)

        // 6. Profil servicii / etichete (TV -> Telefon, LWW preferând TV la egalitate).
        val mergedProfile = pickProfile(local.serviceProfile, remote.serviceProfile)

        // 7. Personalizarea rândurilor de pe Acasă (bidirecțional, LWW pe updatedAt).
        val mergedHomeRows = mergeHomeRows(local.homeRows, remote.homeRows)

        val mergedContent = SyncSnapshot(
            version = SyncSnapshot.CURRENT_VERSION,
            updatedAt = 0L,
            history = mergedHistory,
            watchedTitles = mergedWatched,
            resumes = mergedResumes,
            watchlist = mergedWatchlist,
            hiddenTitles = effectiveHidden,
            unhiddenTitles = unhiddenTitles,
            historyDeletions = historyDeletions,
            resumeDeletions = resumeDeletions,
            watchlistDeletions = watchlistDeletions,
            calendar = mergedCalendar,
            serviceProfile = mergedProfile,
            homeRows = mergedHomeRows,
        )

        val localComparable = local.copy(updatedAt = 0L)
        val remoteComparable = remote.copy(updatedAt = 0L)
        val localNeedsUpdate = mergedContent != localComparable
        val remoteNeedsUpload = remoteRaw.updatedAt == 0L || mergedContent != remoteComparable

        val finalMerged = mergedContent.copy(
            updatedAt = if (remoteNeedsUpload) maxOf(nowMs, localRaw.updatedAt, remoteRaw.updatedAt) else remoteRaw.updatedAt,
        )
        return SyncMergeOutcome(
            merged = finalMerged,
            localNeedsUpdate = localNeedsUpdate,
            remoteNeedsUpload = remoteNeedsUpload,
        )
    }

    private fun mergeCalendar(a: SyncedCalendarState?, b: SyncedCalendarState?): SyncedCalendarState? {
        if (a == null && b == null) return null
        if (a == null) return normalizeCalendar(b!!)
        if (b == null) return normalizeCalendar(a)
        val settingsBase = if (b.settingsUpdatedAt > a.settingsUpdatedAt) b else a
        fun mergeMarks(m1: Map<Int, SyncedCalendarMark>, m2: Map<Int, SyncedCalendarMark>): Map<Int, SyncedCalendarMark> =
            (m1.keys + m2.keys).associateWith { id ->
                val x = m1[id]
                val y = m2[id]
                when {
                    x == null -> y!!
                    y == null -> x
                    y.updatedAt > x.updatedAt -> y
                    else -> x
                }
            }.toSortedMap()
        return normalizeCalendar(
            settingsBase.copy(
                showMarks = mergeMarks(a.showMarks, b.showMarks),
                movieMarks = mergeMarks(a.movieMarks, b.movieMarks),
            ),
        )
    }

    private fun normalizeCalendar(c: SyncedCalendarState) = c.copy(
        hiddenCategories = c.hiddenCategories.sortedBy { it.ordinal }.toSet(),
        movieKinds = c.movieKinds.sortedBy { it.ordinal }.toSet(),
        showMarks = c.showMarks.toSortedMap(),
        movieMarks = c.movieMarks.toSortedMap(),
    )

    private fun pickProfile(a: SyncedServiceProfile?, b: SyncedServiceProfile?): SyncedServiceProfile? {
        if (a == null) return b?.let(::normalizeProfile)
        if (b == null) return normalizeProfile(a)
        val picked = when {
            b.fromTv && !a.fromTv -> b
            a.fromTv && !b.fromTv -> a
            b.updatedAt > a.updatedAt -> b
            else -> a
        }
        return normalizeProfile(picked)
    }

    private fun normalizeProfile(p: SyncedServiceProfile) = p.copy(
        services = p.services.sortedBy { it.serviceId ?: it.appId },
        serviceMarkets = p.serviceMarkets.toSortedMap(),
        preferredApps = p.preferredApps.toSortedMap(),
    )

    private fun mergeHomeRows(a: HomeRowsConfig?, b: HomeRowsConfig?): HomeRowsConfig? {
        if (a == null && b == null) return null
        if (a == null) return normalizeHomeRows(b!!)
        if (b == null) return normalizeHomeRows(a)
        val picked = if (b.updatedAt > a.updatedAt) b else a
        return normalizeHomeRows(picked)
    }

    private fun normalizeHomeRows(c: HomeRowsConfig) = c.copy(
        order = c.order.distinct(),
        hidden = c.hidden.toSortedSet(),
    )

    fun normalize(s: SyncSnapshot): SyncSnapshot = s.copy(
        history = s.history.sortedWith(compareByDescending<SyncedWatchEvent> { it.watchedAt }.thenBy { it.id }),
        watchedTitles = s.watchedTitles.sortedWith(compareByDescending<SyncedWatchedTitle> { it.lastWatchedAt }.thenBy { it.id }),
        resumes = s.resumes.sortedWith(compareByDescending<SyncedResumePoint> { it.updatedAt }.thenBy { it.id }),
        watchlist = s.watchlist.sortedWith(compareByDescending<SyncedWatchlistItem> { it.listedAt }.thenBy { it.id }),
        hiddenTitles = s.hiddenTitles.toSortedMap(),
        unhiddenTitles = s.unhiddenTitles.toSortedMap(),
        historyDeletions = s.historyDeletions.toSortedMap(),
        resumeDeletions = s.resumeDeletions.toSortedMap(),
        watchlistDeletions = s.watchlistDeletions.toSortedMap(),
        calendar = s.calendar?.let(::normalizeCalendar),
        serviceProfile = s.serviceProfile?.let(::normalizeProfile),
        homeRows = s.homeRows?.let(::normalizeHomeRows),
    )
}
