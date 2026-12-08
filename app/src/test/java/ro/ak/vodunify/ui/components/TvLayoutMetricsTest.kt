package ro.ak.vodunify.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class TvLayoutMetricsTest {

    @Test
    fun tvPosterAndContinueWatchingShareExact168DpHeight() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        assertEquals(112.dp, tv.posterWidth)
        assertEquals(168.dp, tv.posterHeight)
        assertEquals(298.dp, tv.cardWidth)
        assertEquals(168.dp, tv.cardHeight)
    }

    @Test
    fun tvHomeAndCalendarSingleRowReserveHeroSpaceWithoutNextRowPeek() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val rowHeight = tvHomeRowHeight(tv)
        assertEquals(246.dp, rowHeight)
        val viewport = 472.dp
        val heroHeight = tvTitleHeroHeight(viewport, tv)
        assertEquals(226.dp, heroHeight)
        assertEquals(viewport, heroHeight + rowHeight)
    }

    @Test
    fun tvGridColumnsFitExactUnifiedPostersWithoutClipping() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val usableWidth = 960.dp - tv.screenPadding * 2
        val grid = tvGridColumns(usableWidth, tv.posterWidth)
        assertEquals(7, grid.cols)
        assertEquals(16.dp, grid.horizontalGap)
    }
}
