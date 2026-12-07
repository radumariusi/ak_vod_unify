package ro.ak.vodunify.core.scrobble

import android.graphics.BitmapFactory
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import ro.ak.vodunify.core.diagnostics.AppDiagLog
import java.text.Normalizer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max

/** Metadatele unui cadru mic JPEG primit din AK Scrobbler. */
data class OcrFrameMeta(
    val id: String,
    val sessionId: String,
    val pkg: String,
    val app: String,
    val at: Long,
    val elapsedMs: Long,
    val lastSeenAt: Long,
    val ended: Boolean,
)

/** Un cuvânt detectat de OCR cu dreptunghiul său în imagine (pur, testabil pe JVM). */
data class OcrWord(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val height: Int get() = max(1, bottom - top)
    val centerY: Float get() = (top + bottom) / 2f
}

/** Rezultatul OCR pentru un cadru (pur, fără referințe Android). */
data class RecognizedOcrFrame(
    val meta: OcrFrameMeta,
    val lines: List<String>,
)

/** Titlul și linia de episod deduse dintr-un cadru OCR. */
data class OcrGuess(
    val title: String,
    val subtitle: String?,
)

/** Timpii dedusi dintr-un cadru OCR. */
data class OcrTimes(
    val positionMs: Long?,
    val durationMs: Long?,
    val remainingMs: Long?,
    val rawPair: Pair<Long, Long>? = null,
) {
    val isEmpty: Boolean get() = positionMs == null && durationMs == null && remainingMs == null
    val hasPlaybackTime: Boolean get() = !isEmpty || rawPair != null
}

/**
 * Grupează cuvintele OCR în linii separate pe orizontală (ca să nu lipească „43:53” de „02:12”
 * sau titlul din stânga de ceasul din dreapta).
 */
object OcrLineExtractor {
    fun extractLines(words: List<OcrWord>): List<String> {
        val clean = words.filter { it.text.isNotBlank() }
        if (clean.isEmpty()) return emptyList()

        val sorted = clean.sortedWith(compareBy<OcrWord> { it.top }.thenBy { it.left })
        val rows = mutableListOf<MutableList<OcrWord>>()
        for (w in sorted) {
            val row = rows.firstOrNull { r ->
                val avgY = r.map { it.centerY }.average().toFloat()
                val avgH = r.map { it.height }.average().toFloat()
                abs(w.centerY - avgY) <= max(avgH, w.height.toFloat()) * 0.65f
            }
            if (row != null) row.add(w) else rows.add(mutableListOf(w))
        }

        val orderedRows = rows.sortedBy { r -> r.map { it.centerY }.average() }
        val result = mutableListOf<String>()
        for (row in orderedRows) {
            val byX = row.sortedBy { it.left }
            val avgH = byX.map { it.height }.average().toFloat()
            val gapThreshold = max(avgH * 1.8f, 24f)
            val current = StringBuilder()
            var prevRight = byX.first().left
            for ((i, w) in byX.withIndex()) {
                if (i > 0 && (w.left - prevRight) > gapThreshold) {
                    val seg = current.toString().trim()
                    if (seg.isNotEmpty()) result.add(seg)
                    current.clear()
                }
                if (current.isNotEmpty()) current.append(' ')
                current.append(w.text.trim())
                prevRight = max(prevRight, w.right)
            }
            val tail = current.toString().trim()
            if (tail.isNotEmpty()) result.add(tail)
        }
        return result
    }
}

/**
 * Parsează titlul, episodul și timpii de pe OSD-ul playerelor native (DebridStream v4 etc.).
 * Pur Kotlin, 100% testabil pe JVM fără Android sau ML Kit.
 */
