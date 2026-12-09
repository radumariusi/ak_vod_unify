package ro.ak.vodunify.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.tmdb.TmdbImages

class BadgeAndStudioChallengerTest {

    @Test
    fun badgeShapeForPackageHandlesNullBlankMixedCaseAndUnknownPackagesGracefully() {
        // R6: Pachete nule, goale sau necunoscute -> STANDARD (fără crash, formă standard)
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage(null))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage(""))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage("   "))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage("com.unknown.player"))
        assertEquals(BadgeShapeKind.STANDARD, badgeShapeForPackage("ro.ak.vodunify"))

        // Stremio în diverse formate de case și prefixe -> DIAMOND (romb)
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("com.stremio.one"))
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("COM.STREMIO.ONE"))
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("com.STREMIO.tv"))
        assertEquals(BadgeShapeKind.DIAMOND, badgeShapeForPackage("stremio"))

        // Wuplay în diverse formate de case și prefixe -> CIRCLE (cerc)
        assertEquals(BadgeShapeKind.CIRCLE, badgeShapeForPackage("com.wuplay"))
        assertEquals(BadgeShapeKind.CIRCLE, badgeShapeForPackage("APP.WUPLAY.ANDROID"))
        assertEquals(BadgeShapeKind.CIRCLE, badgeShapeForPackage("wuplay"))
    }

    @Test
    fun adaptiveCropBoundsWithExtremeOrInvalidInputsIsResilient() {
        // Dimensiuni zero sau negative
        val zero = adaptiveCropBounds(width = 0, height = 0, insetFraction = 0.14f)
        assertEquals(BadgeCropRect(0, 0, 1, 1), zero)
        assertEquals(1, zero.width)
        assertEquals(1, zero.height)

        val negative = adaptiveCropBounds(width = -10, height = -20, insetFraction = 0.14f)
        assertEquals(1, negative.width)
        assertEquals(1, negative.height)

        // Dimensiuni 1x1 și 2x2
        val one = adaptiveCropBounds(width = 1, height = 1, insetFraction = 0.14f)
        assertEquals(1, one.width)
        assertEquals(1, one.height)

        val two = adaptiveCropBounds(width = 2, height = 2, insetFraction = 0.14f)
        assertEquals(2, two.width)
        assertEquals(2, two.height)

        // Inset fraction negativ sau zero
        val noInset = adaptiveCropBounds(width = 100, height = 100, insetFraction = 0f)
        assertEquals(BadgeCropRect(0, 0, 100, 100), noInset)

        val negativeInset = adaptiveCropBounds(width = 100, height = 100, insetFraction = -0.5f)
        assertEquals(BadgeCropRect(0, 0, 100, 100), negativeInset)

        // Inset fraction extrem de mare (>= 0.5f)
        val highInset = adaptiveCropBounds(width = 100, height = 100, insetFraction = 0.9f)
        assertTrue("Crop width trebuie să fie pozitiv chiar și cu inset extrem", highInset.width > 0)
        assertTrue("Crop height trebuie să fie pozitiv chiar și cu inset extrem", highInset.height > 0)
    }

    @Test
    fun tmdbImagesLogoReturnsW500HdResolutionAndHandlesInvalidOrNullPaths() {
        // R8: Rezoluție HD w500 pentru claritate optimă pe TV
        assertEquals("https://image.tmdb.org/t/p/w500/warner_bros.png", TmdbImages.logo("/warner_bros.png"))
        assertEquals("https://image.tmdb.org/t/p/w500/hbo.png", TmdbImages.logo("hbo.png"))

        // R8: Fallback pe URL-uri invalide, nule sau goale
        assertNull(TmdbImages.logo(null))
        assertNull(TmdbImages.logo(""))
        assertNull(TmdbImages.logo("   "))
        assertNull(TmdbImages.logo("\t\n"))
    }

    @Test
    fun tvBackdropUrlEdgeCases() {
        // R2: Upgraded la w1280 pentru claritate TV
        assertEquals("https://image.tmdb.org/t/p/w1280/backdrop.jpg", tvBackdropUrl("https://image.tmdb.org/t/p/w780/backdrop.jpg"))
        assertEquals("https://image.tmdb.org/t/p/w1280/backdrop.jpg", tvBackdropUrl("https://image.tmdb.org/t/p/w1280/backdrop.jpg"))

        // URL null sau extern non-TMDb rămâne neschimbat
        assertNull(tvBackdropUrl(null))
        assertEquals("https://custom-cdn.com/images/poster.jpg", tvBackdropUrl("https://custom-cdn.com/images/poster.jpg"))
    }

    @Test
    fun studioMonogramAlgorithmResilience() {
        // Reproducere și verificare a contractului algoritmului de monogramă din DetailsScreen:
        // name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1).uppercase() }
        fun extractMonogram(name: String): String =
            name.trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString("") { it.take(1).uppercase() }

        assertEquals("", extractMonogram(""))
        assertEquals("", extractMonogram("   "))
        assertEquals("N", extractMonogram("Netflix"))
        assertEquals("WB", extractMonogram("Warner Bros."))
        assertEquals("WD", extractMonogram("Walt Disney Studios Motion Pictures"))
        assertEquals("2C", extractMonogram("20th Century Studios"))
        assertEquals("ȘT", extractMonogram("Știri TV"))
    }
}
