package ro.ak.vodscrobbler

/** Ce știm despre conținutul redat, exact cum îl dă aplicația (fără interpretare). */
data class MediaInfo(
    /** Câmpurile text din sesiunea media, după numele cheii (ex. "title" → "Stranger Things"). */
    val fields: Map<String, String>,
    val durationMs: Long?,
) {
    /** Identitatea conținutului: se schimbă când începe alt film / episod. */
    val identity: String
        get() = IDENTITY_KEYS.mapNotNull { fields[it] }.joinToString(" | ")

    val hasTitle: Boolean get() = identity.isNotBlank()

    companion object {
        private val random = java.util.Random()

        fun randomKey(): String = java.lang.Long.toHexString(random.nextLong() and 0xffffffffffL)

        val IDENTITY_KEYS = listOf(
            "title", "display_title", "display_subtitle", "screen_title", "artist", "album", "album_artist",
            // Codurile titlului (Prime Video GTI, Netflix id): se schimbă la alt film / episod.
            "media_id", "netflix_id", "prime_gti",
        )
    }
}

enum class PlayState { PLAYING, PAUSED, BUFFERING, STOPPED, OTHER }

enum class SendReason(val wire: String) {
    /** Ai pus pauză. */
    PAUSE("pause"),

    /** Redarea s-a oprit, aplicația s-a închis sau a început alt titlu. */
    STOP("stop"),

    /** Punct intermediar în timpul redării (dacă TV-ul se stinge brusc, avem minutul recent). */
    TICK("tick"),
}

/** Un eveniment de trimis către AK VOD Unify. */
data class Outgoing(
    val packageName: String,
    val appLabel: String,
    val reason: SendReason,
    val state: PlayState,
    val media: MediaInfo,
    val positionMs: Long,
    /** Identifică o vizionare (aceeași aplicație + același titlu), ca AK VOD Unify să lege evenimentele. */
    val playId: String = "",
    /** Poziția nu vine de la aplicație, ci din timpul de redare numărat de noi (minim sigur). */
    val estimated: Boolean = false,
)

/**
 * Urmărește o singură sesiune media (o aplicație) și decide când trimitem poziția.
 * Pur (fără Android), ca să poată fi testat: timpul vine din afară, în ms de la pornirea
 * sistemului (aceeași bază ca `PlaybackState.getLastPositionUpdateTime()`).
 */
class SessionTracker(val packageName: String, val appLabel: String, private val sessionKey: String = randomKey()) {
    /** Pentru diagnostic: de ce NU am trimis (motiv, explicație). */
    var onSkip: ((SendReason, String) -> Unit)? = null

    var media: MediaInfo? = null
        private set
    var state: PlayState = PlayState.OTHER
        private set

    private var basePositionMs: Long? = null
    private var baseUpdateTime: Long = 0L
    private var speed: Float = 1f

    /** Aplicația ne-a dat măcar o dată poziția (altfel o luăm de pe ecran sau o numărăm noi). */
    private var positionFromSession = false
    val hasSessionPosition: Boolean get() = positionFromSession

    /** Pauză publicitară detectată (reclamă în mijlocul filmului/episodului): nu suprascriem progresul real. */
    private var inAdBreak = false
    private var savedMovieMedia: MediaInfo? = null
    private var savedPlayId: String? = null

    /** Reclama apărută la pauză (Peacock, Xumo): identitatea ei, ca să n-o luăm drept alt titlu. */
    private var adIdentity: String? = null

    /**
     * Reclama văzută doar pe ecran (Tubi: „Ad 1 of 2” peste același player, metadatele nu se schimbă).
     * Ea se termină când ecranul playerului nu mai arată reclama, nu la metadate noi.
     */
    private var adFromScreen = false
    private var adLastSeenAt: Long = 0L
    private var adStartPositionMs: Long? = null

    /** Când a intrat pe pauză / a ieșit din pauză (pentru reclamele care apar la pauză). */
    private var pausedAt: Long? = null
    private var resumedFromPauseAt: Long? = null
    private var pausePositionMs: Long? = null

    /** Playerul tocmai a golit metadatele la oprire: ignorăm evenimentele `STOPPED` fără titlu imediat după. */
    private var clearedAtStop = false

    /** Redare urmărită doar de pe ecran (fără sesiune media): durata de pe ecran se poate corecta. */
    var screenOnly = false

    /** Timpul de redare numărat de noi, pentru aplicațiile care nu dau deloc poziția. */
    private var playingSince: Long? = null
    private var playedMs: Long = 0L