object OcrScreenParser {
    private val OCR_COLON_GLITCH = Regex("""(?<=\d);(?=\d{2}\b)""")
    private val TIME_ONLY = Regex("""^[-−]?\d{1,2}:\d{2}(:\d{2})?(\s*/\s*[-−]?\d{1,2}:\d{2}(:\d{2})?)?$""")
    private val SCHEDULE_RANGE = Regex("""(?i)^\d{1,2}:\d{2}\s*(?:[ap]\.?m\.?)?\s*[–—-]\s*\d{1,2}:\d{2}\s*(?:[ap]\.?m\.?)?$""")
    private val CLOCK = Regex("""([-−]?)(\d{1,2}):(\d{2})(?::(\d{2}))?""")
    private val MERIDIEM = Regex("""(?i)^(am|pm|a\.m\.|p\.m\.)$""")
    private val WITH_MERIDIEM = Regex("""(?i)^(\d{1,2}):(\d{2})\s*(am|pm|a\.m\.|p\.m\.|a|p)$""")
    private val ENDS_AT = Regex(
        """(?i)(ends at|ends|finishes at|se termin[aă] la|termin[aă] la|sf[aâ]r[sș]it la|final la)\s*(\d{1,2}):(\d{2})\s*(am|pm|a\.m\.|p\.m\.)?""",
    )
    private val EPISODE = Regex(
        """(?i)((?<![\p{L}\d])[ST]\d{1,2}\s*[:.,\-·•|/]?\s*(?:E|Ep\.?\s?)\d{1,3}(?!\d))|""" +
            """((?<![\p{L}\d])\d{1,2}x\d{1,3}(?!\d))|""" +
            """((?:season|sezonul|sezon|sez\.?)\s*\d{1,2}\s*(?:[·•\-:,/]?\s*)?(?:episode|episodul|episod|ep\.?)\s*\d{1,3})|""" +
            """((?:episode|episodul|episod|ep\.?)\s*\d{1,3})""",
    )
    private val EPISODE_KEY = Regex(
        """(?i)(?:[ST](\d{1,2})\s*[:.,\-·•|/]?\s*(?:E|Ep\.?\s?)(\d{1,3})|(\d{1,2})x(\d{1,3})|(?:season|sezonul|sezon|sez\.?)\s*(\d{1,2})\D+(?:episode|episodul|episod|ep\.?)\s*(\d{1,3}))""",
    )
    private val BADGE_TEXT = Regex(
        """(?i)^(?:\d+(?:[.,]\d+)?\s*(?:gb|mb|kb|tb|mb/s|mbps|kbps|fps|hz)(?:\s*\([^)]*\))?|\d+\s*[pi]|4k|8k|2k|uhd|fhd|hd|sd|hdr10\+?|hdr|dv|sdr|hevc|av1|h\.?26[45]|x26[45]|aac|ac3|eac3|dts(?:-hd)?|truehd|atmos|5\.1|7\.1|2\.0|\d+\s+(?:episodes?|sezoane|episoade)|\d+\s*h(?:\s*\d+\s*m)?|\d+\s*min|tv-[a-z0-9]+|pg-?13|nc-?17|rated\s+\S+|\d{1,3}%)$""",
    )
    private val LANG_TRACK = Regex(
        """(?i)^(?:english|romanian|romana|spanish|french|german|italian|portuguese|polish|dutch|turkish|russian|japanese|korean|chinese|hindi|arabic|swedish|norwegian|danish|finnish|czech|hungarian|greek|bulgarian|ukrainian|undetermined|unknown|off|none|disabled)(?:\s*\([^)]*\))?(?:\s+\d\.\d)?$""",
    )
    private val PLAYER_BUTTON = Regex("""(?i)^(?:(?:rewind|back|forward|skip|replay|inapoi|inainte)\s*\d{1,3}\s*s(?:ec)?|aspect(?:\s*ratio)?\s*:?\s*\w+|\d(?:[.,]\d{1,2})?\s*x)$""")
    private val YEAR_ONLY = Regex("""(?:19|20)\d{2}""")
    private const val SEPARATORS = " \t:;-–—·•|,\"'“”„«»()[]"

