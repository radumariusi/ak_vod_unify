package ro.ak.vodscrobbler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTextTest {
    private fun items(vararg t: String) = t.map { ScreenItem(it) }

    @Test
    fun netflixPauseScreenShowAndEpisode() {
        val g = ScreenText.guess(items("Back", "Stranger Things", "S1:E3 Chapter Three: Holly, Jolly", "12:34", "Next Episode", "Episodes"), "Netflix")
        assertEquals("Stranger Things", g!!.title)
        assertEquals("S1:E3 Chapter Three: Holly, Jolly", g.subtitle)
    }

    @Test
    fun inlineEpisodeLine() {
        val g = ScreenText.guess(items("Pause", "Slow Horses S2 E4 Cleaning Up"))
        assertEquals("Slow Horses", g!!.title)
        assertEquals("S2 E4 Cleaning Up", g.subtitle)
    }

    @Test
    fun viewIdsWin() {
        val g = ScreenText.guess(
            listOf(
                ScreenItem("Audio & Subtitles", "x:id/audio"),
                ScreenItem("Severance", "com.apple.atve:id/player_title"),
                ScreenItem("Season 2, Episode 1", "com.apple.atve:id/player_subtitle"),
            ),
        )
        assertEquals("Severance", g!!.title)
        assertEquals("Season 2, Episode 1", g.subtitle)
    }

    @Test
    fun movieIsFirstMeaningfulText() {
        val g = ScreenText.guess(items("Play", "Subtitles", "Dune: Part Two", "1:02:03", "-1:45:00"))
        assertEquals("Dune: Part Two", g!!.title)
        assertNull(g.subtitle)
    }

    @Test
    fun arvioPlayerButtonsAreNotTitles() {
        val g = ScreenText.guess(
            items(
                "Subtitles / Audio", "Subtitle Settings", "Sources", "Rewind 10s", "Play", "Forward 10s", "Aspect: Auto",
                "02:17", "2:16:24", "Pirates of the Caribbean: On Stranger Tides", "Pirates of the Caribbean: On Stranger Tides", "2011",
                "4K", "DV", "When Jack crosses paths with a woman from his past, he's not", "12:01", "Ends at 14:15",
            ),
            "ARVIO",
        )
        assertEquals("Pirates of the Caribbean: On Stranger Tides", g!!.title)
    }

    @Test
    fun onlyButtonsMeansNoGuess() {
        assertNull(ScreenText.guess(items("Play", "Pause", "Subtitles", "12:00", "Netflix"), "Netflix"))
    }

    @Test
    fun elapsedAndRemaining() {
        val t = ScreenText.times(items("12:00", "-48:00"))
        assertEquals(12 * 60_000L, t.positionMs)
        assertEquals(60 * 60_000L, t.durationMs)
    }

    @Test
    fun elapsedSlashTotal() {
        val t = ScreenText.times(items("1:02:03 / 2:10:00"))
        assertEquals(3_723_000L, t.positionMs)
        assertEquals(7_800_000L, t.durationMs)
    }

    @Test
    fun onlyRemainingUsesKnownDuration() {
        val t = ScreenText.times(items("−45:00"))
        assertNull(t.positionMs)
        assertEquals(15 * 60_000L, t.position(60 * 60_000L))
    }

    @Test
    fun seekBarInSecondsOrMillis() {
        val s = ScreenText.times(emptyList(), listOf(ScreenRange(600f, 3_600f, false)))
        assertEquals(600_000L, s.positionMs)
        assertEquals(3_600_000L, s.durationMs)
        val ms = ScreenText.times(emptyList(), listOf(ScreenRange(600_000f, 3_577_000f, false)))
        assertEquals(600_000L, ms.positionMs)
        assertEquals(3_577_000L, ms.durationMs)
    }

    @Test
    fun ignoresClockInsideSentences() {
        assertTrue(ScreenText.times(items("New episode Friday at 12:30 PM")).isEmpty)
    }

    @Test
    fun playButton() {
        assertTrue(ScreenText.hasPlayButton(items("Stranger Things", "Play", "Episodes")))
        assertTrue(ScreenText.hasPlayButton(items("Reda episodul 3")))
        assertFalse(ScreenText.hasPlayButton(items("Stranger Things", "My List")))
    }

    @Test
    fun appleTvSeasonCommaEpisodeThenShowLast() {
        val g = ScreenText.guess(
            items("ATVE.ScreenReader.Loading", "S1, E1 · I’m Robbing the House on Christmas Eve While the Family’s at Mass, 12 12 12"),
            "Apple TV",
        )
        assertEquals("12 12 12", g!!.title)
        assertEquals("S1, E1 · I’m Robbing the House on Christmas Eve While the Family’s at Mass", g.subtitle)
    }

    @Test
    fun seasonAloneIsNeverTheTitle() {
        val g = ScreenText.guess(items("Severance", "S2, E3 Who Is Alive?"))
        assertEquals("Severance", g!!.title)
    }

    @Test
    fun resourceKeysAreIgnored() {
        assertNull(ScreenText.guess(items("ATVE.ScreenReader.Loading")))
    }

    @Test
    fun adScreenDetectsRealAdsAndIgnoresSeekbarMarkers() {
        assertTrue(ScreenText.isAdScreen(items("Ad 1 of 2", "0:15")))
        assertTrue(ScreenText.isAdScreen(items("Ad 1 of 1. This ad will end in", "00:35")))
        assertTrue(ScreenText.isAdScreen(items("Your video will resume after the ad")))
        assertTrue(ScreenText.isAdScreen(items("Reclamă", "Skip ad")))
        assertFalse(
            ScreenText.isAdScreen(
                items("The End of Oak Street", "ad_marker_1|{\"adStartTime\":0,\"adDuration\":50000}", "15:05"),
            ),
        )
    }

    @Test
    fun ignoresChannelGuideAndDpadButtons() {
        assertNull(ScreenText.guess(items("DPAD Top Button", "DPAD Left Button", "peacocktv"), "Peacock TV"))
        assertEquals("Gunsmoke", ScreenText.guess(items("Channel Guide", "Live TV", "Gunsmoke"), "Pluto TV")!!.title)
    }

    @Test
    fun ignoresScheduleRangesAndDetectsDoubleSpaceAds() {
        assertTrue(ScreenText.times(items("Live", "00:00 - 02:00")).isEmpty)
        // Sling: intervalul programului din ghid, nu minut/durată.
        assertTrue(ScreenText.times(items("Blitz", "FilmRise Action", "3:24-5:14PM")).isEmpty)
        assertTrue(ScreenText.times(items("Ghosts", "LIVE", "10:13-10:36PM", "S5 E2: Viking Wedding")).isEmpty)
        assertTrue(ScreenText.isAdScreen(items("AD  1 of 4")))
        assertTrue(ScreenText.hasPlayButton(items("Las Fierbinți", "Redare episod")))
        assertNull(ScreenText.guess(items("6 EPISODES", "58MIN", "TV-MA")))
    }

    @Test
    fun tubiPausedPlayerTitleBeatsRecommendation() {
        val g = ScreenText.guess(
            listOf(
                ScreenItem("Hide player controls", "com.tubitv:id/player_view"),
                ScreenItem("Taboo", "com.tubitv:id/title_info"),
                ScreenItem("S01:E02 - Episode 2", "com.tubitv:id/episode_info"),
                ScreenItem("Pause", "com.tubitv:id/center_pause_icon"),
                ScreenItem("07:14", "com.tubitv:id/exo_tv_position"),
                ScreenItem("-52:25", "com.tubitv:id/exo_countdown_duration"),
                ScreenItem("Lawless", "com.tubitv:id/title"),
            ),
            "Tubi",
        )
        assertEquals("Taboo", g?.title)
        assertEquals("S01:E02 - Episode 2", g?.subtitle)
    }

    @Test
    fun tubiAdTailAndRatingBadge() {
        assertTrue(
            ScreenText.isAdScreen(
                listOf(ScreenItem("Show player controls", "com.tubitv:id/player_view"), ScreenItem("00:12", "com.tubitv:id/view_ad_remaining_time")),
            ),
        )
        assertFalse(
            ScreenText.isAdScreen(
                listOf(ScreenItem("Ad break starts in", "com.tubitv:id/view_tubi_ad_countdown_label"), ScreenItem("4s", "com.tubitv:id/view_tubi_ad_countdown_time")),
            ),
        )
        assertNull(
            ScreenText.guess(
                listOf(ScreenItem("Show player controls", "com.tubitv:id/player_view"), ScreenItem("RATED", "com.tubitv:id/rating_rated"), ScreenItem("PG-13", "com.tubitv:id/rating_text_view")),
                "Tubi",
            ),
        )
    }

    @Test
    fun plutoPlayerTitleBeatsSuggestionCarousel() {
        val g = ScreenText.guess(
            listOf(
                ScreenItem("2h 13m left", "tv.pluto.android:id/time_left"),
                ScreenItem("Rocky", "tv.pluto.android:id/content_title_selected"),
                ScreenItem("Rocky", "tv.pluto.android:id/content_title_not_selected"),
                ScreenItem("Movie", "tv.pluto.android:id/content_type"),
                ScreenItem("Pause, button", "tv.pluto.android:id/play_pause_button"),
                ScreenItem("A Star Is Born (2018)", "tv.pluto.android:id/content_title"),
                ScreenItem("0:02:11", "tv.pluto.android:id/current_time_label"),
            ),
            "Pluto TV",
        )
        assertEquals("A Star Is Born (2018)", g?.title)
    }

    @Test
    fun overlayBadgesAndImageLabelsAreNotTitles() {
        assertEquals(null, ScreenText.guess(items("On Now", "Info, button", "Loading Pluto TV", "Picture of home header logo."), "Pluto TV"))
    }

    @Test
    fun appleTvSkipButtonIsNotATitle() {
        assertEquals(null, ScreenText.guess(items("Skip"), "Apple TV"))
    }

    @Test
    fun appleTvYearCommaTitleBecomesTitleWithYear() {
        assertEquals("Way of the Warrior Kid (2026)", ScreenText.guess(items("2026, Way of the Warrior Kid", "Playback Controls"), "Apple TV")?.title)
    }

    @Test
    fun appleTvDetailsPageUsesRatedLineNotStaleShelfText() {
        val page = items(
            "Silo",
            ", In 1984, Maximo Gallardo’s dream comes true when he gets t",
            "Oct 8, 2021",
            "36 minutes and 7 seconds",
            "Acapulco, Comedy, Romance, Rated TV-14, Play First Episode",
            "Add to Watchlist",
            "More Info",
            "EPISODE 1, Pilot, When he’s hired at Acapulco’s hottest reso",
        )
        assertEquals("Acapulco", ScreenText.guess(page, "Apple TV")?.title)
        assertTrue(ScreenText.hasPlayButton(page))
    }

    @Test
    fun continueShelfIsNotAPlayButton() {
        assertFalse(ScreenText.hasPlayButton(items("Presumed Innocent, Continue, Playback Progress: 3%, 46 minutes remaining")))
    }

    @Test
    fun curiosityStreamPlayerTitleAndTimes() {
        val screen = listOf(
            ScreenItem("CURRENTLY WATCHING", "styled-text"),
            ScreenItem("Out of the Cradle", "styled-heading"),
            ScreenItem("How did humanity's earliest ancestors evolve into one of the", "styled-text"),
            ScreenItem("0:08:26"),
            ScreenItem("0:08:26", "styled-text"),
            ScreenItem("1:56:39"),
            ScreenItem("UP NEXT"),
            ScreenItem("Play", "play-button"),
        )
        assertEquals("Out of the Cradle", ScreenText.guess(screen, "Curiosity Stream")?.title)
        val t = ScreenText.times(screen)
        assertEquals(506_000L, t.positionMs)
        assertEquals(6_999_000L, t.durationMs)
    }

    @Test
    fun xumoLiveGuideClockIsNotAPlayerMinute() {
        val guide = listOf(
            ScreenItem("Live guide", "live_guide_title"),
            ScreenItem("3:51p", "live_guide_header_time"),
            ScreenItem("Sat 3:30p"),
            ScreenItem("4:00p"),
            ScreenItem("4:30p"),
            ScreenItem("Recommended", "live_guide_genre_title"),
        )
        val t = ScreenText.times(guide)
        assertNull(t.positionMs)
        assertNull(t.durationMs)
    }

    @Test
    fun fawesomeEpisodeLineAndMoodTags() {
        val g = ScreenText.guess(
            listOf(
                ScreenItem("S01 E01 - Vanished - Departure", "text_view_title"),
                ScreenItem("Suspenseful  •  Mysterious  •  Intriguing", "text_view_mood_tags"),
                ScreenItem("2019", "text_view_year"),
            ),
            "Fawesome - Movies & TV Shows",
        )
        assertEquals("Departure", g?.title)
        assertEquals("S01 E01 - Vanished", g?.subtitle)
    }

    @Test
    fun curiositySeasonInParensWithEpisode() {
        val g = ScreenText.guess(
            listOf(
                ScreenItem("CURRENTLY WATCHING", "styled-text"),
                ScreenItem("Ancient Earth (Season 2)", "styled-heading"),
                ScreenItem("Episode 1", "styled-text"),
                ScreenItem("What Killed the Giant Insects?", "styled-text"),
            ),
            "Curiosity Stream",
        )
        assertEquals("Ancient Earth", g?.title)
        assertEquals("S2 E1 · What Killed the Giant Insects?", g?.subtitle)
    }

    @Test
    fun slingDetailsPageYear() {
        val page = listOf(
            ScreenItem("FilmRise Free Movies|Linear|FILRMOV", "channel-logo"),
            ScreenItem("Blitz", "details-header-title"),
            ScreenItem("2011", "metaData-0"),
            ScreenItem("Thriller", "metaData-1"),
            ScreenItem("Nov 27"),
        )
        assertEquals(2011, ScreenText.yearOf(page))
        assertNull(ScreenText.yearOf(items("Blitz", "2011", "1985")))
        assertNull(ScreenText.yearOf(items("Blitz", "1:50:00")))
    }
}
