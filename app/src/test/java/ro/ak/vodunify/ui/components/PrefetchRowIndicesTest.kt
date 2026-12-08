package ro.ak.vodunify.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class PrefetchRowIndicesTest {
    @Test
    fun returnsEmptyWhenLastVisibleIndexIsNegative() {
        assertEquals(IntRange.EMPTY, prefetchRowIndices(-1, 10))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(-5, 10, ahead = 3))
    }

    @Test
    fun returnsEmptyForEmptyList() {
        assertEquals(IntRange.EMPTY, prefetchRowIndices(0, 0))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(-1, 0))
    }

    @Test
    fun returnsEmptyAtEndOfList() {
        assertEquals(IntRange.EMPTY, prefetchRowIndices(9, 10))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(12, 10))
    }

    @Test
    fun returnsPartialTailWhenFewerThanAheadRemain() {
        assertEquals(8..9, prefetchRowIndices(7, 10, ahead = 3))
        assertEquals(9..9, prefetchRowIndices(8, 10, ahead = 3))
    }

    @Test
    fun returnsFullWindowWhenEnoughItemsRemain() {
        assertEquals(1..2, prefetchRowIndices(0, 10))
        assertEquals(4..6, prefetchRowIndices(3, 10, ahead = 3))
        assertEquals(6..9, prefetchRowIndices(5, 10, ahead = 4))
    }

    @Test
    fun returnsEmptyWhenAheadIsZeroOrNegative() {
        assertEquals(IntRange.EMPTY, prefetchRowIndices(2, 10, ahead = 0))
        assertEquals(IntRange.EMPTY, prefetchRowIndices(2, 10, ahead = -2))
    }
}