    private val UI_NOISE = setOf(
        "play", "pause", "resume", "redare", "reda", "pauza", "continua", "back", "inapoi", "close", "inchide",
        "subtitles", "subtitrari", "subtitrare", "subtitle", "audio", "audio subtitles", "audio and subtitles",
        "audio si subtitrari", "skip", "skip intro", "skip recap", "skip credits", "next episode", "episodes",
        "episoade", "more episodes", "speed", "playback speed", "settings", "setari", "player settings",
        "sources", "source", "streams", "stream", "aspect", "fit", "fill", "zoom", "info", "details", "detalii",
        "more", "next", "previous", "restart", "start over", "loading", "se incarca", "buffering", "ok", "cancel",
        "exit", "home", "acasa", "search", "cauta", "movies", "filme", "series", "tv shows", "shows", "library",
        "watchlist", "my list", "continue watching", "trending", "popular", "discover", "calendar", "up next",
        "debridstream", "debrid stream", "torbox", "real debrid", "realdebrid", "alldebrid", "premiumize",
        "debrid link", "easydebrid", "offcloud", "torrentio", "comet", "mediafusion", "dolby vision",
        "dolby atmos", "hdr", "hdr10", "uhd", "fhd", "4k", "1080p", "2160p", "720p", "hevc", "am", "pm",
        "subtitle settings", "audio settings", "video settings", "tracks", "chapters", "cast", "synopsis",
        "preparing", "searching sources", "opening stream", "cached", "instant",
    )

    private val GENRE_BADGES = setOf(
        "action", "adventure", "animation", "biography", "comedy", "crime", "documentary", "drama", "family",
        "fantasy", "history", "horror", "music", "mystery", "romance", "sci fi", "science fiction", "sport",
        "thriller", "war", "western",
    )

    private val BROWSE_MARKERS = setOf(
        "home", "acasa", "movies", "filme", "series", "tv shows", "shows", "search", "cauta", "library",
        "watchlist", "my list", "continue watching", "trending", "popular", "discover", "settings", "setari",
        "calendar", "categories", "genres", "new releases", "featured", "top rated", "recently watched",
        "trending movies", "trending series", "popular movies", "popular series",
    )

    fun normalize(s: String): String {
        val noMarks = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return noMarks.lowercase().replace("&", " and ").replace(Regex("[^\\p{L}\\d+]+"), " ").trim()
            .replace(" and ", " ")
    }

