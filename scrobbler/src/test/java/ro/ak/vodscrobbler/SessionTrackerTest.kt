package ro.ak.vodscrobbler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTrackerTest {
    private val episode = MediaInfo(mapOf("title" to "Chapter One", "artist" to "Stranger Things"), durationMs = 50 * 60_000L)
    private val other = MediaInfo(mapOf("title" to "Chapter Two", "artist" to "Stranger Things"), durationMs = 50 * 60_000L)

    @Test
    fun pauseSendsCurrentPosition() {
        val t = SessionTracker("com.netflix.ninja", "Netflix")
        t.onMetadata(episode, 0)
        assertTrue(t.onPlaybackState(PlayState.PLAYING, 600_000, 1_000, 1f, 1_000).isEmpty())
        val out = t.onPlaybackState(PlayState.PAUSED, 660_000, 61_000, 0f, 61_000)
        assertEquals(1, out.size)
        assertEquals(SendReason.PAUSE, out[0].reason)
        assertEquals(660_000L, out[0].positionMs)
    }

    @Test
    fun positionAdvancesWhilePlaying() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 100_000, 10_000, 1f, 10_000)
        assertEquals(130_000L, t.position(40_000))
    }

    @Test
    fun tickAtMostOncePerMinute() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 120_000, 0, 1f, 0)
        assertEquals(1, t.onTick(15_000).size)
        assertTrue(t.onTick(30_000).isEmpty())
        assertEquals(1, t.onTick(76_000).size)
    }

    @Test
    fun stopKeepsLastRealPositionWhenAppResetsToZero() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 1_000_000, 0, 1f, 0)
        val out = t.onPlaybackState(PlayState.STOPPED, 0, 20_000, 0f, 20_000)
        assertEquals(SendReason.STOP, out.single().reason)
        assertEquals(1_020_000L, out.single().positionMs)
    }

    @Test
    fun newTitleClosesPreviousOne() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 2_900_000, 0, 1f, 0)
        val out = t.onMetadata(other, 10_000)
        assertEquals(SendReason.STOP, out.single().reason)
        assertEquals("Chapter One", out.single().media.fields["title"])
        assertEquals(2_910_000L, out.single().positionMs)
    }

    @Test
    fun ignoresFirstSeconds() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 5_000, 0, 1f, 0)
        assertTrue(t.onPlaybackState(PlayState.PAUSED, 6_000, 1_000, 0f, 1_000).isEmpty())
    }

    @Test
    fun repeatedPauseAtSamePositionSentOnce() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PAUSED, 600_000, 0, 0f, 0)
        t.onPlaybackState(PlayState.BUFFERING, 600_000, 1_000, 0f, 1_000)
        assertTrue(t.onPlaybackState(PlayState.PAUSED, 601_000, 2_000, 0f, 2_000).isEmpty())
    }

    @Test
    fun titleLearnedLaterKeepsPositionAndPlayId() {
        val t = SessionTracker("com.netflix.ninja", "Netflix")
        t.onMetadata(MediaInfo(emptyMap(), null), 0)
        t.onPlaybackState(PlayState.PLAYING, 600_000, 0, 1f, 0)
        val id = t.playId
        assertTrue(t.onMetadata(episode, 10_000).isEmpty())
        val out = t.onPlaybackState(PlayState.PAUSED, null, 0, 0f, 20_000)
        assertEquals(620_000L, out.single().positionMs)
        assertEquals("Chapter One", out.single().media.fields["title"])
        assertEquals(id, out.single().playId)
    }

    @Test
    fun screenCorrectionDoesNotCloseTheViewing() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 600_000, 0, 1f, 0)
        val id = t.playId
        assertTrue(t.onMetadata(other, 5_000, correction = true).isEmpty())
        assertEquals(id, t.playId)
        assertEquals(605_000L, t.position(5_000))
    }

    @Test
    fun newTitleGetsNewPlayId() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        val id = t.playId
        t.onMetadata(other, 1_000)
        assertTrue(id != t.playId)
    }

    @Test
    fun noPositionFromAppCountsPlayingTime() {
        val t = SessionTracker("com.netflix.ninja", "Netflix")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, null, 0, 1f, 0)
        val out = t.onPlaybackState(PlayState.PAUSED, null, 0, 0f, 120_000)
        assertEquals(120_000L, out.single().positionMs)
        assertTrue(out.single().estimated)
        // Pauza nu se numără.
        t.onPlaybackState(PlayState.PLAYING, null, 0, 1f, 500_000)
        assertEquals(150_000L, t.playedTime(530_000))
    }

    @Test
    fun screenPositionUsedWhenAppGivesNone() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PAUSED, null, 0, 0f, 0)
        t.onScreenTimes(1_500_000, 3_577_000, 1_000)
        val out = t.onPlaybackState(PlayState.STOPPED, null, 0, 0f, 2_000)
        assertEquals(1_500_000L, out.single().positionMs)
        assertTrue(!out.single().estimated)
    }

    @Test
    fun screenPositionIgnoredWhenAppGivesOne() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PAUSED, 600_000, 0, 0f, 0)
        t.onScreenTimes(10_000, null, 1_000)
        assertEquals(600_000L, t.position(1_000))
    }

    @Test
    fun untitledSessionStillSends() {
        val t = SessionTracker("com.apple.atve.androidtv.appletv", "Apple TV")
        t.onMetadata(null, 0)
        t.onPlaybackState(PlayState.PLAYING, 300_000, 0, 1f, 0)
        val out = t.onPlaybackState(PlayState.PAUSED, 312_000, 12_000, 0f, 12_000)
        assertEquals(312_000L, out.single().positionMs)
    }

    @Test
    fun adBreakSavesMoviePositionAndIgnoresPauseOrExitDuringAd() {
        val t = SessionTracker("com.amazon.amazonvideo.livingroom", "Prime Video")
        t.onMetadata(episode, 0)
        val id = t.playId
        t.onPlaybackState(PlayState.PLAYING, 900_000, 0, 1f, 0)

        // Reclama apare cu titlu de reclamă sau durată scurtă: salvăm minutul filmului (15:30).
        val ad = MediaInfo(mapOf("title" to "Reclamă"), durationMs = 30_000L)
        val preAdOut = t.onMetadata(ad, 30_000)
        assertEquals(1, preAdOut.size)
        assertEquals(SendReason.PAUSE, preAdOut[0].reason)
        assertEquals("Chapter One", preAdOut[0].media.fields["title"])
        assertEquals(930_000L, preAdOut[0].positionMs)
        assertEquals(id, preAdOut[0].playId)

        // În timpul reclamei: pauza, tick-ul sau ieșirea nu suprascriu cu 0:15 al reclamei.
        assertTrue(t.onPlaybackState(PlayState.PLAYING, 5_000, 31_000, 1f, 31_000).isEmpty())
        assertTrue(t.onPlaybackState(PlayState.PAUSED, 15_000, 41_000, 0f, 41_000).isEmpty())
        assertTrue(t.onTick(100_000).isEmpty())

        // Revine episodul: continuă același playId.
        assertTrue(t.onMetadata(episode, 105_000).isEmpty())
        assertEquals(id, t.playId)
        t.onPlaybackState(PlayState.PLAYING, 931_000, 105_000, 1f, 105_000)
        val pauseAfter = t.onPlaybackState(PlayState.PAUSED, 960_000, 134_000, 0f, 134_000)
        assertEquals(960_000L, pauseAfter.single().positionMs)
        assertEquals(id, pauseAfter.single().playId)
    }

    @Test
    fun adScreenIgnoresExitDuringAd() {
        val t = SessionTracker("com.skyshowtime.skyshowtime", "SkyShowtime")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 1_200_000, 0, 1f, 0)

        val preAd = t.onAdDetected(20_000)
        assertEquals(SendReason.PAUSE, preAd.single().reason)
        assertEquals(1_220_000L, preAd.single().positionMs)

        // Utilizatorul iese din aplicație în timpul reclamei: nu trimite STOP cu minutul reclamei.
        assertTrue(t.onPlaybackState(PlayState.STOPPED, 10_000, 25_000, 0f, 25_000).isEmpty())
        assertTrue(t.onGone(26_000).isEmpty())
    }

    @Test
    fun primeVideoAdvertisementFlagWithSameMediaIdProtectsMovieProgress() {
        val gti = "amzn1.dv.gti.b7768274-7eac-4ea7-971f-cc4c30501af4"
        val movie = MediaInfo(mapOf("media_id" to gti, "author" to "PrimeVideo"), durationMs = null)
        val adSameId = MediaInfo(mapOf("media_id" to gti, "author" to "PrimeVideo", "advertisement" to "1"), durationMs = null)

        val t = SessionTracker("com.amazon.amazonvideo.livingroom", "Prime Video")
        t.onMetadata(movie, 0)
        val id = t.playId
        t.onPlaybackState(PlayState.PLAYING, 600_000, 0, 1f, 0)

        // Prime Video setează ADVERTISEMENT=1 păstrând același MEDIA_ID: salvează 10:15, ignoră reclama.
        val out = t.onMetadata(adSameId, 15_000)
        assertEquals(SendReason.PAUSE, out.single().reason)
        assertEquals(615_000L, out.single().positionMs)
        assertTrue(t.onPlaybackState(PlayState.PAUSED, 42_000, 30_000, 0f, 30_000).isEmpty())

        // Revine filmul (fără ADVERTISEMENT=1): păstrează playId-ul.
        assertTrue(t.onMetadata(movie, 45_000).isEmpty())
        assertEquals(id, t.playId)
    }

    @Test
    fun preRollAdvertisementDoesNotCountAsMoviePlayback() {
        val gti = "amzn1.dv.gti.b7768274-7eac-4ea7-971f-cc4c30501af4"
        val adStart = MediaInfo(mapOf("media_id" to gti, "advertisement" to "1"), durationMs = null)
        val movie = MediaInfo(mapOf("media_id" to gti), durationMs = null)

        val t = SessionTracker("com.amazon.amazonvideo.livingroom", "Prime Video")
        assertTrue(t.onMetadata(adStart, 0).isEmpty())
        assertTrue(t.onPlaybackState(PlayState.PLAYING, 0, 0, 1f, 0).isEmpty())
        assertTrue(t.onPlaybackState(PlayState.PAUSED, 35_000, 35_000, 0f, 35_000).isEmpty())
        assertTrue(t.onMetadata(movie, 40_000).isEmpty())
    }

    @Test
    fun metadataClearedBeforeStopDoesNotEmitPhantomUntitledEvents() {
        val nobody = MediaInfo(mapOf("title" to "Nobody"), durationMs = 5_502_000L)
        val t = SessionTracker("com.skyshowtime.skyshowtime.google", "SkyShowtime")
        t.onMetadata(nobody, 0)
        t.onPlaybackState(PlayState.PLAYING, 580_000, 0, 1f, 0)

        // SkyShowtime golește metadatele cu o secundă înainte de STOPPED.
        val stopOut = t.onMetadata(MediaInfo(emptyMap(), null), 1_000)
        assertEquals(1, stopOut.size)
        assertEquals(SendReason.STOP, stopOut[0].reason)
        assertEquals("Nobody", stopOut[0].media.fields["title"])

        // Evenimentele STOPPED / tick imediat următoare fără titlu sunt ignorate (nu mai apar „(fără titlu)”).
        assertTrue(t.onTick(1_500).isEmpty())
        assertTrue(t.onPlaybackState(PlayState.STOPPED, 580_001, 2_000, 0f, 2_000).isEmpty())
    }

    @Test
    fun adScreenWithNoMetadataNeverEmitsStopOnDestroy() {
        val t = SessionTracker("air.com.vudu.air.DownloaderTablet", "Fandango at Home")
        t.onPlaybackState(PlayState.PLAYING, 0, 0, 1f, 0)
        assertTrue(t.onAdDetected(2_000).isEmpty())
        assertTrue(t.onGone(37_000).isEmpty())
    }

    @Test
    fun pauseAdDoesNotReplaceTitleOrPosition() {
        val t = SessionTracker("com.peacocktv.peacockandroid", "Peacock")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 600_000, 1_000, 1f, 1_000)
        val pause = t.onPlaybackState(PlayState.PAUSED, 660_000, 61_000, 0f, 61_000)
        assertEquals(1, pause.size)
        // Reclama de pauză: alt „titlu”, fără durată sau scurtă, și playerul o „redă”.
        val ad = MediaInfo(mapOf("title" to "Toyota Camry"), durationMs = 15_000L)
        assertTrue(t.onMetadata(ad, 62_500).isEmpty())
        assertTrue(t.onPlaybackState(PlayState.PLAYING, 2_000, 63_000, 1f, 63_000).isEmpty())
        assertTrue(t.onMetadata(ad.copy(durationMs = 16_000L), 64_000).isEmpty())
        assertTrue(t.onTick(200_000).isEmpty())
        assertEquals("Chapter One", t.media?.fields?.get("title"))
        // Revine episodul: același titlu și minutul de la pauză, fără STOP pe poziția reclamei.
        assertTrue(t.onMetadata(episode, 300_000).isEmpty())
        assertEquals("Chapter One", t.media?.fields?.get("title"))
        assertEquals(660_000L, t.position(300_000))
    }

    @Test
    fun newLongEpisodeWhilePausedIsNotAnAd() {
        val t = SessionTracker("p", "P")
        t.onMetadata(episode, 0)
        t.onPlaybackState(PlayState.PLAYING, 600_000, 1_000, 1f, 1_000)
        t.onPlaybackState(PlayState.PAUSED, 660_000, 61_000, 0f, 61_000)
        t.onMetadata(other, 70_000)
        assertEquals("Chapter Two", t.media?.fields?.get("title"))
    }

    @Test
    fun screenAdEndsWhenPlayerReturnsWithoutNewMetadata() {
        // Tubi: reclama apare doar pe ecran, metadatele rămân ale filmului.
        val movie = MediaInfo(mapOf("title" to "The Imitation Game"), durationMs = 114 * 60_000L)
        val t = SessionTracker("com.tubitv", "Tubi")
        t.onMetadata(movie, 0)
        t.onPlaybackState(PlayState.PLAYING, 100_000, 0, 1f, 0)
        assertEquals(SendReason.PAUSE, t.onAdDetected(8_000, fromScreen = true).single().reason)
        t.onAdDetected(40_000, fromScreen = true)
        assertTrue(t.onTick(70_000).isEmpty())
        t.onScreenAdEnded(70_000)
        val tick = t.onTick(140_000).single()
        assertEquals(SendReason.TICK, tick.reason)
        assertEquals("The Imitation Game", tick.media.fields["title"])
        assertEquals(178_000L, tick.positionMs)
    }

    @Test
    fun screenAdEndsWhenSessionPositionMovesPastIt() {
        val movie = MediaInfo(mapOf("title" to "The Imitation Game"), durationMs = 114 * 60_000L)
        val t = SessionTracker("com.tubitv", "Tubi")
        t.onMetadata(movie, 0)
        t.onPlaybackState(PlayState.PLAYING, 100_000, 0, 1f, 0)
        t.onAdDetected(8_000, fromScreen = true)
        val pause = t.onPlaybackState(PlayState.PAUSED, 170_000, 120_000, 0f, 120_000)
        assertEquals(SendReason.PAUSE, pause.single().reason)
        assertEquals(170_000L, pause.single().positionMs)
    }

    @Test
    fun screenAdStillShowingKeepsBreak() {
        val movie = MediaInfo(mapOf("title" to "The Imitation Game"), durationMs = 114 * 60_000L)
        val t = SessionTracker("com.tubitv", "Tubi")
        t.onMetadata(movie, 0)
        t.onPlaybackState(PlayState.PLAYING, 100_000, 0, 1f, 0)
        t.onAdDetected(8_000, fromScreen = true)
        t.onAdDetected(30_000, fromScreen = true)
        t.onScreenAdEnded(31_000) // o clipă fără eticheta reclamei, între două reclame
        assertTrue(t.onTick(90_000).isEmpty())
    }
}
