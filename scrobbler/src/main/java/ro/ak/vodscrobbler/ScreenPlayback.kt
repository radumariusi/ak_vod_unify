package ro.ak.vodscrobbler

/**
 * Redare fără sesiune media (Nuvio, DebridStream, unele playere): aplicația nu anunță nimic,
 * deci o urmărim doar după ecranul playerului, citit prin accesibilitate.
 *
 *  - pornește când pe ecran apar minutul și durata (bara playerului);
 *  - minutul care avansează = redare, același minut la două citiri = pauză;
 *  - cât bara e ascunsă, minutul avansează singur (ca la orice redare);
 *  - aplicația iese din prim-plan mai mult de [GONE_AFTER_MS] = oprire.
 *
 * Pur (fără Android), ca să poată fi testat.
 */
class ScreenPlayback(val packageName: String, val appLabel: String) {
    val tracker = SessionTracker(packageName, appLabel).also { it.screenOnly = true }
    var guess: ScreenGuess? = null
        private set
    var finished = false
        private set

    private var lastScreenPos: Long? = null

    private val timeResolver = ScreenTimeResolver()
    private var unchangedSince: Long? = null
    private var lastScreenAt = 0L
    private var lastForegroundAt = 0L

    /** O citire a ecranului aplicației (ea e în prim-plan). [details] = pagina titlului de dinainte. */
    fun onScreen(
        g: ScreenGuess?,
        screenTimes: ScreenTimes,
        now: Long,
        details: ScreenGuess? = null,
        detailsScreen: Boolean = false,
    ): List<Outgoing> {
        if (finished) return emptyList()
        lastForegroundAt = now
        // Pagina titlului (buton de redare, fără timpi) după ce am urmărit o redare: utilizatorul a
        // ieșit din player. Oprim aici, nu pornim o „redare” nouă cu textele paginii (ex. distribuția).
        if (detailsScreen && screenTimes.isEmpty && screenTimes.rawPair == null && guess != null && g != null && g != guess) {
            finished = true
            return tracker.onGone(now)
        }
        val out = mutableListOf<Outgoing>()
        val duration = tracker.media?.durationMs
        // Un singur timp, fără durată (pagina unui titlu din meniu: „02:38:58”, „42:21” la Fawesome):
        // nu e minutul redării dacă e chiar durata sau sare mult față de cât a trecut. Fără asta, ieșirea
        // din player marca filmul ca văzut.
        val single = screenTimes.rawPair == null && screenTimes.durationMs == null && screenTimes.remainingMs == null
        val expected = tracker.position(now)
        val p0 = screenTimes.position(duration)
        val implausible = single && p0 != null && (
            (duration != null && kotlin.math.abs(p0 - duration) <= 3_000) ||
                (expected != null && kotlin.math.abs(p0 - expected) > SINGLE_JUMP_MS)
            )
        val rawTimes = if (implausible) ScreenTimes(null, null, null) else screenTimes
        val rawPosition = rawTimes.position(duration)

        // Alt titlu cu linie de episod, dar fără bara playerului: e un meniu („Recently Watched:
        // S01 E01 - Vanished - Departure” la Fawesome), deci utilizatorul a ieșit din player. Oprim aici;
        // altfel meniul devenea „redarea” următoare, cu durata de pe pagină ca minut (marcat văzut fals).
        val menuTitle = guess != null && g != null && g != guess && g.subtitle != null &&
            rawTimes.isEmpty && rawTimes.rawPair == null &&
            (episodeCode(g.subtitle) == null || episodeCode(g.subtitle) != episodeCode(guess?.subtitle))
        if (menuTitle) {
            finished = true
            return tracker.onGone(now)
        }

        // Titlul: de pe ecranul playerului (cu timpi sau linie de episod), altfel pagina titlului.
        val title = g?.takeIf { !rawTimes.isEmpty || it.subtitle != null } ?: if (guess == null) details else null
        // Același episod (S2E10) citit din alt panou al playerului („TV-MA · S2:E10”): păstrăm serialul știut.
        val sameEpisode = title != null && guess != null && title.title != guess!!.title &&
            episodeCode(title.subtitle) != null && episodeCode(title.subtitle) == episodeCode(guess!!.subtitle)
        val changed = title != null && title != guess && !sameEpisode
        val oldCode = episodeCode(guess?.subtitle)
        val newCode = episodeCode(title?.subtitle)
        val newEpisode = oldCode != null && newCode != null && oldCode != newCode
        val continuing = !newEpisode && guess != null && lastScreenPos != null && rawPosition != null &&
            kotlin.math.abs(rawPosition - (tracker.position(now) ?: rawPosition)) < 120_000
        if (changed && !continuing) timeResolver.reset()
        val priorDuration = duration.takeUnless { changed && !continuing }
        val times = timeResolver.resolve(rawTimes)
        val pos = times.position(priorDuration)
        if (changed) {
            guess = title
            val fields = linkedMapOf("title" to title.title, "title_source" to "screen")
            title.subtitle?.let { fields["display_subtitle"] = withSeason(it, details) }
            out += tracker.onMetadata(MediaInfo(fields, times.durationMs ?: priorDuration), now, correction = continuing)
            if (!continuing) {
                lastScreenPos = null
                unchangedSince = null
            }
        }
        if (times.durationMs != null || pos != null) tracker.onScreenTimes(null, times.durationMs, now, fromScreen = true)

        if (pos != null) {
            val prev = lastScreenPos
            val elapsed = now - lastScreenAt
            unchangedSince = if (prev == pos) unchangedSince ?: lastScreenAt else null
            val state = when {
                prev == null -> PlayState.PLAYING
                pos - prev >= 1_000 && pos - prev >= elapsed / 3 -> PlayState.PLAYING
                unchangedSince?.let { now - it >= 1_500 } == true -> PlayState.PAUSED
                else -> tracker.state.takeIf { it == PlayState.PLAYING || it == PlayState.PAUSED } ?: PlayState.PLAYING
            }
            lastScreenPos = pos
            lastScreenAt = now
            out += tracker.onPlaybackState(state, pos, now, 1f, now)
        }
        return out
    }