    fun episodeKey(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val m = EPISODE_KEY.find(text) ?: return null
        val s = (m.groupValues[1].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[5] }).toIntOrNull() ?: return null
        val e = (m.groupValues[2].ifEmpty { m.groupValues[4] }.ifEmpty { m.groupValues[6] }).toIntOrNull() ?: return null
        return "S${s}E${e}"
    }

    fun yearOf(lines: List<String>): Int? =
        lines.mapNotNull { YEAR_ONLY.matchEntire(it.trim())?.value?.toIntOrNull() }.distinct().singleOrNull()

    fun isPausedHint(lines: List<String>): Boolean {
        val norm = lines.map(::normalize)
        return norm.any { it == "play" || it == "resume" || it == "redare" } &&
            norm.none { it == "pause" || it == "pauza" }
    }

    fun isBrowseScreen(lines: List<String>, activeTitle: String?): Boolean {
        if (lines.size < 3) return false
        val normLines = lines.map(::normalize)
        val activeNorm = activeTitle?.let(::normalize)?.takeIf { it.length >= 2 }
        if (activeNorm != null && normLines.any { it == activeNorm || it.contains(activeNorm) }) {
            return false
        }
        val markerHits = normLines.count { it in BROWSE_MARKERS }
        return markerHits >= 2
    }

    fun parseGuess(lines: List<String>, appLabel: String? = null): OcrGuess? {
        val appNorm = appLabel?.let(::normalize)
        val clean = lines
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .filter { keepForTitle(it) && normalize(it) != appNorm }
            .distinctBy { normalize(it) }
        if (clean.isEmpty()) return null

        val epIndex = clean.indexOfFirst { EPISODE.containsMatchIn(it) }
        if (epIndex >= 0) {
            val ep = clean[epIndex]
            val m = EPISODE.find(ep)!!
            val inlineShow = ep.substring(0, m.range.first).trim { it in SEPARATORS }
            if (inlineShow.length > 1 && keepTitleCandidate(inlineShow)) {
                return OcrGuess(inlineShow, ep.substring(m.range.first).trim())
            }
            val beforeCandidates = clean.take(epIndex).filter { !EPISODE.containsMatchIn(it) && keepTitleCandidate(it) }
            val before = beforeCandidates.lastOrNull { normalize(it) !in GENRE_BADGES }
                ?: beforeCandidates.lastOrNull()
            val afterCandidates = clean.drop(epIndex + 1).filter { !EPISODE.containsMatchIn(it) && keepTitleCandidate(it) }
            val after = afterCandidates.firstOrNull { normalize(it) !in GENRE_BADGES }
                ?: afterCandidates.firstOrNull()
            val show = before ?: after
            if (show != null) return OcrGuess(show, ep)
            return null
        }

        val movie = clean.firstOrNull { keepTitleCandidate(it) && normalize(it) !in GENRE_BADGES }
            ?: clean.firstOrNull { keepTitleCandidate(it) }
            ?: return null
        return OcrGuess(movie, null)
    }

    private fun keepTitleCandidate(t: String): Boolean {
        if (t.length < 2 || t.length > 85) return false
        if (t.length > 55 && t.count { it == ' ' } >= 7) return false
        return true
    }

    private fun keepForTitle(t: String): Boolean {
        if (t.length < 2 || t.length > 120) return false
        if (t.count(Char::isLetter) < 2) return false
        val fixedTime = OCR_COLON_GLITCH.replace(t, ":")
        if (TIME_ONLY.matches(fixedTime) || SCHEDULE_RANGE.matches(fixedTime) || WITH_MERIDIEM.matches(fixedTime)) return false
        if (ENDS_AT.containsMatchIn(fixedTime)) return false
        if (BADGE_TEXT.matches(t) || LANG_TRACK.matches(t) || PLAYER_BUTTON.matches(t)) return false
        if (t.endsWith("%")) return false
        return normalize(t) !in UI_NOISE
    }

    private class FoundTime(val ms: Long, val negative: Boolean, val dayMinute: Int?, val isClock: Boolean)

    private fun dayMinute(h: Int, m: Int, meridiem: String?): Int? {
        if (m > 59) return null
        val mer = meridiem?.lowercase()?.replace(".", "")?.let { if (it == "a" || it == "p") it + "m" else it }
        return when (mer) {
            "am" -> if (h in 1..12) (h % 12) * 60 + m else null
            "pm" -> if (h in 1..12) (h % 12 + 12) * 60 + m else null
            else -> if (h in 0..23) h * 60 + m else null
        }
    }

    private fun clockMs(m: MatchResult): Long? {
        val a = m.groupValues[2].toLongOrNull() ?: return null
        val b = m.groupValues[3].toLongOrNull() ?: return null
        val c = m.groupValues[4].takeIf { it.isNotEmpty() }?.toLongOrNull()
        if (b > 59 || (c != null && c > 59)) return null
        val seconds = if (c != null) a * 3600 + b * 60 + c else a * 60 + b
        return seconds * 1000L
    }

    private enum class PairKind { REMAINING, DURATION }

    private fun pairFits(a: Long, b: Long, remainingHint: Long): PairKind? = when {
        abs(b - remainingHint) <= HINT_TOLERANCE_MS -> PairKind.REMAINING
        b > a && abs((b - a) - remainingHint) <= HINT_TOLERANCE_MS -> PairKind.DURATION
        else -> null
    }

    fun parseTimes(lines: List<String>): OcrTimes {
        var position: Long? = null
        var duration: Long? = null
        var remaining: Long? = null
        val found = mutableListOf<FoundTime>()
        var endsAt: Int? = null
        val texts = lines.map { OCR_COLON_GLITCH.replace(it.trim(), ":") }

        for ((i, t) in texts.withIndex()) {
            ENDS_AT.find(t)?.let { m ->
                endsAt = endsAt ?: dayMinute(
                    m.groupValues[2].toInt(),
                    m.groupValues[3].toInt(),
                    m.groupValues[4].ifEmpty { null },
                )
            }
            if (t.length > 26) continue
            if (SCHEDULE_RANGE.matches(t)) continue
            val withMeridiem = WITH_MERIDIEM.matchEntire(t)
            if (withMeridiem != null) {
                val g = withMeridiem.groupValues
                found += FoundTime(0L, false, dayMinute(g[1].toInt(), g[2].toInt(), g[3]), isClock = true)
                continue
            }
            val matches = CLOCK.findAll(t).toList()
            if (matches.isEmpty()) continue
            val rest = CLOCK.replace(t, "").replace(Regex("[\\s/|·•]+"), "")
            if (rest.length > 2) continue
            val nextIsMeridiem = texts.getOrNull(i + 1)?.let { MERIDIEM.matches(it) } == true
            for (m in matches) {
                val ms = clockMs(m) ?: continue
                val dm = if (m.groupValues[4].isEmpty()) {
                    dayMinute(m.groupValues[2].toInt(), m.groupValues[3].toInt(), if (nextIsMeridiem) texts[i + 1] else null)
                } else {
                    null
                }
                found += FoundTime(ms, m.groupValues[1].isNotEmpty(), dm, isClock = nextIsMeridiem && matches.size == 1)
            }
        }

        val clock = found.firstOrNull { it.isClock }?.dayMinute
        var plain = found.filter { !it.isClock && !it.negative }
        if (plain.size >= 3) plain = plain.distinctBy { it.ms }
        found.firstOrNull { !it.isClock && it.negative }?.let { remaining = it.ms }

        fun hintFrom(c: Int?): Long? {
            val e = endsAt ?: return null
            val cm = c ?: return null
            return (((e - cm) % 1440 + 1440) % 1440) * 60_000L
        }

        var hint = hintFrom(clock)
        if (hint == null && endsAt != null && plain.size >= 3) {
            for (c in plain) {
                val h = hintFrom(c.dayMinute) ?: continue
                val others = plain.filter { it !== c }
                if (others.size >= 2 && pairFits(others[0].ms, others[1].ms, h) != null) {
                    plain = others
                    hint = h
                    break
                }
            }
        }

        val values = plain.map { it.ms }
        if (values.size >= 2) {
            val a = values[0]
            val b = values[1]
            when (if (hint != null) pairFits(a, b, hint) else null) {
                PairKind.REMAINING -> {
                    position = a
                    remaining = b
                    duration = a + b
                }
                PairKind.DURATION -> {
                    position = a
                    duration = b
                }
                null -> {
                    position = a
                    if (b > a) duration = b
                }
            }
        } else if (values.size == 1) {
            position = values[0]
            remaining?.let { duration = values[0] + it }
        }

        val d = duration
        val r = remaining
        if (d != null && r != null && position == null) position = (d - r).coerceAtLeast(0L)
        if (values.size >= 2 && hint == null && values[1] < values[0]) {
            position = null
            duration = null
        }
        val pair = if (values.size >= 2 && hint == null) values[0] to values[1] else null
        return OcrTimes(position, duration, remaining, pair)
    }

    private const val HINT_TOLERANCE_MS = 90_000L
}

