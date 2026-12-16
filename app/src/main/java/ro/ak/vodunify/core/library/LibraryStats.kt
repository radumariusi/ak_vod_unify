package ro.ak.vodunify.core.library

import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.db.WatchEventEntity
import java.time.Instant
import java.time.ZoneId

data class AppUsageStat(
    val packageName: String,
    val label: String,
    val count: Int,
)

data class LibraryStats(
    val totalMovies: Int = 0,
    val totalEpisodes: Int = 0,
    val moviesThisMonth: Int = 0,
    val episodesThisMonth: Int = 0,
    val moviesThisYear: Int = 0,
    val episodesThisYear: Int = 0,
    val topApps: List<AppUsageStat> = emptyList(),
)

object LibraryStatsCalculator {
    fun compute(
        events: List<WatchEventEntity>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        labelForPackage: (String) -> String = { it },
    ): LibraryStats {
        val visible = events.filter { ExternalTrackers.isVisible(it.source) }
        val nowZdt = now.atZone(zone)
        val currentYear = nowZdt.year
        val currentMonth = nowZdt.monthValue

        var totalMovies = 0
        var totalEpisodes = 0
        var moviesThisMonth = 0
        var episodesThisMonth = 0
        var moviesThisYear = 0
        var episodesThisYear = 0
        val appCounts = LinkedHashMap<String, Int>()

        for (event in visible) {
            val isMovie = event.ref.type == "MOVIE"
            val isEpisode = event.ref.type == "EPISODE"
            if (isMovie) totalMovies++ else if (isEpisode) totalEpisodes++

            val ts = event.watchedAt
            if (ts > 0L) {
                val zdt = Instant.ofEpochMilli(ts).atZone(zone)
                if (zdt.year == currentYear) {
                    if (isMovie) moviesThisYear++ else if (isEpisode) episodesThisYear++
                    if (zdt.monthValue == currentMonth) {
                        if (isMovie) moviesThisMonth++ else if (isEpisode) episodesThisMonth++
                    }
                }
            }

            val pkg = event.appPackage?.trim()?.takeIf { it.isNotEmpty() }
            if (pkg != null) {
                appCounts[pkg] = (appCounts[pkg] ?: 0) + 1
            }
        }

        val topApps = appCounts.entries
            .map { (pkg, count) -> AppUsageStat(packageName = pkg, label = labelForPackage(pkg), count = count) }
            .sortedWith(compareByDescending<AppUsageStat> { it.count }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            .take(5)

        return LibraryStats(
            totalMovies = totalMovies,
            totalEpisodes = totalEpisodes,
            moviesThisMonth = moviesThisMonth,
            episodesThisMonth = episodesThisMonth,
            moviesThisYear = moviesThisYear,
            episodesThisYear = episodesThisYear,
            topApps = topApps,
        )
    }
}
