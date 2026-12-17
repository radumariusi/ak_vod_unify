package ro.ak.vodunify.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.DiscoverGenreResolver
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.ResolvedGenreFilter
import ro.ak.vodunify.core.catalog.TitleKind

class DiscoverGenreResolverTest {

    @Test
    fun nullGenreIdResolvesToEmptyFilterSupported() {
        val movieRes = DiscoverGenreResolver.resolve(null, TitleKind.MOVIE)
        assertEquals(ResolvedGenreFilter(withGenres = null, withKeywords = null, supported = true), movieRes)

        val tvRes = DiscoverGenreResolver.resolve(null, TitleKind.TV)
        assertEquals(ResolvedGenreFilter(withGenres = null, withKeywords = null, supported = true), tvRes)
    }

    @Test
    fun sciFiAndFantasyBidirectionalMappings() {
        // Sci-Fi (878) and Fantasy (14) map to TV 10765
        val sfTv = DiscoverGenreResolver.resolve(878, TitleKind.TV)
        assertEquals(ResolvedGenreFilter(withGenres = "10765", withKeywords = null, supported = true), sfTv)

        val fantasyTv = DiscoverGenreResolver.resolve(14, TitleKind.TV)
        assertEquals(ResolvedGenreFilter(withGenres = "10765", withKeywords = null, supported = true), fantasyTv)

        // TV Sci-Fi & Fantasy (10765) maps to Movie "878|14"
        val sfMovie = DiscoverGenreResolver.resolve(10765, TitleKind.MOVIE)
        assertEquals(ResolvedGenreFilter(withGenres = "878|14", withKeywords = null, supported = true), sfMovie)

        // Preserved on same medium
        assertEquals("878", DiscoverGenreResolver.resolve(878, TitleKind.MOVIE).withGenres)
        assertEquals("14", DiscoverGenreResolver.resolve(14, TitleKind.MOVIE).withGenres)
        assertEquals("10765", DiscoverGenreResolver.resolve(10765, TitleKind.TV).withGenres)
    }

    @Test
    fun actionAndAdventureBidirectionalMappings() {
        // Action (28) and Adventure (12) map to TV 10759
        val actionTv = DiscoverGenreResolver.resolve(28, TitleKind.TV)
        assertEquals(ResolvedGenreFilter(withGenres = "10759", withKeywords = null, supported = true), actionTv)

        val adventureTv = DiscoverGenreResolver.resolve(12, TitleKind.TV)
        assertEquals(ResolvedGenreFilter(withGenres = "10759", withKeywords = null, supported = true), adventureTv)

        // TV Action & Adventure (10759) maps to Movie "28|12"
        val actionMovie = DiscoverGenreResolver.resolve(10759, TitleKind.MOVIE)
        assertEquals(ResolvedGenreFilter(withGenres = "28|12", withKeywords = null, supported = true), actionMovie)

        // Preserved on same medium
        assertEquals("28", DiscoverGenreResolver.resolve(28, TitleKind.MOVIE).withGenres)
        assertEquals("12", DiscoverGenreResolver.resolve(12, TitleKind.MOVIE).withGenres)
        assertEquals("10759", DiscoverGenreResolver.resolve(10759, TitleKind.TV).withGenres)
    }

    @Test
    fun warAndFamilyBidirectionalMappings() {
        // War (10752) <-> TV War & Politics (10768)
        assertEquals("10768", DiscoverGenreResolver.resolve(10752, TitleKind.TV).withGenres)
        assertEquals("10752", DiscoverGenreResolver.resolve(10768, TitleKind.MOVIE).withGenres)

        // Family (10751) <-> TV Family & Kids (10751|10762)
        assertEquals("10751|10762", DiscoverGenreResolver.resolve(10751, TitleKind.TV).withGenres)
        assertEquals("10751", DiscoverGenreResolver.resolve(10762, TitleKind.MOVIE).withGenres)
        assertEquals("10762", DiscoverGenreResolver.resolve(10762, TitleKind.TV).withGenres)
    }

