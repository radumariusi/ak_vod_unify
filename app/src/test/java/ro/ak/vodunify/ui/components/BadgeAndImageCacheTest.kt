package ro.ak.vodunify.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.calendar.tmdb.CalendarImages
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.tmdb.TmdbImages
import ro.ak.vodunify.ui.home.PersonalItem
import ro.ak.vodunify.ui.home.wideBadge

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
    fun hasOpaqueCornersDetectsShapedTransparentIcons() {
        assertTrue(hasOpaqueCorners(255, 255, 255, 255))
        assertFalse(hasOpaqueCorners(0, 255, 255, 255))
        assertFalse(hasOpaqueCorners(255, 120, 255, 255))
        assertFalse(hasOpaqueCorners(0, 0, 0, 0))
    }

    @Test
    fun tvBackdropUrlPreservesHdW1280() {
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/abc.jpg",
            tvBackdropUrl("https://image.tmdb.org/t/p/w1280/abc.jpg"),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/upgraded.jpg",
            tvBackdropUrl("https://image.tmdb.org/t/p/w780/upgraded.jpg"),
        )
        assertNull(tvBackdropUrl(null))
    }

    @Test
    fun serviceLogosResolutionAcrossCatalogAndCalendar() {
        assertEquals("https://image.tmdb.org/t/p/w500/netflix.png", TmdbImages.logo("/netflix.png"))
        assertEquals("https://image.tmdb.org/t/p/w92/netflix.png", CalendarImages.logo("/netflix.png"))
    }

    @Test
    fun wideBadgeFallsBackToInProgressWhenPackageIsMissing() {
        val withoutPkg = PersonalItem(
            key = "resume:1",
            kind = TitleKind.MOVIE,
            tmdbId = 10L,
            title = "Test",
            subtitle = "45%",
            backdropUrl = null,
            posterUrl = null,
            progress = 0.45f,
            showsProgress = true,
            appPackage = null,
        )
        assertEquals(BadgeSpec.InProgress, wideBadge(withoutPkg))

        val blankPkg = withoutPkg.copy(appPackage = "  ")
        assertEquals(BadgeSpec.InProgress, wideBadge(blankPkg))

        val withPkg = withoutPkg.copy(appPackage = "com.netflix.ninja")
        assertEquals(BadgeSpec.PlaybackSource("com.netflix.ninja"), wideBadge(withPkg))
    }

    @Test
    fun iconPackageCandidatesIncludeSiblingPackagesWithRequestedFirst() {
        assertEquals(
            listOf("com.debridstream", "com.debridstream.tv", "com.debridstream.app"),
            iconPackageCandidates("com.debridstream"),
        )
        assertEquals(
            listOf("com.unknown.player"),
            iconPackageCandidates("com.unknown.player"),
        )
    }

    @Test
    fun stremioAndWuplayNativeBadgeShapesMatchSpecR6() {
        // R6: Stremio = diamond (romb), Wuplay = circle (cerc), restul = standard
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("com.stremio.one"))
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("com.stremio.tv"))
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("stremio"))

        assertEquals(BadgeShapeKind.CIRCLE, badgeShapeForPackage("com.wuplay"))
        assertEquals(BadgeShapeKind.CIRCLE, badgeShapeForPackage("app.wuplay"))
        assertEquals(BadgeShapeKind.CIRCLE, badgeShapeForPackage("wuplay"))

        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage("com.netflix.ninja"))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage("com.amazon.amazonvideo.livingroom"))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage("com.disney.disneyplus"))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage(null))
    }
}
