package ro.ak.vodunify.imdb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.imdb.ImdbTsvRecord
import ro.ak.vodunify.core.imdb.formatImdbTsvLine
import ro.ak.vodunify.core.imdb.parseImdbTsvLine
import java.util.concurrent.TimeUnit

class TitleImdbRatingsTest {
    @Test
    fun parsesLegacyThreeColumnAndFourColumnLinesWithTtl() {
        val now = 1_000_000_000_000L
        val legacy = parseImdbTsvLine("tt0133093\t8.7\t${now - 1_000L}", now)
        assertEquals(ImdbTsvRecord("tt0133093", 8.7, now - 1_000L, null), legacy)

        val formatted = formatImdbTsvLine(ImdbTsvRecord("tt0133093", 8.7, now - 500L, "movie:603"))
        assertEquals("tt0133093\t8.7\t${now - 500L}\tmovie:603", formatted)
        assertEquals(
            ImdbTsvRecord("tt0133093", 8.7, now - 500L, "movie:603"),
            parseImdbTsvLine(formatted, now),
        )
    }

    @Test
    fun expiresHitsAfterHitTtlAndMissesAfterMissTtl() {
        val now = 1_000_000_000_000L
        val staleMiss = parseImdbTsvLine("tt0000001\t0.0\t${now - TimeUnit.DAYS.toMillis(4)}", now)
        assertNull(staleMiss)

        val freshHit = parseImdbTsvLine("tt0000002\t7.5\t${now - TimeUnit.DAYS.toMillis(10)}", now)
        assertEquals(7.5, freshHit?.rating ?: 0.0, 0.0)

        val staleHit = parseImdbTsvLine("tt0000002\t7.5\t${now - TimeUnit.DAYS.toMillis(22)}", now)
        assertNull(staleHit)
    }
}
