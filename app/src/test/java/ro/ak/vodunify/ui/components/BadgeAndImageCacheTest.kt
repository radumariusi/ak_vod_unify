package ro.ak.vodunify.ui.components

import androidx.compose.ui.graphics.Color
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

    @Test
    fun prefetchLandscapeIndicesReturnsTargetAndNeighborsForFirstElement() {
        // La index 0: I=0, dreapta I+1=1, I+2=2; nu există I-1
        assertEquals(listOf(0, 1, 2), prefetchLandscapeIndices(focusedIndex = 0, itemsCount = 10))
    }

    @Test
    fun prefetchLandscapeIndicesReturnsTargetAndNeighborsForSecondElement() {
        // La index 1: I=1, dreapta I+1=2, I+2=3, stânga I-1=0
        assertEquals(listOf(1, 2, 3, 0), prefetchLandscapeIndices(focusedIndex = 1, itemsCount = 10))
    }

    @Test
    fun prefetchLandscapeIndicesReturnsTargetAndNeighborsForMiddleElement() {
        // La index 5: I=5, dreapta I+1=6, I+2=7, stânga I-1=4
        assertEquals(listOf(5, 6, 7, 4), prefetchLandscapeIndices(focusedIndex = 5, itemsCount = 10))
    }

    @Test
    fun prefetchLandscapeIndicesReturnsTargetAndNeighborsForLastElement() {
        // La finalul listei (index 9 din 10): I=9, nu există dreapta, stânga I-1=8
        assertEquals(listOf(9, 8), prefetchLandscapeIndices(focusedIndex = 9, itemsCount = 10))
    }

    @Test
    fun prefetchLandscapeIndicesHandlesEdgeCountsSafely() {
        // Listă cu 1 singur element
        assertEquals(listOf(0), prefetchLandscapeIndices(focusedIndex = 0, itemsCount = 1))
        // Listă goală
        assertEquals(emptyList<Int>(), prefetchLandscapeIndices(focusedIndex = 0, itemsCount = 0))
        // Index negativ
        assertEquals(emptyList<Int>(), prefetchLandscapeIndices(focusedIndex = -1, itemsCount = 5))
        // Index dincolo de capăt
        assertEquals(emptyList<Int>(), prefetchLandscapeIndices(focusedIndex = 10, itemsCount = 10))
    }

    @Test
    fun resolveActiveUnderlaySuppressesUnderlayWhenTargetIsLandscapeAndLoading() {
        // În modul landscape pe durata încărcării (!currentSuccess), underlay-ul trebuie să fie null
        // pentru a elimina afișarea posterului portrait trunchiat dedesubt.
        val underlay = resolveActiveUnderlay(
            isTargetLandscape = true,
            currentSuccess = false,
            lastSuccessModel = "https://image.tmdb.org/t/p/w500/old_portrait.jpg",
            underlayUrl = "https://image.tmdb.org/t/p/w500/old_portrait.jpg",
        )
        assertNull(underlay)
    }

    @Test
    fun resolveActiveUnderlaySuppressesUnderlayWhenTargetIsLandscapeAndSuccess() {
        val underlay = resolveActiveUnderlay(
            isTargetLandscape = true,
            currentSuccess = true,
            lastSuccessModel = "https://image.tmdb.org/t/p/w780/landscape.jpg",
            underlayUrl = null,
        )
        assertNull(underlay)
    }

    @Test
    fun resolveActiveUnderlayRetainsUnderlayWhenTargetIsPortraitAndLoading() {
        // În modul portrait normal, underlay-ul este păstrat pentru tranziție lină
        val underlay = resolveActiveUnderlay(
            isTargetLandscape = false,
            currentSuccess = false,
            lastSuccessModel = "https://image.tmdb.org/t/p/w500/portrait.jpg",
            underlayUrl = null,
        )
        assertEquals("https://image.tmdb.org/t/p/w500/portrait.jpg", underlay)
    }

    @Test
    fun resolveActiveUnderlayPreventsDoubleAsyncImageForIdenticalPortraitUrl() {
        val url = "https://image.tmdb.org/t/p/w500/same_portrait.jpg"
        // Când underlayUrl == currentUrl (cazul PosterCard/PersonalPoster portrait), NU montăm al doilea AsyncImage
        assertNull(
            resolveActiveUnderlay(
                isTargetLandscape = false,
                currentSuccess = false,
                lastSuccessModel = null,
                underlayUrl = url,
                currentUrl = url,
            ),
        )
        // Chiar și dacă lastSuccessModel are același URL ca currentUrl, nu duplicăm
        assertNull(
            resolveActiveUnderlay(
                isTargetLandscape = false,
                currentSuccess = false,
                lastSuccessModel = url,
                underlayUrl = null,
                currentUrl = url,
            ),
        )
        // Când URL-ul anterior confirmat diferă de cel nou, underlay-ul rămâne activ
        val prev = "https://image.tmdb.org/t/p/w500/prev_portrait.jpg"
        assertEquals(
            prev,
            resolveActiveUnderlay(
                isTargetLandscape = false,
                currentSuccess = false,
                lastSuccessModel = prev,
                underlayUrl = url,
                currentUrl = url,
            ),
        )
    }

    @Test
    fun resolveNetworkImagePlaceholderReturnsNeutralGrayWhenLandscapeAndLoading() {
        val bg = resolveNetworkImagePlaceholder(
            isFailed = false,
            hasFallbackText = false,
            isTargetLandscape = true,
            currentSuccess = false,
            placeholderColor = Color.Transparent,
            fallbackColor = Color(0xFF202C3D),
        )
        assertEquals(LandscapeNeutralPlaceholderColor, bg)
        assertEquals(Color(0xFF242428), bg)
    }

    @Test
    fun resolveNetworkImagePlaceholderReturnsTransparentWhenLandscapeAndSuccess() {
        val bg = resolveNetworkImagePlaceholder(
            isFailed = false,
            hasFallbackText = false,
            isTargetLandscape = true,
            currentSuccess = true,
            placeholderColor = Color.Transparent,
            fallbackColor = Color(0xFF202C3D),
        )
        assertEquals(Color.Transparent, bg)
    }

    @Test
    fun resolveNetworkImagePlaceholderReturnsFallbackColorWhenFailedWithText() {
        val fallback = Color(0xFF202C3D)
        val bg = resolveNetworkImagePlaceholder(
            isFailed = true,
            hasFallbackText = true,
            isTargetLandscape = false,
            currentSuccess = false,
            placeholderColor = Color.Transparent,
            fallbackColor = fallback,
        )
        assertEquals(fallback, bg)
    }

    @Test
    fun lruCacheEvictionMaintainsStrictMemoryBoundaryUnderHighVolumeScrolling() {
        // Simulează setul LRU `seen` din PrefetchLandscapeNeighbors și PrefetchRowImages
        val seen = LinkedHashSet<String>()
        val maxEntries = 80

        for (i in 0 until 150) {
            val url = "https://image.tmdb.org/t/p/w780/poster_$i.jpg"
            if (url in seen) continue
            if (seen.size >= maxEntries) {
                val eldest = seen.iterator()
                if (eldest.hasNext()) {
                    eldest.next()
                    eldest.remove()
                }
            }
            seen.add(url)
        }

        assertEquals("Capacitatea cache-ului de prefetch trebuie plafonată strict la 80 elemente pentru a preveni leak-ul de memorie", 80, seen.size)
        // Primele 70 de elemente (0..69) au fost evacuate
        assertFalse(seen.contains("https://image.tmdb.org/t/p/w780/poster_0.jpg"))
        assertFalse(seen.contains("https://image.tmdb.org/t/p/w780/poster_69.jpg"))
        // Ultimele 80 de elemente (70..149) sunt păstrate
        assertTrue(seen.contains("https://image.tmdb.org/t/p/w780/poster_70.jpg"))
        assertTrue(seen.contains("https://image.tmdb.org/t/p/w780/poster_149.jpg"))
    }

    @Test
    fun prefetchRowIndicesBoundaryAndFlingResilience() {
        // Rând gol sau index invalid
        assertEquals(IntRange.EMPTY, prefetchRowIndices(lastVisibleIndex = -1, totalCount = 10, ahead = 2))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(lastVisibleIndex = 0, totalCount = 0, ahead = 2))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(lastVisibleIndex = 5, totalCount = 6, ahead = 2)) // Ultimul index vizibil este capătul listei

        // Ahead 0 sau negativ
        assertEquals(IntRange.EMPTY, prefetchRowIndices(lastVisibleIndex = 2, totalCount = 10, ahead = 0))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(lastVisibleIndex = 2, totalCount = 10, ahead = -1))

        // Caz normal: la index 2 din 10, preîncarcă următoarele 2 elemente (3..4)
        assertEquals(3..4, prefetchRowIndices(lastVisibleIndex = 2, totalCount = 10, ahead = 2))

        // Caz aproape de final: la index 8 din 10, preîncarcă doar elementul 9 (nu depășește totalCount - 1)
        assertEquals(9..9, prefetchRowIndices(lastVisibleIndex = 8, totalCount = 10, ahead = 3))
    }
}
