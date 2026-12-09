package ro.ak.vodunify.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedFocusRowTest {

    @Test
    fun trailingPadAllowsLastItemInShortOrFullRowToGlideToLeadPad() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val leadPad = tv.screenPadding // 40.dp

        // Card titlu expandat (298.dp): 960 - 40 - 298 = 622.dp
        assertEquals(622.dp, fixedFocusRowTrailingPad(960.dp, leadPad, tv.cardWidth))

        // Card studio landscape (168.dp): 960 - 40 - 168 = 752.dp
        assertEquals(752.dp, fixedFocusRowTrailingPad(960.dp, leadPad, tv.posterHeight))

        // Card actor / persoană (112.dp): 960 - 40 - 112 = 808.dp
        assertEquals(808.dp, fixedFocusRowTrailingPad(960.dp, leadPad, tv.posterWidth))

        // Viewport îngust: nu coboară sub leadPad
        assertEquals(leadPad, fixedFocusRowTrailingPad(300.dp, leadPad, tv.cardWidth))
    }

    @Test
    fun dpadRightClampsAtLastNavigableItemExcludingLoadingMoreSpinner() {
        // Ex.: 5 titluri navigabile + 1 element loadingMore în LazyRow -> navigableCount = 5
        val itemsCount = 5
        val stepFromLast = fixedFocusStep(currentIndex = itemsCount - 1, step = 1, navigableCount = itemsCount)
        assertNull(stepFromLast.targetIndex)
        assertTrue("La capătul din dreapta evenimentul trebuie consumat fără a sări pe spinner", stepFromLast.consumeEvent)

        val stepBeforeLast = fixedFocusStep(currentIndex = itemsCount - 2, step = 1, navigableCount = itemsCount)
        assertEquals(itemsCount - 1, stepBeforeLast.targetIndex)
        assertTrue(stepBeforeLast.consumeEvent)

        // Dacă indexul curent a depășit navigableCount (ex. listă scurtată), se plafonează corect la capăt
        val clamped = fixedFocusStep(currentIndex = 9, step = 1, navigableCount = itemsCount)
        assertNull(clamped.targetIndex)
        assertTrue(clamped.consumeEvent)
    }

    @Test
    fun dpadLeftEscapesAtZeroAndStepsBackOtherwise() {
        val atZero = fixedFocusStep(currentIndex = 0, step = -1, navigableCount = 5)
        assertNull(atZero.targetIndex)
        assertFalse("La index 0 spre stânga focusul trebuie să poată ieși din rând", atZero.consumeEvent)

        val atTwo = fixedFocusStep(currentIndex = 2, step = -1, navigableCount = 5)
        assertEquals(1, atTwo.targetIndex)
        assertTrue(atTwo.consumeEvent)

        val empty = fixedFocusStep(currentIndex = 0, step = 1, navigableCount = 0)
        assertNull(empty.targetIndex)
        assertFalse(empty.consumeEvent)

        val noStep = fixedFocusStep(currentIndex = 1, step = 0, navigableCount = 5)
        assertNull(noStep.targetIndex)
        assertFalse(noStep.consumeEvent)
    }

    @Test
    fun frameScrollDeltaConvergesSmoothlyWithoutOvershootAsNeighborShrinks() {
        // Simulează glisarea pe 150ms (10 cadre a câte 15ms) în timp ce cardul din stânga
        // se micșorează din 298 dp (596 px @ 320dpi) la 112 dp (224 px @ 320dpi).
        val totalNanos = 150_000_000L
        val dtNanos = 15_000_000L
        val shrinkTotalPx = (298f - 112f) * 2f // 372 px la 320 dpi
        // Poziția inițială a cardului 1 când cardul 0 e încă expandat: 596 + 40 (gap 20dp*2) = 636 px
        var neighborWidthPx = 596f
        val gapPx = 40f
        var scrolledPx = 0f

        for (frame in 1..10) {
            val elapsed = frame * dtNanos
            val remaining = totalNanos - elapsed
            // Pe măsură ce vecinul se micșorează liniar în 150ms, offset-ul vizibil scade natural
            neighborWidthPx = 596f - shrinkTotalPx * (frame / 10f)
            val visibleOffset = (neighborWidthPx + gapPx) - scrolledPx
            val delta = fixedFocusFrameScrollDelta(visibleOffset, dtNanos, remaining)
            assertTrue("Magnitudinea delta ($delta) nu trebuie să depășească offset-ul curent ($visibleOffset)", kotlin.math.abs(delta) <= kotlin.math.abs(visibleOffset) + 0.001f)
            scrolledPx += delta
        }

        val finalVisibleOffset = (neighborWidthPx + gapPx) - scrolledPx
        assertEquals(0f, finalVisibleOffset, 0.01f)
        assertEquals(224f + gapPx, scrolledPx, 0.01f)

        // Fără micșorare (ex. PersonRow / StudioRow), fiecare pas rămâne monotonic pozitiv și nu depășește offset-ul țintă
        var monoRemaining = 264f
        for (frame in 1..10) {
            val remaining = totalNanos - frame * dtNanos
            val delta = fixedFocusFrameScrollDelta(monoRemaining, dtNanos, remaining)
            assertTrue("Delta ($delta) trebuie să fie >= 0", delta >= 0f)
            assertTrue("Delta ($delta) nu trebuie să depășească ($monoRemaining)", delta <= monoRemaining + 0.001f)
            monoRemaining -= delta
        }
        assertEquals(0f, monoRemaining, 0.01f)

        // Când remainingNanos <= 0, întoarce exact offset-ul rămas fără scalare
        assertEquals(42.5f, fixedFocusFrameScrollDelta(42.5f, dtNanos, 0L), 0.001f)
        assertEquals(42.5f, fixedFocusFrameScrollDelta(42.5f, dtNanos, -5L), 0.001f)
        assertEquals(0f, fixedFocusFrameScrollDelta(0f, dtNanos, 50_000_000L), 0.001f)
    }
}
