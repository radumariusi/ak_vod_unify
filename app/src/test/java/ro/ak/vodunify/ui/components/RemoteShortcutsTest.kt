package ro.ak.vodunify.ui.components

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.model.EpisodeEntry
import ro.ak.vodunify.core.calendar.model.Region
import ro.ak.vodunify.core.calendar.time.RomaniaTime
import ro.ak.vodunify.ui.calendar.CalendarChannelKeyAction
import ro.ak.vodunify.ui.calendar.CalendarItem
import ro.ak.vodunify.ui.calendar.PressableCardKeyAction
import ro.ak.vodunify.ui.calendar.resolveCalendarChannelKey
import ro.ak.vodunify.ui.calendar.resolvePressableCardKey
import ro.ak.vodunify.ui.calendar.selectCalendarPlayTarget
import ro.ak.vodunify.ui.calendar.toItem
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class RemoteShortcutsTest {

    @Test
    fun focusCardRoutesMenuInfoAndPlayWithAndWithoutLongClick() {
        assertEquals(
            FocusCardKeyAction.LONG_CLICK to false,
            resolveFocusCardPreviewKey(Key.Menu, KeyEventType.KeyDown, 0, hasLongClick = true, hasPlay = false, longAlreadyFired = false),
        )
        assertEquals(
            FocusCardKeyAction.LONG_CLICK to false,
            resolveFocusCardPreviewKey(Key.Info, KeyEventType.KeyDown, 0, hasLongClick = true, hasPlay = false, longAlreadyFired = false),
        )
        assertEquals(
            FocusCardKeyAction.NONE to false,
            resolveFocusCardPreviewKey(Key.Menu, KeyEventType.KeyDown, 1, hasLongClick = true, hasPlay = true, longAlreadyFired = false),
        )
        // Crucial: when onLongClick == null and onPlay != null, Play still routes cleanly!
        assertEquals(
            FocusCardKeyAction.PLAY to false,
            resolveFocusCardPreviewKey(Key.MediaPlay, KeyEventType.KeyDown, 0, hasLongClick = false, hasPlay = true, longAlreadyFired = false),
        )
        assertEquals(
            FocusCardKeyAction.PLAY to false,
            resolveFocusCardPreviewKey(Key.MediaPlayPause, KeyEventType.KeyDown, 0, hasLongClick = true, hasPlay = true, longAlreadyFired = false),
        )
        assertEquals(
            FocusCardKeyAction.NONE to false,
            resolveFocusCardPreviewKey(Key.Menu, KeyEventType.KeyDown, 0, hasLongClick = false, hasPlay = true, longAlreadyFired = false),
        )
    }

    @Test
    fun focusCardPreservesCenterLongPressAndClickState() {
        val (downAction, downLong) = resolveFocusCardPreviewKey(
            Key.DirectionCenter, KeyEventType.KeyDown, 0, hasLongClick = true, hasPlay = true, longAlreadyFired = false,
        )
        assertEquals(FocusCardKeyAction.CONSUME_ONLY, downAction)
        assertFalse(downLong)

        val (repeatAction, repeatLong) = resolveFocusCardPreviewKey(
            Key.DirectionCenter, KeyEventType.KeyDown, 1, hasLongClick = true, hasPlay = true, longAlreadyFired = downLong,
        )
        assertEquals(FocusCardKeyAction.LONG_CLICK, repeatAction)
        assertTrue(repeatLong)

        val (upAfterLongAction, upAfterLongState) = resolveFocusCardPreviewKey(
            Key.DirectionCenter, KeyEventType.KeyUp, 0, hasLongClick = true, hasPlay = true, longAlreadyFired = repeatLong,
        )
        assertEquals(FocusCardKeyAction.CONSUME_ONLY, upAfterLongAction)
        assertFalse(upAfterLongState)

        val (shortUpAction, _) = resolveFocusCardPreviewKey(
            Key.Enter, KeyEventType.KeyUp, 0, hasLongClick = true, hasPlay = true, longAlreadyFired = false,
        )
        assertEquals(FocusCardKeyAction.CLICK, shortUpAction)
    }

    @Test
    fun pressableCardRoutesMenuPlayAndCanceledLongPress() {
        assertEquals(
            PressableCardKeyAction.MENU to false,
            resolvePressableCardKey(Key.Menu, KeyEventType.KeyDown, 0, 0, hasMenu = true, hasPlay = true, longAlreadyFired = false),
        )
        assertEquals(
            PressableCardKeyAction.LONG_CLICK to false,
            resolvePressableCardKey(Key.Info, KeyEventType.KeyDown, 0, 0, hasMenu = false, hasPlay = true, longAlreadyFired = false),
        )
        assertEquals(
            PressableCardKeyAction.PLAY to false,
            resolvePressableCardKey(Key.MediaPlay, KeyEventType.KeyDown, 0, 0, hasMenu = true, hasPlay = true, longAlreadyFired = false),
        )
        assertEquals(
            PressableCardKeyAction.PLAY to false,
            resolvePressableCardKey(Key.MediaPlayPause, KeyEventType.KeyDown, 0, 0, hasMenu = false, hasPlay = true, longAlreadyFired = false),
        )
        assertEquals(
            PressableCardKeyAction.CONSUME_ONLY to false,
            resolvePressableCardKey(
                Key.DirectionCenter,
                KeyEventType.KeyUp,
                0,
                KeyEvent.FLAG_CANCELED_LONG_PRESS,
                hasMenu = true,
                hasPlay = true,
                longAlreadyFired = false,
            ),
        )
    }

    @Test
    fun selectCalendarPlayTargetPicksFirstUnwatchedEpisodeMember() {
        fun epItem(ep: Int, watched: Boolean): CalendarItem = EpisodeEntry(
            showId = 10,
            showName = "Serial",
            posterUrl = null,
            stillUrl = null,
            seasonNumber = 1,
            episodeNumber = ep,
            episodeTitle = "Ep $ep",
            overview = null,
            releaseAt = ZonedDateTime.of(LocalDate.of(2026, 12, 1), LocalTime.of(20, 0), RomaniaTime.ZONE),
            timeIsApproximate = false,
            watchOn = null,
            watchRegion = Region.RO,
            availability = emptyList(),
            tmdbRating = 8.0,
            tmdbVotes = 100,
            imdbId = null,
            categories = emptySet(),
            isSeasonPremiere = false,
            isNewShow = false,
            isFollowed = true,
        ).toItem(watched)

        val e1 = epItem(1, watched = true)
        val e2 = epItem(2, watched = false)
        val e3 = epItem(3, watched = false)
        val grouped = e1.copy(episodeMembers = listOf(e1, e2, e3))
        assertEquals(e2.key, selectCalendarPlayTarget(grouped).key)

        val allWatched = e1.copy(episodeMembers = listOf(e1, epItem(2, watched = true)))
        assertEquals(e1.key, selectCalendarPlayTarget(allWatched).key)

        assertEquals(e3.key, selectCalendarPlayTarget(e3).key)
    }

    @Test
    fun calendarChannelKeysRouteNextAndPreviousWithoutRepeats() {
        assertEquals(CalendarChannelKeyAction.NEXT, resolveCalendarChannelKey(Key.ChannelUp, KeyEventType.KeyDown, 0))
        assertEquals(CalendarChannelKeyAction.PREVIOUS, resolveCalendarChannelKey(Key.ChannelDown, KeyEventType.KeyDown, 0))
        assertEquals(CalendarChannelKeyAction.NONE, resolveCalendarChannelKey(Key.ChannelUp, KeyEventType.KeyDown, 1))
        assertEquals(CalendarChannelKeyAction.NONE, resolveCalendarChannelKey(Key.ChannelDown, KeyEventType.KeyUp, 0))
        assertEquals(CalendarChannelKeyAction.NONE, resolveCalendarChannelKey(Key.DirectionUp, KeyEventType.KeyDown, 0))
    }
}