/**
 * Reconstruiește sesiunile de vizionare din secvența de cadre OCR și emite [ScrobbleEvent]-uri
 * compatibile cu [ScrobbleRepository.importBatch].
 */
object OcrSessionReplayer {
    private enum class PairFormat { TOTAL, TOTAL_FIRST, REMAINING }

    private data class ActivePlayback(
        val sessionId: String,
        val itemIndex: Int,
        val pkg: String,
        val app: String,
        var title: String,
        var subtitle: String?,
        var year: Int?,
        var positionMs: Long?,
        var durationMs: Long?,
        var lastTimeAt: Long,
        var lastFrameId: String,
        var paused: Boolean,
        var rawPairAnchor: Pair<Long, Long>? = null,
        var pairFormat: PairFormat? = null,
    )

    fun buildEvents(frames: List<RecognizedOcrFrame>): List<ScrobbleEvent> {
        if (frames.isEmpty()) return emptyList()
        val events = mutableListOf<ScrobbleEvent>()
        val bySession = frames.sortedBy { it.meta.at }.groupBy { it.meta.sessionId }

        for ((sessionId, sessionFrames) in bySession) {
            var active: ActivePlayback? = null
            var itemCounter = 0

            for (frame in sessionFrames) {
                val times = OcrScreenParser.parseTimes(frame.lines)
                val guess = OcrScreenParser.parseGuess(frame.lines, frame.meta.app)
                val year = OcrScreenParser.yearOf(frame.lines)
                val paused = OcrScreenParser.isPausedHint(frame.lines)

                if (!times.hasPlaybackTime) {
                    val cur = active
                    if (cur != null && OcrScreenParser.isBrowseScreen(frame.lines, cur.title)) {
                        events += toEvent(cur, endAt = frame.meta.at, ended = true)
                        active = null
                    }
                    continue
                }

                val cur = active
                if (cur != null && guess != null && !isSameContent(cur, guess)) {
                    events += toEvent(cur, endAt = frame.meta.at, ended = true)
                    active = null
                }

                val existing = active
                if (existing == null) {
                    if (guess == null) continue
                    val next = ActivePlayback(
                        sessionId = sessionId,
                        itemIndex = ++itemCounter,
                        pkg = frame.meta.pkg,
                        app = frame.meta.app,
                        title = guess.title,
                        subtitle = guess.subtitle,
                        year = year,
                        positionMs = null,
                        durationMs = null,
                        lastTimeAt = frame.meta.at,
                        lastFrameId = frame.meta.id,
                        paused = paused,
                    )
                    applyTimes(next, times)
                    if (next.positionMs == null && times.rawPair != null && times.rawPair.first < MAX_EXTRAPOLATION_MS) {
                        next.positionMs = times.rawPair.first
                    }
                    active = next
                } else {
                    applyTimes(existing, times)
                    existing.lastTimeAt = frame.meta.at
                    existing.lastFrameId = frame.meta.id
                    existing.paused = paused
                    if (guess?.subtitle != null && (existing.subtitle == null || guess.subtitle.length > existing.subtitle!!.length)) {
                        existing.subtitle = guess.subtitle
                    }
                    if (existing.year == null && year != null) existing.year = year
                }
            }

            val finalActive = active
            if (finalActive != null) {
                val tail = sessionFrames.last().meta
                val endAt = max(finalActive.lastTimeAt, tail.lastSeenAt)
                events += toEvent(finalActive, endAt = endAt, ended = tail.ended)
            }
        }
        return events
    }

