package ro.ak.vodunify.core.calendar.cinema

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.Normalizer
import java.time.LocalDate

/** A film in a Romanian cinema program, with the day it opens in Romania. */
data class RoCinemaRelease(
    /** Title as the cinema writes it (Romanian, maybe cut short). */
    val title: String,
    val originalTitle: String? = null,
    /** Production year, when the source gives it. */
    val year: Int? = null,
    /** Romanian premiere ("Premiera" / release date in the program). */
    val date: LocalDate,
    /** Who says so, shown in the app: "Cinema City", "Orange Film". */
    val source: String,
    /** The source cuts long titles (Cinema City stops at ~40 characters): match by prefix. */
    val truncated: Boolean = false,
)

/** One place that lists Romanian cinema premieres. */
interface RoCinemaSource {
    val name: String

    /** Films in the program around [today] (running now and, where the source has them, coming soon). */
    suspend fun releases(today: LocalDate): List<RoCinemaRelease>
}

/**
 * The Romanian cinema program from every source, merged and cached.
 *
 * TMDb stays the source for dates far ahead; this one confirms or corrects the
 * real Romanian premiere once a film is in a cinema's program (Cinema City lists
 * its films about a month ahead; Orange Film has the current week in every chain).
 */
class RoCinemaProgram(
    private val sources: List<RoCinemaSource>,
    private val ttlMillis: Long = 6 * 60 * 60 * 1000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    @Volatile private var cached: Triple<LocalDate, Long, List<RoCinemaRelease>>? = null

    /** All films, deduplicated: one per title, the earliest premiere (a source that failed is skipped). */
    suspend fun load(today: LocalDate): List<RoCinemaRelease> = mutex.withLock {
        cached?.let { (day, at, list) -> if (day == today && now() - at < ttlMillis) return@withLock list }
        val all = coroutineScope {
            sources.map { source ->
                async {
                    try {
                        source.releases(today)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
        if (all.all { it == null }) {
            cached?.third?.let { return@withLock it }
        }
        val merged = merge(all.filterNotNull().flatten())
        cached = Triple(today, now(), merged)
        merged
    }

    private class NormalizedEntry(
        val release: RoCinemaRelease,
        val normTitle: String,
        val normOrig: String,
    )

    companion object {
        private val DIACRITICS = Regex("\\p{M}+")
        private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
        private val BRACKETS = Regex("\\([^)]*\\)")

        internal fun merge(list: List<RoCinemaRelease>): List<RoCinemaRelease> {
            val out = mutableListOf<NormalizedEntry>()
            // Full titles first, so a cut one from Cinema City merges into them.
            for (r in list.sortedWith(compareBy({ it.truncated }, { it.date }))) {
                val nt = normalize(r.title)
                val no = r.originalTitle?.let(::normalize).orEmpty()
                val i = out.indexOfFirst { o -> sameEntry(o, nt, no, r.truncated) }
                if (i < 0) {
                    out += NormalizedEntry(r, nt, no)
                } else {
                    val o = out[i].release
                    val mergedOrig = o.originalTitle ?: r.originalTitle
                    out[i] = NormalizedEntry(
                        release = o.copy(
                            originalTitle = mergedOrig,
                            year = o.year ?: r.year,
                            date = minOf(o.date, r.date),
                            source = if (r.date < o.date) r.source else o.source,
                        ),
                        normTitle = out[i].normTitle,
                        normOrig = if (out[i].normOrig.isNotEmpty()) out[i].normOrig else no,
                    )
                }
            }
            return out.map { it.release }
        }

        private fun sameEntry(a: NormalizedEntry, nbTitle: String, nbOrig: String, bTruncated: Boolean): Boolean =
            normMatch(a.normTitle, nbTitle, a.release.truncated || bTruncated) ||
                (a.normOrig.isNotEmpty() && nbOrig.isNotEmpty() && normMatch(a.normOrig, nbOrig, false))

        private fun normMatch(na: String, nb: String, prefix: Boolean): Boolean {
            if (na.isEmpty() || nb.isEmpty()) return false
            if (na == nb) return true
            if (!prefix) return false
            val (short, long) = if (na.length <= nb.length) na to nb else nb to na
            return short.length >= MIN_PREFIX && long.startsWith(short)
        }

        /**
         * The film among [program] that a TMDb movie is, by any of its [titles]
         * (shown, original, Romanian translation) and its [year] (±1, when both are known).
         */
        fun find(program: List<RoCinemaRelease>, titles: List<String>, year: Int?): RoCinemaRelease? {
            val wanted = titles.map { normalize(it) }.filter { it.isNotEmpty() }.distinct()
            if (wanted.isEmpty()) return null
            return program
                .filter { r -> year == null || r.year == null || kotlin.math.abs(r.year - year) <= 1 }
                // A film from years ago is a re-run (or another film with the same name), not this premiere.
                .filter { r -> year == null || year >= r.date.year - 3 }
                .firstOrNull { r ->
                    val names = listOfNotNull(r.title, r.originalTitle)
                    names.any { name ->
                        val n = normalize(name)
                        if (n.isEmpty()) false
                        else {
                            val truncated = r.truncated && name == r.title
                            wanted.any { w -> n == w || (truncated && n.length >= MIN_PREFIX && w.startsWith(n)) }
                        }
                    }
                }
        }

        private const val MIN_PREFIX = 12

        private val formatWords = setOf("dub", "dublat", "dublaj", "sub", "subtitrat", "2d", "3d", "4dx", "imax", "screenx", "vip", "ro")

        /** Lower case, no diacritics or punctuation, no trailing format words ("dub", "3D", …). */
        fun normalize(title: String): String {
            val plain = Normalizer.normalize(title.lowercase(), Normalizer.Form.NFD)
                .replace(DIACRITICS, "")
                .replace("&", " si ")
                .replace(NON_ALNUM, " ")
                .trim()
            val words = plain.split(' ').filter { it.isNotEmpty() }.toMutableList()
            while (words.size > 1 && words.last() in formatWords) words.removeAt(words.lastIndex)
            return words.joinToString(" ")
        }

        /** The title with format words and brackets dropped, for a TMDb search. */
        fun searchQuery(title: String): String {
            var t = title.replace(BRACKETS, " ").trim()
            while (true) {
                val last = t.substringAfterLast(' ', t)
                if (t.contains(' ') && last.lowercase().trim('-', '.') in formatWords) t = t.substringBeforeLast(' ').trim() else break
            }
            return t.trimEnd(' ', '-', ':', ',')
        }
    }
}