    private var playCounter = 0

    /** Vizionarea curentă; se schimbă la alt titlu. */
    var playId: String = "$sessionKey-0"
        private set

    private var lastSentAt: Long = Long.MIN_VALUE
    private var lastSentPositionMs: Long? = null
    private var lastSentReason: SendReason? = null

    /** Poziția estimată acum (la redare, avansează cu timpul scurs × viteza). */
    fun position(now: Long): Long? {
        val base = basePositionMs ?: return null
        val pos = if (state == PlayState.PLAYING) {
            base + ((now - baseUpdateTime).coerceAtLeast(0) * speed).toLong()
        } else {
            base
        }
        val duration = media?.durationMs?.takeIf { it > 0 }
        return if (duration != null) pos.coerceIn(0, duration) else pos.coerceAtLeast(0)
    }

    /** Timpul de redare numărat de noi (ms). */
    fun playedTime(now: Long): Long = playedMs + (playingSince?.let { (now - it).coerceAtLeast(0) } ?: 0L)

    /** Poziția reală dacă o știm, altfel timpul de redare numărat (marcat „estimat”). */
    private fun bestPosition(now: Long): Long? = position(now) ?: playedTime(now).takeIf { it > 0 }

    private val isEstimated: Boolean get() = basePositionMs == null

    /**
     * [correction] = titlul vine de pe ecran și doar l-am citit mai bine (aceeași redare continuă):
     * îl înlocuim fără să închidem vizionarea.
     */
    fun onMetadata(info: MediaInfo?, now: Long, correction: Boolean = false): List<Outgoing> {
        if (inAdBreak) {
            if (info == null || isAdContent(info, savedMovieMedia)) return emptyList()
            val saved = savedMovieMedia
            val cleanInfo = info.withoutAdFlags()
            // Aceeași reclamă de la pauză, cu câmpuri actualizate (durată etc.): o ignorăm în continuare.
            // (și alte reclame scurte de după ea), până revine filmul sau începe un titlu lung.
            if (adIdentity != null && !isLongContent(cleanInfo) && cleanInfo.identity != saved?.identity) return emptyList()
            if (saved != null && (saved.identity == cleanInfo.identity || (!cleanInfo.hasTitle && saved.hasTitle))) {
                media = saved.copy(durationMs = cleanInfo.durationMs ?: saved.durationMs)
                savedPlayId?.let { playId = it }
                inAdBreak = false
                adFromScreen = false
                savedMovieMedia = null
                savedPlayId = null
                // Ceasul nu a mers cât a fost reclama: pornim estimarea de acum, de la minutul de la pauză.
                if (adIdentity != null) pausePositionMs?.let { basePositionMs = it }
                adIdentity = null
                baseUpdateTime = now
                if (state == PlayState.PLAYING && playingSince == null) playingSince = now
                return emptyList()
            }
            adIdentity = null
            // A început alt film/episod după reclamă: nu mai emitem STOP pe poziția reclamei (PAUSE pre-reclamă a salvat deja).
            inAdBreak = false
            adFromScreen = false
            savedMovieMedia = null
            savedPlayId = null
            media = cleanInfo
            basePositionMs = null
            positionFromSession = false
            playedMs = 0L
            playingSince = if (state == PlayState.PLAYING) now else null
            playId = "$sessionKey-${++playCounter}"
            lastSentAt = Long.MIN_VALUE
            lastSentPositionMs = null
            lastSentReason = null
            return emptyList()
        }
        val previous = media
        if (!correction && looksLikePauseAd(info, previous, now)) {
            // Peacock / Xumo pun o reclamă la 1–2 s după pauză: nu e alt titlu, păstrăm filmul și minutul
            // (PAUSE l-a trimis deja; nu trimitem nimic cu poziția reclamei).
            inAdBreak = true
            if (state == PlayState.PLAYING) {
                playedMs = playedTime(now)
                playingSince = null
            }
            savedMovieMedia = previous
            savedPlayId = playId
            adIdentity = info?.withoutAdFlags()?.identity
            onSkip?.invoke(SendReason.PAUSE, "reclamă la pauză („${info?.fields?.get("title") ?: "?"}”), păstrez titlul și minutul")
            return emptyList()
        }
        if (isAdContent(info, previous)) {
            if (previous != null && previous.hasTitle && state != PlayState.STOPPED) {
                return onAdDetected(now)
            }
            // Reclamă pre-roll (înainte să pornească filmul, la 0:00): nu pornim cronometrul reclamei.
            savedMovieMedia = info?.withoutAdFlags()?.takeIf { it.hasTitle }
            savedPlayId = playId
            inAdBreak = true
            playingSince = null
            return emptyList()
        }
        if (previous != null && info != null && previous.identity == info.identity) {
            // Același titlu: doar actualizăm durata / câmpurile noi.
            media = info.copy(durationMs = info.durationMs ?: previous.durationMs)
            return emptyList()
        }
        if (previous != null && info != null && ((!previous.hasTitle && info.hasTitle) || correction)) {
            // Am aflat (sau corectat) titlul pentru redarea în curs: păstrăm poziția și, dacă e pe pauză, retrimitem imediat.
            media = info.copy(durationMs = info.durationMs ?: previous.durationMs)
            if (state == PlayState.PAUSED && info.hasTitle && (!previous.hasTitle || correction)) {
                return listOfNotNull(emit(SendReason.PAUSE, bestPosition(now), now, media, forceTitleUpdate = true))
            }
            return emptyList()
        }
        val out = mutableListOf<Outgoing>()
        val hadRealTitle = previous != null && previous.hasTitle && state != PlayState.STOPPED
        if (hadRealTitle) {
            emit(SendReason.STOP, bestPosition(now), now, previous)?.let(out::add)
        }
        clearedAtStop = hadRealTitle && (info == null || !info.hasTitle)
        media = info
        basePositionMs = null
        positionFromSession = false
        playedMs = 0L
        playingSince = if (state == PlayState.PLAYING && !clearedAtStop) now else null
        playId = "$sessionKey-${++playCounter}"
        lastSentAt = Long.MIN_VALUE
        lastSentPositionMs = null
        lastSentReason = null
        return out
    }