    /** Verificare periodică: trimiteri la minut și oprirea când aplicația nu mai e pe ecran. */
    fun onTick(now: Long, foregroundPackage: String?): List<Outgoing> {
        if (finished) return emptyList()
        if (foregroundPackage == packageName) lastForegroundAt = now
        if (now - lastForegroundAt > GONE_AFTER_MS) {
            finished = true
            return tracker.onGone(now)
        }
        return tracker.onTick(now)
    }

    companion object {
        const val GONE_AFTER_MS = 20_000L
        const val SINGLE_JUMP_MS = 120_000L

        private val SEASON = Regex("""(?i)(?:sezonul|sezon|season)\s*(\d{1,2})(?!\d)""")
        private val HAS_SEASON = Regex("""(?i)(?<![\p{L}\d])(?:sezonul|sezon|season|S\d{1,2})""")

        /**
         * Playerul arată doar „Episodul 25: Nuca, Partea 1” (Voyo), dar pagina episodului de dinainte
         * scrie și „Sezonul 29”: îl adăugăm dacă pagina e a aceluiași episod.
         */
        fun withSeason(subtitle: String, details: ScreenGuess?): String {
            if (details == null || HAS_SEASON.containsMatchIn(subtitle)) return subtitle
            val detailsText = listOfNotNull(details.title, details.subtitle).joinToString(" ")
            if (!normalize(detailsText).contains(normalize(subtitle))) return subtitle
            val season = SEASON.find(detailsText)?.groupValues?.get(1)?.toIntOrNull() ?: return subtitle
            return "Sezonul $season $subtitle"
        }

        private fun normalize(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        private val EPISODE_CODE = Regex("""(?i)(?<![\p{L}\d])[ST](\d{1,2})\s*[:.,\-]?\s*(?:E|Ep\.?\s?)(\d{1,3})(?!\d)""")

        /** „S2:E10 - The Queen Is Dead” → „2x10”. */
        fun episodeCode(s: String?): String? =
            s?.let { EPISODE_CODE.find(it) }?.let { "${it.groupValues[1].toInt()}x${it.groupValues[2].toInt()}" }

        /** Pornim doar pe ecranul unui player: minut + durată (un ceas singur nu e player). */
        fun looksLikePlayer(times: ScreenTimes): Boolean =
            times.rawPair != null || (times.durationMs != null && times.position(null) != null)
    }
}
