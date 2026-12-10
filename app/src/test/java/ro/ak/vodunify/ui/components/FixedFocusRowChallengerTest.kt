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

    @Test
    fun fixedFocusRowScopeEnteringStateAndDynamicTransitions() {
        var isEntering = false
        var rowActive = false
        var focusedIndex = 0

        val scope = FixedFocusRowScope(
            requesterLookup = { androidx.compose.ui.focus.FocusRequester() },
            onItemFocused = { focusedIndex = it },
            getFocusedIndex = { focusedIndex },
            getRowHasFocus = { rowActive },
            getIsEntering = { isEntering },
        )

        // Inițial: nici activ, nici entrant
        assertFalse(scope.isEntering)
        assertFalse(scope.isEnteringRow)
        assertFalse(scope.rowHasFocus)

        // Rândul intră de sus sau de jos
        isEntering = true
        assertTrue(scope.isEntering)
        assertTrue(scope.isEnteringRow)
        assertFalse(scope.rowHasFocus)

        // Când rândul primește efectiv focusul, devine activ și se finalizează intrarea
        rowActive = true
        isEntering = false
        assertFalse(scope.isEntering)
        assertTrue(scope.rowHasFocus)
        assertTrue(scope.isSlotActive(0))
    }

    @Test
    fun rapidFocusSwitchingBetweenTwoVisibleRowsMaintainsStrictSingularLandscape() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val cardWidth = tv.cardWidth
        val posterWidth = tv.posterWidth

        var focusedRow = 0 // rândul 0 deține inițial focusul

        // La t = 0: Rândul 0 are focus, Rândul 1 este vizibil dar fără focus
        assertTrue(resolveCardLandscape(canExpand = true, rowHasFocus = (focusedRow == 0), isFocused = false, isTargetSlot = true))
        assertFalse(resolveCardLandscape(canExpand = true, rowHasFocus = (focusedRow == 1), isFocused = false, isTargetSlot = true))
        assertEquals(cardWidth, resolveCardTargetWidth(resolveCardLandscape(true, focusedRow == 0, false, true), cardWidth, posterWidth))
        assertEquals(posterWidth, resolveCardTargetWidth(resolveCardLandscape(true, focusedRow == 1, false, true), cardWidth, posterWidth))

        // Utilizatorul apasă D-pad Down -> mută focusul pe Rândul 1
        focusedRow = 1
        assertFalse("Rândul 0 părăsit trebuie să se contracte", resolveCardLandscape(canExpand = true, rowHasFocus = (focusedRow == 0), isFocused = false, isTargetSlot = true))
        assertTrue("Rândul 1 intrat în focus trebuie să se extindă", resolveCardLandscape(canExpand = true, rowHasFocus = (focusedRow == 1), isFocused = false, isTargetSlot = true))
        assertEquals(posterWidth, resolveCardTargetWidth(resolveCardLandscape(true, focusedRow == 0, false, true), cardWidth, posterWidth))
        assertEquals(cardWidth, resolveCardTargetWidth(resolveCardLandscape(true, focusedRow == 1, false, true), cardWidth, posterWidth))

        // Utilizatorul apasă rapid D-pad Up -> revine pe Rândul 0
        focusedRow = 0
        assertTrue(resolveCardLandscape(canExpand = true, rowHasFocus = (focusedRow == 0), isFocused = false, isTargetSlot = true))
        assertFalse(resolveCardLandscape(canExpand = true, rowHasFocus = (focusedRow == 1), isFocused = false, isTargetSlot = true))
    }

    @Test
    fun enteringRowDirectlyResolvesLandscapeWidthWithZeroAnimationDuration() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val cardWidth = tv.cardWidth // 298.dp
        val posterWidth = tv.posterWidth // 112.dp

        // Rând entrant din afara ecranului: isEnteringRow = true, rowHasFocus = false (încă nu a primit focusul Compose)
        val isEntering = true
        val rowHasFocus = false
        val isTargetSlot = true // Slotul fix din stânga este activ

        val isLandscape = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = rowHasFocus,
            isFocused = false,
            isTargetSlot = isTargetSlot,
            isEnteringRow = isEntering,
        )

        assertTrue("Rândul entrant trebuie să fie marcat direct landscape", isLandscape)

        val targetWidth = resolveCardTargetWidth(isLandscape, cardWidth, posterWidth)
        assertEquals("Lățimea țintă trebuie să fie direct lățimea landscape completă (298 dp)", cardWidth, targetWidth)

        val animDurationMs = resolveCardAnimationDurationMs(isEnteringRow = isEntering)
        assertEquals("Durata animației pentru rândul entrant trebuie să fie strict 0ms (fără glitch vizual de mărire întârziată)", 0, animDurationMs)
    }

    @Test
    fun secondaryRowWithoutFocusNeverRemainsInLandscape() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val cardWidth = tv.cardWidth
        val posterWidth = tv.posterWidth

        // Rând secundar (inactiv): rowHasFocus = false, isEnteringRow = false, isFocused = false, chiar dacă isTargetSlot = true
        val isLandscape = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = false,
            isFocused = false,
            isTargetSlot = true,
            isEnteringRow = false,
        )

        assertFalse("Niciun rând secundar inactiv nu are voie să rămână în landscape", isLandscape)

        val targetWidth = resolveCardTargetWidth(isLandscape, cardWidth, posterWidth)
        assertEquals("Lățimea rândului secundar trebuie să fie strict posterWidth (112 dp)", posterWidth, targetWidth)

        val animDurationMs = resolveCardAnimationDurationMs(isEnteringRow = false)
        assertEquals("Rândurile normale vizibile folosesc durata standard de 150ms", 150, animDurationMs)
    }

    @Test
    fun cascadingVerticalDpadNavigationAdvancesTargetSmoothly() {
        val rowKeys = listOf("hero", "movies_row", "shows_row", "personal_row")
        var focusedKey = "movies_row"
        var movingKey: String? = null
        var targetIndex: Int? = null

        fun resolveNext(isDown: Boolean) {
            val cur = targetIndex?.takeIf { movingKey != null } ?: rowKeys.indexOf(focusedKey)
            val nxt = if (isDown) cur + 1 else cur - 1
            movingKey = rowKeys[nxt]
            targetIndex = nxt
        }

        // Utilizatorul apasă D-pad Down prima dată (de la index 1 -> index 2)
        resolveNext(isDown = true)
        assertEquals("shows_row", movingKey)
        assertEquals(2, targetIndex)

        // Înainte de finalizarea derulării, utilizatorul apasă D-pad Down repetat în cascadă
        resolveNext(isDown = true)
        assertEquals("personal_row", movingKey)
        assertEquals(3, targetIndex)

        // Verificăm revenirea cu D-pad Up în cascadă
        resolveNext(isDown = false)
        assertEquals("shows_row", movingKey)
        assertEquals(2, targetIndex)
    }
}