    @Test
    fun movieOnlyGenresFallbackToKeywordsOnTv() {
        // Romance (10749) -> withKeywords = 9840
        val romance = DiscoverGenreResolver.resolve(10749, TitleKind.TV)
        assertNull(romance.withGenres)
        assertEquals("9840", romance.withKeywords)
        assertTrue(romance.supported)

        // Horror (27) -> withKeywords = 315058|12339
        val horror = DiscoverGenreResolver.resolve(27, TitleKind.TV)
        assertNull(horror.withGenres)
        assertEquals("315058|12339", horror.withKeywords)
        assertTrue(horror.supported)

        // Thriller (53) -> withKeywords = 316362|9748
        val thriller = DiscoverGenreResolver.resolve(53, TitleKind.TV)
        assertNull(thriller.withGenres)
        assertEquals("316362|9748", thriller.withKeywords)
        assertTrue(thriller.supported)

        // History (36) -> withKeywords = 12377
        val history = DiscoverGenreResolver.resolve(36, TitleKind.TV)
        assertNull(history.withGenres)
        assertEquals("12377", history.withKeywords)
        assertTrue(history.supported)

        // Music (10402) -> withKeywords = 6029
        val music = DiscoverGenreResolver.resolve(10402, TitleKind.TV)
        assertNull(music.withGenres)
        assertEquals("6029", music.withKeywords)
        assertTrue(music.supported)
    }

    @Test
    fun tvOnlyGenresAreUnsupportedOnMovie() {
        val tvOnlyIds = listOf(10763, 10764, 10766, 10767)
        for (id in tvOnlyIds) {
            val res = DiscoverGenreResolver.resolve(id, TitleKind.MOVIE)
            assertFalse("ID $id should be unsupported on Movie", res.supported)
        }

        // Also unsupported if knownGenres indicates TV-only
        val known = mapOf(
            TitleKind.MOVIE to listOf(Genre(28, "Acțiune")),
            TitleKind.TV to listOf(Genre(28, "Acțiune"), Genre(9999, "TV Exclusiv")),
        )
        val customTvOnly = DiscoverGenreResolver.resolve(9999, TitleKind.MOVIE, known)
        assertFalse(customTvOnly.supported)
    }

    @Test
    fun equivalentIdsCoversBidirectionalEquivalents() {
        assertEquals(setOf(878, 10765), DiscoverGenreResolver.equivalentIds(878))
        assertEquals(setOf(14, 10765), DiscoverGenreResolver.equivalentIds(14))
        assertEquals(setOf(10765, 878, 14), DiscoverGenreResolver.equivalentIds(10765))

        assertEquals(setOf(28, 10759), DiscoverGenreResolver.equivalentIds(28))
        assertEquals(setOf(12, 10759), DiscoverGenreResolver.equivalentIds(12))
        assertEquals(setOf(10759, 28, 12), DiscoverGenreResolver.equivalentIds(10759))

        assertEquals(setOf(10752, 10768), DiscoverGenreResolver.equivalentIds(10752))
        assertEquals(setOf(10768, 10752), DiscoverGenreResolver.equivalentIds(10768))

        assertEquals(setOf(10751, 10762), DiscoverGenreResolver.equivalentIds(10751))
        assertEquals(setOf(10762, 10751), DiscoverGenreResolver.equivalentIds(10762))

        assertEquals(setOf(35), DiscoverGenreResolver.equivalentIds(35))
    }

    @Test
    fun matchesItemMatchesCrossMediumEquivalentsAndNullFilter() {
        // null genre matches any item
        assertTrue(DiscoverGenreResolver.matchesItem(null, listOf(28, 878)))
        assertTrue(DiscoverGenreResolver.matchesItem(null, emptyList()))

        // Sci-Fi movie (878) matches TV item tagged with 10765
        assertTrue(DiscoverGenreResolver.matchesItem(878, listOf(10765)))
        // Fantasy movie (14) matches TV item tagged with 10765
        assertTrue(DiscoverGenreResolver.matchesItem(14, listOf(10765)))
        // TV Sci-Fi & Fantasy (10765) matches Movie tagged with 878 or 14
        assertTrue(DiscoverGenreResolver.matchesItem(10765, listOf(878)))
        assertTrue(DiscoverGenreResolver.matchesItem(10765, listOf(14)))

        // Action / Adventure cross matching
        assertTrue(DiscoverGenreResolver.matchesItem(28, listOf(10759)))
        assertTrue(DiscoverGenreResolver.matchesItem(10759, listOf(12)))

        // Non-matching genre returns false
        assertFalse(DiscoverGenreResolver.matchesItem(35, listOf(28, 878)))
        assertFalse(DiscoverGenreResolver.matchesItem(10765, listOf(28, 12)))
    }