    private fun isSameContent(active: ActivePlayback, guess: OcrGuess): Boolean {
        val aTitle = OcrScreenParser.normalize(active.title)
        val gTitle = OcrScreenParser.normalize(guess.title)
        val titleMatches = aTitle == gTitle ||
            (aTitle.length >= 4 && gTitle.contains(aTitle)) ||
            (gTitle.length >= 4 && aTitle.contains(gTitle))
        if (!titleMatches) return false
        val aEp = OcrScreenParser.episodeKey(active.subtitle)
        val gEp = OcrScreenParser.episodeKey(guess.subtitle)
        return aEp == null || gEp == null || aEp == gEp
    }

    private fun applyTimes(active: ActivePlayback, times: OcrTimes) {
        val resolved = resolvePair(active, times)
        resolved.durationMs?.takeIf { it > 0 }?.let { active.durationMs = it }
        resolved.positionMs?.let { active.positionMs = it }
            ?: resolved.remainingMs?.let { rem ->
                active.durationMs?.let { dur -> active.positionMs = (dur - rem).coerceAtLeast(0L) }
            }
    }

    private fun resolvePair(active: ActivePlayback, times: OcrTimes): OcrTimes {
        val pair = times.rawPair ?: return times
        val (first, second) = pair
        val prev = active.rawPairAnchor
        val d1 = prev?.let { first - it.first } ?: 0L
        val d2 = prev?.let { second - it.second } ?: 0L
        val observed = when {
            prev != null && abs(d1) >= 3_000L -> when {
                abs(d2 + d1) <= 2_000L && d2 != 0L -> PairFormat.REMAINING
                abs(d2) <= 2_000L && second >= first -> PairFormat.TOTAL
                else -> null
            }
            prev != null && abs(d1) <= 2_000L && d2 >= 3_000L && first >= second -> PairFormat.TOTAL_FIRST
            first >= 60_000L && second == 0L -> PairFormat.TOTAL_FIRST
            else -> null
        }
        if (prev == null || abs(d1) >= 3_000L || abs(d2) >= 3_000L) active.rawPairAnchor = pair
        if (observed != null) active.pairFormat = observed

        val known = active.durationMs
        val asTotal = known != null && second >= first && abs(second - known) <= 2_000L
        val asTotalFirst = known != null && first >= second && abs(first - known) <= 2_000L
        val asRemaining = known != null && abs(first + second - known) <= 2_000L
        val fmt = when {
            asTotal && !asRemaining && !asTotalFirst -> PairFormat.TOTAL
            asTotalFirst && !asTotal && !asRemaining -> PairFormat.TOTAL_FIRST
            asRemaining && !asTotal && !asTotalFirst -> PairFormat.REMAINING
            else -> active.pairFormat
        }
        return when (fmt) {
            PairFormat.REMAINING -> times.copy(positionMs = first, durationMs = first + second, remainingMs = second)
            PairFormat.TOTAL -> times.copy(positionMs = first, durationMs = second.takeIf { it >= first }, remainingMs = null)
            PairFormat.TOTAL_FIRST -> times.copy(positionMs = second, durationMs = first.takeIf { it >= second }, remainingMs = null)
            null -> if (second > first) {
                times.copy(positionMs = first, durationMs = null, remainingMs = null)
            } else {
                times.copy(positionMs = null, durationMs = null, remainingMs = null)
            }
        }
    }

