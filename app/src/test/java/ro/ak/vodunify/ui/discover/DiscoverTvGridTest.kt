package ro.ak.vodunify.ui.discover

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverTvGridTest {

    @Test
    fun metricsFitExactlyTwoRowsWithoutOverflow() {
        val availableWidth = 880.dp
        val availableHeight = 362.dp
        val vPad = 12.dp
        val rowGap = 16.dp
        val m = discoverTvRowMetrics(availableWidth, availableHeight, minGap = 18.dp, rowGap = rowGap, verticalPad = vPad)

        assertTrue("Cel puțin 2 coloane", m.cols >= 2)
        val totalHeight = m.rowHeight * 2 + rowGap + vPad * 2
        assertTrue("Cele 2 rânduri + spațiere ($totalHeight) încap în $availableHeight", totalHeight <= availableHeight + 0.5.dp)
        val totalWidth = m.posterWidth * m.cols + m.horizontalGap * (m.cols - 1)
        assertTrue("Coloanele + spațiile ($totalWidth) încap în $availableWidth", totalWidth <= availableWidth + 0.5.dp)
        assertEquals(m.posterWidth.value * 1.5f, m.rowHeight.value, 0.01f)
    }

    @Test
    fun metricsHandleNarrowOrShortViewports() {
        val m = discoverTvRowMetrics(400.dp, 268.dp)
        assertTrue(m.cols >= 2)
        assertTrue(m.posterWidth >= 72.dp)
        assertTrue(m.rowHeight * 2 + 16.dp + 24.dp <= 268.5.dp)
    }

    @Test
    fun rowWindowStaysFixedWithinTwoVisibleRows() {
        assertEquals(0, discoverRowWindow(currentFirst = 0, targetRow = 0, visibleRows = 2, totalRows = 5))
        assertEquals(0, discoverRowWindow(currentFirst = 0, targetRow = 1, visibleRows = 2, totalRows = 5))
        assertEquals(1, discoverRowWindow(currentFirst = 0, targetRow = 2, visibleRows = 2, totalRows = 5))
        assertEquals(1, discoverRowWindow(currentFirst = 1, targetRow = 1, visibleRows = 2, totalRows = 5))
        assertEquals(1, discoverRowWindow(currentFirst = 1, targetRow = 2, visibleRows = 2, totalRows = 5))
        assertEquals(0, discoverRowWindow(currentFirst = 1, targetRow = 0, visibleRows = 2, totalRows = 5))
        assertEquals(3, discoverRowWindow(currentFirst = 2, targetRow = 4, visibleRows = 2, totalRows = 5))
        assertEquals(0, discoverRowWindow(currentFirst = 0, targetRow = 0, visibleRows = 2, totalRows = 1))
    }
}