    @Test
    fun boundaryGenreIdsNegativeZeroAndLargeIdsAreHandledGracefully() {
        // -1, 0, 999999 on Movie
        val negMovie = DiscoverGenreResolver.resolve(-1, TitleKind.MOVIE)
        assertEquals("-1", negMovie.withGenres)
        assertTrue(negMovie.supported)

        val zeroMovie = DiscoverGenreResolver.resolve(0, TitleKind.MOVIE)
        assertEquals("0", zeroMovie.withGenres)
        assertTrue(zeroMovie.supported)

        val largeMovie = DiscoverGenreResolver.resolve(999999, TitleKind.MOVIE)
        assertEquals("999999", largeMovie.withGenres)
        assertTrue(largeMovie.supported)

        // -1, 0, 999999 on TV
        val negTv = DiscoverGenreResolver.resolve(-1, TitleKind.TV)
        assertEquals("-1", negTv.withGenres)
        assertTrue(negTv.supported)

        val zeroTv = DiscoverGenreResolver.resolve(0, TitleKind.TV)
        assertEquals("0", zeroTv.withGenres)
        assertTrue(zeroTv.supported)

        val largeTv = DiscoverGenreResolver.resolve(999999, TitleKind.TV)
        assertEquals("999999", largeTv.withGenres)
        assertTrue(largeTv.supported)

        // Equivalent IDs for negative/zero/large IDs return themselves
        assertEquals(setOf(-1), DiscoverGenreResolver.equivalentIds(-1))
        assertEquals(setOf(0), DiscoverGenreResolver.equivalentIds(0))
        assertEquals(setOf(999999), DiscoverGenreResolver.equivalentIds(999999))
    }

    @Test
    fun matchesItemHandlesNullAndEmptyItemGenreIdsCorrectly() {
        // null genre filter matches any item (null or empty list)
        assertTrue(DiscoverGenreResolver.matchesItem(null, null))
        assertTrue(DiscoverGenreResolver.matchesItem(null, emptyList()))

        // non-null genre filter does NOT match null or empty list
        assertFalse(DiscoverGenreResolver.matchesItem(28, null))
        assertFalse(DiscoverGenreResolver.matchesItem(28, emptyList()))
        assertFalse(DiscoverGenreResolver.matchesItem(-1, null))
        assertFalse(DiscoverGenreResolver.matchesItem(0, emptyList()))

        // matches exact negative or zero id if present in list
        assertTrue(DiscoverGenreResolver.matchesItem(-1, listOf(-1)))
        assertTrue(DiscoverGenreResolver.matchesItem(0, listOf(0, 28)))
    }

    @Test
    fun concurrentResolutionStressTest() {
        val testIds = listOf(null, -1, 0, 14, 28, 36, 53, 878, 999999, 10749, 10751, 10752, 10759, 10762, 10765, 10768)
        val threads = (1..16).map {
            Thread {
                repeat(1000) { i ->
                    val id = testIds[i % testIds.size]
                    val kind = if (i % 2 == 0) TitleKind.MOVIE else TitleKind.TV
                    val res = DiscoverGenreResolver.resolve(id, kind)
                    assertTrue(res.supported || kind == TitleKind.MOVIE)
                    if (id != null) {
                        val eq = DiscoverGenreResolver.equivalentIds(id, kind)
                        assertTrue(eq.isNotEmpty())
                        assertTrue(DiscoverGenreResolver.matchesItem(id, eq.toList(), kind))
                    }
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(5000) }
        threads.forEach { assertFalse("Thread should have terminated", it.isAlive) }
    }
}