    private fun toEvent(active: ActivePlayback, endAt: Long, ended: Boolean): ScrobbleEvent {
        var pos = active.positionMs ?: 0L
        val elapsed = (endAt - active.lastTimeAt).coerceIn(0L, MAX_EXTRAPOLATION_MS)
        if (!active.paused && elapsed > 0L) {
            pos += elapsed
            active.durationMs?.let { dur -> pos = pos.coerceAtMost(dur) }
        }
        val fields = buildMap {
            put("title", active.title)
            active.subtitle?.let { put("display_subtitle", it) }
            active.year?.let { put("year", it.toString()) }
            put("title_source", "screen")
        }
        return ScrobbleEvent(
            id = "ocr_${active.sessionId}_${active.itemIndex}_${active.lastFrameId}",
            pkg = active.pkg,
            app = active.app,
            reason = if (ended) "stop" else "tick",
            state = if (ended) "stopped" else if (active.paused) "paused" else "playing",
            positionMs = pos.coerceAtLeast(0L),
            durationMs = active.durationMs ?: -1L,
            at = endAt,
            fields = fields,
            playId = "ocr_${active.sessionId}_${active.itemIndex}",
            estimated = false,
        )
    }

    private const val MAX_EXTRAPOLATION_MS = 4L * 60 * 60 * 1000
}

/**
 * Rulează OCR pe lotul de cadre JPEG primite din AK Scrobbler folosind Google Play Services ML Kit
 * (neîmpachetat în APK) și închide recunoscătorul imediat după lot, ca să nu rețină RAM.
 */
