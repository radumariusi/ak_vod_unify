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

    @Test
    fun compactPersonAndLibraryRowsFitWithinTwoRowTvViewport() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val detailsLowerSectionHeight = (488.dp / 2)
        // PersonRow: 23.dp header + 9.dp top pad + 168.dp poster + 6.dp spacer + 13.dp name + 12.dp role + 2.dp bottom
        val compactPersonRowHeight = 23.dp + 9.dp + tv.posterHeight + 6.dp + 13.dp + 12.dp + 2.dp
        assert(compactPersonRowHeight <= detailsLowerSectionHeight) {
            "Expected $compactPersonRowHeight <= $detailsLowerSectionHeight"
        }

        // LibraryRows: 23.dp header + 8.dp top pad + 168.dp poster + 8.dp bottom
        val compactLibraryRowHeight = 23.dp + 8.dp + tv.posterHeight + 8.dp
        val libraryRowFloor = 204.dp
        assert(compactLibraryRowHeight <= 223.dp && libraryRowFloor <= compactLibraryRowHeight) {
            "Expected library row height ($compactLibraryRowHeight) to fit 223.dp budget cleanly"
        }
    }
}
