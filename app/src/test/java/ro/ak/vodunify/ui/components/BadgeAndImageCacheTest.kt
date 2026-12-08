package ro.ak.vodunify.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.calendar.tmdb.CalendarImages
import ro.ak.vodunify.core.tmdb.TmdbImages

class BadgeAndImageCacheTest {

    @Test
    fun tvServiceBadgesStayAt16Dp() {
        assertEquals(16.dp, BadgeHeight)
        assertEquals(16.dp, ServiceBadgeHeightTv)
    }

    @Test
    fun adaptiveCropBoundsTrimsOuterSafeZoneSymmetrically() {
        val crop = adaptiveCropBounds(width = 96, height = 96, insetFraction = 0.14f)
        assertEquals(BadgeCropRect(13, 13, 83, 83), crop)
        assertEquals(70, crop.width)
        assertEquals(70, crop.height)
    }

    @Test
    fun adaptiveCropBoundsHandlesTinyDimensionsSafely() {
        assertEquals(BadgeCropRect(0, 0, 2, 2), adaptiveCropBounds(2, 2, 0.14f))
        assertEquals(BadgeCropRect(0, 0, 1, 1), adaptiveCropBounds(0, 0, 0.14f))
        assertEquals(BadgeCropRect(0, 0, 64, 64), adaptiveCropBounds(64, 64, 0f))
    }

    @Test
    fun tvBackdropUrlDownscalesW1280ToW780() {
        assertEquals(
            "https://image.tmdb.org/t/p/w780/abc.jpg",
            tvBackdropUrl("https://image.tmdb.org/t/p/w1280/abc.jpg"),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w780/already.jpg",
            tvBackdropUrl("https://image.tmdb.org/t/p/w780/already.jpg"),
        )
        assertNull(tvBackdropUrl(null))
    }

    @Test
    fun serviceLogosUseW92AcrossCatalogAndCalendar() {
        assertEquals("https://image.tmdb.org/t/p/w92/netflix.png", TmdbImages.logo("/netflix.png"))
        assertEquals("https://image.tmdb.org/t/p/w92/netflix.png", CalendarImages.logo("/netflix.png"))
    }
}