object OcrFrameProcessor {
    data class BatchResult(
        val recognized: List<RecognizedOcrFrame>,
        val processedIds: List<String>,
        val moduleUnavailable: Boolean,
    )

    suspend fun recognizeBatch(frames: List<Pair<OcrFrameMeta, ByteArray>>): BatchResult {
        if (frames.isEmpty()) return BatchResult(emptyList(), emptyList(), moduleUnavailable = false)
        val recognizer = runCatching {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }.onFailure { t ->
            AppDiagLog.add("OCR Unify: nu pot inițializa ML Kit (${t.javaClass.simpleName}: ${t.message})")
        }.getOrNull() ?: return BatchResult(emptyList(), emptyList(), moduleUnavailable = true)

        val recognized = mutableListOf<RecognizedOcrFrame>()
        val processedIds = mutableListOf<String>()
        var unavailable = false
        var loggedSamples = 0
        try {
            for ((meta, bytes) in frames) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp == null) {
                    processedIds.add(meta.id)
                    continue
                }
                val visionText: Text? = try {
                    processImage(recognizer, InputImage.fromBitmap(bmp, 0))
                } catch (e: MlKitException) {
                    if (isUnavailableError(e)) {
                        AppDiagLog.add("OCR Unify: modulul Google Play Services OCR se descarcă / indisponibil (${e.message}) — păstrez cadrele pentru reîncercare")
                        unavailable = true
                        break
                    }
                    AppDiagLog.add("OCR Unify: eroare ML Kit pe ${meta.id}: ${e.message}")
                    null
                } catch (t: Throwable) {
                    if (isUnavailableError(t)) {
                        AppDiagLog.add("OCR Unify: modulul OCR indisponibil (${t.message}) — păstrez cadrele pentru reîncercare")
                        unavailable = true
                        break
                    }
                    AppDiagLog.add("OCR Unify: eroare pe ${meta.id}: ${t.javaClass.simpleName}: ${t.message}")
                    null
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
                processedIds.add(meta.id)
                if (visionText != null) {
                    val lines = extractLines(visionText)
                    recognized.add(RecognizedOcrFrame(meta, lines))
                    if (lines.isNotEmpty() && loggedSamples < 4) {
                        loggedSamples++
                        AppDiagLog.add("OCR ${meta.app} [${meta.id}]: ${lines.take(14).joinToString(" | ") { it.take(45) }}")
                    }
                }
            }
        } finally {
            runCatching { recognizer.close() }
        }
        return BatchResult(recognized, processedIds, unavailable)
    }

    private fun extractLines(text: Text): List<String> {
        val words = mutableListOf<OcrWord>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val elements = line.elements
                if (elements.isNotEmpty()) {
                    for (el in elements) {
                        val box = el.boundingBox ?: line.boundingBox ?: continue
                        words.add(OcrWord(el.text, box.left, box.top, box.right, box.bottom))
                    }
                } else {
                    val box = line.boundingBox ?: continue
                    words.add(OcrWord(line.text, box.left, box.top, box.right, box.bottom))
                }
            }
        }
        return OcrLineExtractor.extractLines(words)
    }

    private fun isUnavailableError(t: Throwable): Boolean {
        if (t is MlKitException && t.errorCode == MlKitException.UNAVAILABLE) return true
        val msg = t.message?.lowercase().orEmpty()
        return "optional module" in msg || "waiting for" in msg || "unavailable" in msg || "download" in msg
    }

    private suspend fun processImage(
        recognizer: TextRecognizer,
        image: InputImage,
    ): Text = suspendCancellableCoroutine { cont ->
        recognizer.process(image)
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(result)
            }
            .addOnFailureListener { e ->
                if (cont.isActive) cont.resumeWithException(e)
            }
            .addOnCanceledListener {
                if (cont.isActive) cont.cancel()
            }
    }
}