    /** Reclamă detectată (pe ecran sau în metadate): salvăm poziția reală a filmului și ignorăm restul reclamei. */
    fun onAdDetected(now: Long, fromScreen: Boolean = false): List<Outgoing> {
        if (fromScreen) adLastSeenAt = now
        if (inAdBreak || state == PlayState.STOPPED) return emptyList()
        inAdBreak = true
        adFromScreen = fromScreen
        adStartPositionMs = bestPosition(now)
        if (state == PlayState.PLAYING) {
            playedMs = playedTime(now)
            playingSince = null
        }
        val currentMedia = media
        if (currentMedia == null || !currentMedia.hasTitle) return emptyList()
        val pos = bestPosition(now)
        val out = listOfNotNull(emit(SendReason.PAUSE, pos, now, currentMedia))
        savedMovieMedia = currentMedia
        savedPlayId = playId
        return out
    }

    /**
     * Ecranul playerului nu mai arată reclama văzută pe ecran: filmul a pornit din nou.
     * Ceasul nu a mers cât a fost reclama, deci continuăm de la minutul de la începutul ei
     * (următoarea stare din sesiune îl corectează oricum).
     */
    fun onScreenAdEnded(now: Long) {
        if (!inAdBreak || !adFromScreen || now - adLastSeenAt < SCREEN_AD_END_MS) return
        endScreenAd(now)
    }

    private fun endScreenAd(now: Long) {
        savedMovieMedia?.let { media = it }
        savedPlayId?.let { playId = it }
        inAdBreak = false
        adFromScreen = false
        savedMovieMedia = null
        savedPlayId = null
        adIdentity = null
        adStartPositionMs?.let { basePositionMs = it }
        adStartPositionMs = null
        baseUpdateTime = now
        if (state == PlayState.PLAYING && playingSince == null) playingSince = now
    }

    /**
     * Alt titlu apărut cât filmul e pe pauză (sau în primele secunde după ce a pornit din nou):
     * e reclama de pauză, dacă e scurtă sau fără durată. Un episod nou ales din meniu are durată lungă.
     */
    private fun looksLikePauseAd(info: MediaInfo?, previous: MediaInfo?, now: Long): Boolean {
        if (info == null || previous == null || !previous.hasTitle || !info.hasTitle) return false
        if (info.identity == previous.identity || isLongContent(info)) return false
        if (basePositionMs == null && playedTime(now) <= 0) return false
        val paused = state == PlayState.PAUSED && pausedAt != null
        val justResumed = state == PlayState.PLAYING && resumedFromPauseAt?.let { now - it < PAUSE_AD_RESUME_MS } == true
        return paused || justResumed
    }

    private fun isLongContent(info: MediaInfo): Boolean = (info.durationMs ?: 0L) > PAUSE_AD_MAX_MS

