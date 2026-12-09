package ro.ak.vodunify.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedFocusRowChallengerTest {

    @Test
    fun emptyRowStepDoesNotCrashAndNeverConsumesKeyEvents() {
        // R3: Rânduri fără elemente (0 items)
        val stepRight = fixedFocusStep(currentIndex = 0, step = 1, navigableCount = 0)
        assertNull(stepRight.targetIndex)
        assertFalse("Pe rând gol pasul spre dreapta nu trebuie consumat", stepRight.consumeEvent)

        val stepLeft = fixedFocusStep(currentIndex = 0, step = -1, navigableCount = 0)
        assertNull(stepLeft.targetIndex)
        assertFalse("Pe rând gol pasul spre stânga nu trebuie consumat", stepLeft.consumeEvent)

        val outOfBoundsCur = fixedFocusStep(currentIndex = -5, step = 1, navigableCount = 0)
        assertNull(outOfBoundsCur.targetIndex)
        assertFalse(outOfBoundsCur.consumeEvent)
    }

    @Test
    fun singleItemRowHandlesDpadRightAndLeftCorrectly() {
        // R3 & R5: Rând cu exact 1 element (itemCount = 1)
        val atZeroRight = fixedFocusStep(currentIndex = 0, step = 1, navigableCount = 1)
        assertNull("La singurul element din rând nu mai există pas spre dreapta", atZeroRight.targetIndex)
        assertTrue("Pasul spre dreapta la singurul element trebuie consumat pentru a preveni căderea focusului", atZeroRight.consumeEvent)

        val atZeroLeft = fixedFocusStep(currentIndex = 0, step = -1, navigableCount = 1)
        assertNull("La index 0 nu mai există pas spre stânga în interiorul rândului", atZeroLeft.targetIndex)
        assertFalse("Pasul spre stânga trebuie lăsat neconsumat pentru a permite ieșirea către meniul lateral/tab-uri", atZeroLeft.consumeEvent)
    }

    @Test
    fun outOfBoundsCurrentIndexIsClampedGracefully() {
        // Indice curent negativ pe rând cu 3 elemente
        val clampedFromNegative = fixedFocusStep(currentIndex = -99, step = 1, navigableCount = 3)
        assertEquals(1, clampedFromNegative.targetIndex)
        assertTrue(clampedFromNegative.consumeEvent)

        // Indice curent mai mare decât count pe rând cu 3 elemente
        val clampedFromOver = fixedFocusStep(currentIndex = 100, step = 1, navigableCount = 3)
        assertNull(clampedFromOver.targetIndex)
        assertTrue(clampedFromOver.consumeEvent)

        val clampedFromOverBack = fixedFocusStep(currentIndex = 100, step = -1, navigableCount = 3)
        assertEquals(1, clampedFromOverBack.targetIndex)
        assertTrue(clampedFromOverBack.consumeEvent)
    }

    @Test
    fun trailingPadClampsToLeadPadOnExtremeNarrowOrSplitScreenViewports() {
        val leadPad = 40.dp
        val focusedWidth = 298.dp

        // Viewport extrem de mic (ex. 100dp în split screen sau fereastră micșorată)
        // 100 - 40 - 298 = -238dp -> trebuie plafonat la leadPad (40dp)
        val narrowPad = fixedFocusRowTrailingPad(100.dp, leadPad, focusedWidth)
        assertEquals(leadPad, narrowPad)

        // Viewport exact egal cu leadPad + focusedWidth (338dp)
        // 338 - 40 - 298 = 0dp -> trebuie plafonat la leadPad (40dp)
        val exactPad = fixedFocusRowTrailingPad(338.dp, leadPad, focusedWidth)
        assertEquals(leadPad, exactPad)

        // Viewport 4K UHD (3840dp)
        val uhdPad = fixedFocusRowTrailingPad(3840.dp, leadPad, focusedWidth)
        assertEquals(3840.dp - 40.dp - 298.dp, uhdPad)
        assertEquals(3502.dp, uhdPad)
    }

    @Test
    fun isSlotActiveUnderExtremeIndexValues() {
        var focusedIndex = 0
        var rowActive = false
        val scope = FixedFocusRowScope(
            requesterLookup = { androidx.compose.ui.focus.FocusRequester() },
            onItemFocused = { focusedIndex = it },
            getFocusedIndex = { focusedIndex },
            getRowHasFocus = { rowActive },
        )

        // Indice negativ
        assertFalse(scope.isSlotActive(-1))
        assertFalse(scope.isSlotActive(-999))

        // Slotul 0 este activ chiar dacă rândul este inactiv (pentru pre-mărire R3)
        assertTrue(scope.isSlotActive(0))

        // Schimbare rapidă de index focalizat
        focusedIndex = 4
        assertFalse(scope.isSlotActive(0))
        assertTrue(scope.isSlotActive(4))
        assertFalse(scope.isSlotActive(5))
        assertFalse(scope.isSlotActive(100))
    }

    @Test
    fun pendingShrinkAndTrueScrollOffsetWithExtremeNeighborLists() {
        val unfocusedWidthPx = 224f

        // Listă goală de vecini
        assertEquals(0f, fixedFocusPendingShrinkPx(emptyList(), unfocusedWidthPx))
        assertEquals(100f, fixedFocusTrueScrollOffsetPx(100f, emptyList(), unfocusedWidthPx))

        // Vecini deja mai mici decât lățimea ne-focalizată (nu trebuie să producă valori negative)
        val smallNeighbors = listOf(150f, 200f, 220f)
        assertEquals(0f, fixedFocusPendingShrinkPx(smallNeighbors, unfocusedWidthPx))

        // Listă mare de vecini (stress check)
        val largeNeighborList = List(50) { 596f } // 50 de carduri la lățimea maximă
        val expectedPerNeighbor = 596f - 224f // 372f
        val totalExpected = 50 * expectedPerNeighbor
        val computedShrink = fixedFocusPendingShrinkPx(largeNeighborList, unfocusedWidthPx)
        assertEquals(totalExpected, computedShrink, 0.01f)

        val targetOffsetPx = totalExpected + 400f
        val trueOffset = fixedFocusTrueScrollOffsetPx(targetOffsetPx, largeNeighborList, unfocusedWidthPx)
        assertEquals(400f, trueOffset, 0.01f)
    }

    @Test
    fun isFixedFocusRowAtStartBoundaryCases() {
        // TV: focusedIndex trebuie să fie <= 0 și scroll offset 0
        assertTrue(isFixedFocusRowAtStart(isTv = true, focusedIndex = 0, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertTrue(isFixedFocusRowAtStart(isTv = true, focusedIndex = -1, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = true, focusedIndex = 1, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = true, focusedIndex = 0, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 1))
        assertFalse(isFixedFocusRowAtStart(isTv = true, focusedIndex = 0, firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 0))

        // Non-TV: focusedIndex este irelevant, doar scroll-ul contează
        assertTrue(isFixedFocusRowAtStart(isTv = false, focusedIndex = 99, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = false, focusedIndex = 0, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 5))
    }
}
