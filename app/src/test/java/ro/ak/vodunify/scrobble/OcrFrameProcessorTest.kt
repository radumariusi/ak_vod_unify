package ro.ak.vodunify.scrobble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.scrobble.OcrFrameMeta
import ro.ak.vodunify.core.scrobble.OcrLineExtractor
import ro.ak.vodunify.core.scrobble.OcrScreenParser
import ro.ak.vodunify.core.scrobble.OcrSessionReplayer
import ro.ak.vodunify.core.scrobble.OcrWord
import ro.ak.vodunify.core.scrobble.RecognizedOcrFrame

class OcrFrameProcessorTest {
    private fun min(m: Int, s: Int) = (m * 60 + s) * 1000L

    private fun meta(
        id: String,
        at: Long,
        sessionId: String = "s1",
        lastSeenAt: Long = at,
        ended: Boolean = false,
    ) = OcrFrameMeta(
        id = id,
        sessionId = sessionId,
        pkg = "com.debridstream.tv",
        app = "DebridStream",
        at = at,
        elapsedMs = at,
        lastSeenAt = lastSeenAt,
        ended = ended,
    )

    @Test
    fun horizontalGapSplitsLeftAndRightHudElements() {
        val words = listOf(
            OcrWord("MobLand", left = 40, top = 20, right = 180, bottom = 50),
            OcrWord("12:46", left = 700, top = 22, right = 770, bottom = 50),
            OcrWord("AM", left = 778, top = 22, right = 820, bottom = 50),
            OcrWord("43:53", left = 40, top = 420, right = 110, bottom = 445),
            OcrWord("02:12", left = 740, top = 420, right = 810, bottom = 445),
        )
        val lines = OcrLineExtractor.extractLines(words)
        assertEquals(listOf("MobLand", "12:46 AM", "43:53", "02:12"), lines)
    }

    @Test
    fun parsesDebridStreamEpisodeAndTimesWithEndsAt() {
        val lines = listOf(
            "MobLand",
            "S2:E10 - The Queen Is Dead",
            "FHD",
            "3.2 GB (10 Mb/s)",
            "torbox",
            "12:46 AM",
            "Ends at 12:48 AM",
            "43:53",
            "02:12",
            "English (5.1)",
            "Episodes",
        )
        val guess = OcrScreenParser.parseGuess(lines, "DebridStream")
        val times = OcrScreenParser.parseTimes(lines)
        assertEquals("MobLand", guess?.title)
        assertEquals("S2:E10 - The Queen Is Dead", guess?.subtitle)
        assertEquals(min(43, 53), times.positionMs)
        assertEquals(min(46, 5), times.durationMs)
        assertEquals(min(2, 12), times.remainingMs)
    }

    @Test
    fun ignoresBrowseMenuWithoutPlaybackTimes() {
        val browse = RecognizedOcrFrame(
            meta("f1", at = 10_000L, lastSeenAt = 60_000L, ended = true),
            listOf("DebridStream", "Home", "Movies", "Series", "Trending", "MobLand"),
        )
        val events = OcrSessionReplayer.buildEvents(listOf(browse))
        assertTrue(events.isEmpty())
    }

    @Test
    fun singleOpeningOsdAdvancesToExitTime() {
        val opening = RecognizedOcrFrame(
            meta("f1", at = 0L, lastSeenAt = min(45, 0), ended = true),
            listOf("MobLand", "S2:E10 - The Queen Is Dead", "12:00 AM", "Ends at 12:46 AM", "00:07", "45:58"),
        )
        val events = OcrSessionReplayer.buildEvents(listOf(opening))
        assertEquals(1, events.size)
        val e = events.single()
        assertEquals("stop", e.reason)
        assertEquals("MobLand", e.fields["title"])
        assertEquals("S2:E10 - The Queen Is Dead", e.fields["display_subtitle"])
        assertEquals("screen", e.fields["title_source"])
        assertEquals(min(46, 5), e.durationMs)
        assertEquals(min(45, 7), e.positionMs)
    }

    @Test
    fun returningToBrowseMenuStopsPlaybackAtMenuTimestamp() {
        val frames = listOf(
            RecognizedOcrFrame(
                meta("f1", at = 0L),
                listOf("Dune: Part Two", "4K", "12:00 AM", "Ends at 02:46 AM", "00:10", "02:46:00"),
            ),
            RecognizedOcrFrame(
                meta("f2", at = min(5, 0), lastSeenAt = min(40, 0), ended = true),
                listOf("Home", "Movies", "Series", "Continue Watching", "Trending"),
            ),
        )
        val events = OcrSessionReplayer.buildEvents(frames)
        assertEquals(1, events.size)
        assertEquals("stop", events.single().reason)
        assertEquals("Dune: Part Two", events.single().fields["title"])
        assertEquals(min(5, 10), events.single().positionMs)
    }

    @Test
    fun backToBackEpisodesEmitTwoEvents() {
        val frames = listOf(
            RecognizedOcrFrame(
                meta("f1", at = 0L),
                listOf("MobLand", "S2:E10 - The Queen Is Dead", "12:00 AM", "Ends at 12:46 AM", "00:05", "46:00"),
            ),
            RecognizedOcrFrame(
                meta("f2", at = min(46, 0), lastSeenAt = min(90, 0), ended = true),
                listOf("MobLand", "S2:E11 - Next Episode", "12:46 AM", "Ends at 01:32 AM", "00:10", "45:50"),
            ),
        )
        val events = OcrSessionReplayer.buildEvents(frames)
        assertEquals(2, events.size)
        assertEquals("S2:E10 - The Queen Is Dead", events[0].fields["display_subtitle"])
        assertEquals(min(46, 5), events[0].positionMs)
        assertEquals("S2:E11 - Next Episode", events[1].fields["display_subtitle"])
        assertEquals(min(44, 10), events[1].positionMs)
    }
}