    private fun isAdContent(info: MediaInfo?, reference: MediaInfo?): Boolean {
        if (info == null) return false
        val adFlag = info.fields["advertisement"]
        val isAdExtra = info.fields["is_ad"]
        if (adFlag == "1" || adFlag.equals("true", ignoreCase = true) ||
            isAdExtra == "1" || isAdExtra.equals("true", ignoreCase = true)
        ) return true
        val titleText = listOfNotNull(info.fields["title"], info.fields["display_title"], info.fields["artist"]).joinToString(" ")
        if (titleText.isNotBlank() && AD_TITLE_RE.containsMatchIn(titleText)) return true
        val refDuration = reference?.durationMs ?: 0L
        val adDuration = info.durationMs ?: 0L
        return refDuration >= 20 * 60_000L && adDuration in 5_000L..180_000L && info.identity != reference?.identity
    }

    private fun MediaInfo.withoutAdFlags(): MediaInfo =
        copy(fields = fields.filterKeys { it != "advertisement" && it != "is_ad" })

    fun onPlaybackState(newState: PlayState, positionMs: Long?, updateTime: Long, newSpeed: Float, now: Long): List<Outgoing> {
        if (newState == PlayState.PAUSED && state != PlayState.PAUSED) {
            pausedAt = now
            if (!inAdBreak) pausePositionMs = positionMs?.takeIf { it >= 0 } ?: bestPosition(now)
        } else if (newState == PlayState.PLAYING && state == PlayState.PAUSED) {
            resumedFromPauseAt = now
            pausedAt = null
        } else if (newState == PlayState.STOPPED) {
            pausedAt = null
            resumedFromPauseAt = null
        }
        if (inAdBreak && adFromScreen && newState != PlayState.STOPPED && positionMs != null &&
            positionMs > (adStartPositionMs ?: Long.MAX_VALUE) + SCREEN_AD_END_MS
        ) {
            // Minutul filmului a trecut de cel de la începutul reclamei: reclama s-a terminat.
            endScreenAd(now)
        }
        if (inAdBreak) {
            state = newState
            speed = if (newSpeed > 0f) newSpeed else 1f
            if (newState == PlayState.STOPPED) {
                inAdBreak = false
                adFromScreen = false
                savedMovieMedia = null
                savedPlayId = null
                adIdentity = null
            }
            return emptyList()
        }
        if (clearedAtStop) {
            if (newState == PlayState.PLAYING && media?.hasTitle == true) {
                clearedAtStop = false
            } else if (newState == PlayState.STOPPED || media?.hasTitle != true) {
                state = newState
                playingSince = null
                if (newState == PlayState.STOPPED) clearedAtStop = false
                return emptyList()
            } else {
                clearedAtStop = false
            }
        }
        val before = state
        val positionBefore = bestPosition(now)
        val realBefore = position(now)
        if (before == PlayState.PLAYING && newState != PlayState.PLAYING) {
            playedMs = playedTime(now)
            playingSince = null
        } else if (newState == PlayState.PLAYING && playingSince == null) {
            playingSince = now
        }
        state = newState
        if (positionMs != null && positionMs >= 0) {
            basePositionMs = positionMs
            baseUpdateTime = if (updateTime > 0) updateTime else now
            positionFromSession = true
        } else if (before == PlayState.PLAYING && newState != PlayState.PLAYING && realBefore != null) {
            // Aplicația nu spune minutul la pauză: îl înghețăm unde ajunsese redarea.
            basePositionMs = realBefore
            baseUpdateTime = now
        }
        speed = if (newSpeed > 0f) newSpeed else 1f

        return when {
            newState == PlayState.PAUSED && before != PlayState.PAUSED ->
                listOfNotNull(emit(SendReason.PAUSE, bestPosition(now), now))
            newState == PlayState.STOPPED && (before == PlayState.PLAYING || before == PlayState.PAUSED) -> {
                // Unele aplicații resetează poziția la 0 la oprire: păstrăm ultima poziție reală.
                val reported = bestPosition(now)
                val p = reported?.takeIf { it > 0 } ?: positionBefore
                if (p != null && p != reported) basePositionMs = p
                listOfNotNull(emit(SendReason.STOP, p, now))
            }
            else -> emptyList()
        }
    }

    fun onTick(now: Long): List<Outgoing> {
        if (inAdBreak || clearedAtStop) return emptyList()
        if (state != PlayState.PLAYING) return emptyList()
        if (lastSentAt != Long.MIN_VALUE && now - lastSentAt < TICK_INTERVAL_MS) return emptyList()
        if (lastSentAt == Long.MIN_VALUE) {
            val p = bestPosition(now)
            if (p == null) {
                onSkip?.invoke(SendReason.TICK, "poziție necunoscută (aplicația nu o trimite)")
                return emptyList()
            }
            if (p < MIN_POSITION_MS) return emptyList()
        }
        return listOfNotNull(emit(SendReason.TICK, bestPosition(now), now))
    }

    /** Sesiunea a dispărut (aplicația s-a închis). */
    fun onGone(now: Long): List<Outgoing> {
        if (inAdBreak) {
            inAdBreak = false
            adFromScreen = false
            adIdentity = null
            savedMovieMedia = null
            savedPlayId = null
            state = PlayState.STOPPED
            playingSince = null
            return emptyList()
        }
        if (state == PlayState.STOPPED) return emptyList()
        val out = listOfNotNull(emit(SendReason.STOP, bestPosition(now), now))
        if (state == PlayState.PLAYING) {
            playedMs = playedTime(now)
            playingSince = null
        }
        state = PlayState.STOPPED
        return out
    }

    private fun emit(
        reason: SendReason,
        positionMs: Long?,
        now: Long,
        info: MediaInfo? = media,
        forceTitleUpdate: Boolean = false,
    ): Outgoing? {
        // Fără titlu trimitem oricum: AK VOD Unify îl păstrează ca „neidentificat” (aplicație + durată + minut).
        val m = info ?: MediaInfo(emptyMap(), null)
        val pos = positionMs ?: return skip(reason, "poziție necunoscută (aplicația nu o trimite)")
        if (pos < MIN_POSITION_MS) return skip(reason, "poziție ${pos / 1000}s, sub ${MIN_POSITION_MS / 1000}s")
        val last = lastSentPositionMs
        if (!forceTitleUpdate && last != null && lastSentReason != SendReason.TICK && reason != SendReason.TICK &&
            kotlin.math.abs(last - pos) < SAME_POSITION_MS
        ) {
            return skip(reason, "același minut ca trimiterea precedentă")
        }
        lastSentAt = now
        lastSentPositionMs = pos
        lastSentReason = reason
        return Outgoing(packageName, appLabel, reason, state, m, pos, playId, estimated = isEstimated)
    }

    /**
     * Minutul / durata citite de pe ecranul playerului. Poziția de pe ecran o folosim doar dacă
     * aplicația nu ne-o dă prin sesiunea media (aceea e mai precisă).
     */
    fun onScreenTimes(positionMs: Long?, durationMs: Long?, now: Long, fromScreen: Boolean = false) {
        if (inAdBreak) return
        // Durata de pe ecran o actualizăm la fiecare citire (prima poate fi greșită); cea din sesiune rămâne.
        if (durationMs != null && durationMs > 0 && (media?.durationMs == null || fromScreen)) {
            media = (media ?: MediaInfo(emptyMap(), null)).copy(durationMs = durationMs)
        }
        if (positionMs != null && positionMs >= 0 && !positionFromSession) {
            basePositionMs = positionMs
            baseUpdateTime = now
            speed = 1f
        }
    }

    private fun skip(reason: SendReason, why: String): Outgoing? {
        onSkip?.invoke(reason, why)
        return null
    }

    companion object {
        private val random = java.util.Random()

        fun randomKey(): String = java.lang.Long.toHexString(random.nextLong() and 0xffffffffffL)

        /** În timpul redării trimitem poziția cel mult o dată pe minut. */
        const val TICK_INTERVAL_MS = 60_000L

        /** Sub 30 de secunde nu e o vizionare începută (meniuri, trailere scurte). */
        const val MIN_POSITION_MS = 30_000L

        /** Două pauze la mai puțin de 3 s distanță sunt aceeași poziție. */
        const val SAME_POSITION_MS = 3_000L

        /** Reclama de pauză e scurtă; peste 3 minute e un titlu adevărat. */
        const val PAUSE_AD_MAX_MS = 3 * 60_000L

        /** Reclama poate porni playerul („redare”) chiar înainte să-și schimbe metadatele. */
        const val PAUSE_AD_RESUME_MS = 4_000L
        /** Reclama de pe ecran s-a terminat dacă n-a mai apărut de atâtea ms. */
        const val SCREEN_AD_END_MS = 3_000L

        private val AD_TITLE_RE = Regex(
            """(?i)\b(reclam[ăa]|commercial|advertisement|sponsored|ad\s*break|publicitate)\b|^(ads?|pub)(\s+\d+)?$""",
        )
    }
}
