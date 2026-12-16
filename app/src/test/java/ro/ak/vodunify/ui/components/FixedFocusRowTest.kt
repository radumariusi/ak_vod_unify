package ro.ak.vodunify.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
        val itemsCount = 5
        val stepFromLast = fixedFocusStep(currentIndex = itemsCount - 1, step = 1, navigableCount = itemsCount)
        assertNull(stepFromLast.targetIndex)
        assertTrue("La capătul din dreapta evenimentul trebuie consumat fără a sări pe spinner", stepFromLast.consumeEvent)

        val stepBeforeLast = fixedFocusStep(currentIndex = itemsCount - 2, step = 1, navigableCount = itemsCount)
        assertEquals(itemsCount - 1, stepBeforeLast.targetIndex)
        assertTrue(stepBeforeLast.consumeEvent)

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
    fun trueScrollOffsetIsInvariantOnPortraitRightNavigation() {
        val unfocusedPx = 224f // 112.dp @ 320dpi
        val expandedPx = 596f // 298.dp @ 320dpi
        val gapPx = 40f // 20.dp @ 320dpi

        // La t = 0: item[0] are 596px, item[1].offset = 596 + 40 = 636px -> distanța reală este 264px
        assertEquals(264f, fixedFocusTrueScrollOffsetPx(636f, listOf(expandedPx), unfocusedPx), 0.001f)

        // La jumătatea micșorării (ex. 80% din FastOutSlowInEasing): item[0] = 596 - 372*0.8 = 298.4px
        val midNeighborPx = expandedPx - (expandedPx - unfocusedPx) * 0.8f
        val midScrolled = 120f
        val midTargetOffset = (midNeighborPx + gapPx) - midScrolled
        assertEquals(
            264f - midScrolled,
            fixedFocusTrueScrollOffsetPx(midTargetOffset, listOf(midNeighborPx), unfocusedPx),
            0.001f,
        )

        // Carduri cu lățime fixă (unfocused == focused): pendingShrink = 0
        assertEquals(264f, fixedFocusTrueScrollOffsetPx(264f, listOf(224f), 224f), 0.001f)
    }

    @Test
    fun rightNavigationUnderFastOutSlowInEasingHasZeroRecoilAndZeroOvershoot() {
        // Simulează tranziția 0 -> 1 pe 150ms (10 cadre a câte 15ms) cu animateDpAsState(FastOutSlowInEasing)
        // incluzând un lag realist de 1 cadru la pornirea micșorării vecinului.
        val expandedPx = 596f
        val unfocusedPx = 224f
        val shrinkTotalPx = expandedPx - unfocusedPx // 372px
        val gapPx = 40f
        val frames = 10

        val initialTargetOffset = expandedPx + gapPx // 636px
        val initialTrue = fixedFocusTrueScrollOffsetPx(initialTargetOffset, listOf(expandedPx), unfocusedPx)
        assertEquals(264f, initialTrue, 0.001f)

        var scrolledPx = 0f
        var neighborWidthPx = expandedPx
        for (frame in 1..frames) {
            val scrollProgress = frame / frames.toFloat()
            val shrinkProgress = ((frame - 1).coerceAtLeast(0)) / frames.toFloat()
            neighborWidthPx = expandedPx - shrinkTotalPx * FastOutSlowInEasing.transform(shrinkProgress)
            val targetOffset = (neighborWidthPx + gapPx) - scrolledPx
            val currentTrue = fixedFocusTrueScrollOffsetPx(targetOffset, listOf(neighborWidthPx), unfocusedPx)

            val delta = fixedFocusEasedFrameDeltaPx(initialTrue, currentTrue, scrollProgress)
            assertTrue("Delta ($delta) la cadrul $frame nu trebuie să fie negativă (fără recul)", delta >= 0f)
            assertTrue("Delta ($delta) la cadrul $frame nu trebuie să depășească currentTrue ($currentTrue)", delta <= currentTrue + 0.001f)
            scrolledPx += delta

            val offsetAfterScroll = (neighborWidthPx + gapPx) - scrolledPx
            assertTrue("Offset-ul ($offsetAfterScroll) nu trebuie să depășească spre stânga (fără overshoot)", offsetAfterScroll >= -0.5f)
        }

        // După încă 1 cadru de settle, vecinul termină micșorarea și offset-ul ajunge exact la 0
        neighborWidthPx = unfocusedPx
        assertEquals(264f, scrolledPx, 0.01f)
        assertEquals(0f, (neighborWidthPx + gapPx) - scrolledPx, 0.01f)
    }

    @Test
    fun leftNavigationHasZeroPositiveRecoil() {
        val initialTrue = -264f
        var currentTrue = initialTrue
        for (frame in 1..10) {
            val progress = frame / 10f
            val delta = fixedFocusEasedFrameDeltaPx(initialTrue, currentTrue, progress)
            assertTrue("Delta ($delta) la navigare stânga trebuie să fie <= 0", delta <= 0f)
            assertTrue("Delta ($delta) nu trebuie să depășească remaining ($currentTrue)", delta >= currentTrue - 0.001f)
            currentTrue -= delta
        }
        assertEquals(0f, currentTrue, 0.01f)
    }

    @Test
    fun rowHandleAtStartHelperDistinguishesTvAndTouch() {
        assertTrue(isFixedFocusRowAtStart(isTv = true, focusedIndex = 0, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = true, focusedIndex = 1, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = true, focusedIndex = 0, firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = true, focusedIndex = 0, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 12))

        // Pe touch, contează doar poziția de derulare orizontală (0, 0)
        assertTrue(isFixedFocusRowAtStart(isTv = false, focusedIndex = 3, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = false, focusedIndex = 0, firstVisibleItemIndex = 1, firstVisibleItemScrollOffset = 0))
        assertFalse(isFixedFocusRowAtStart(isTv = false, focusedIndex = 0, firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 24))
    }

    @Test
    fun verticalScrollDeltaPxComputesExactVisibleAndOffscreenDeltas() {
        // Sus (Up-nav) către rândul 0 aflat în afara ecranului (462px deasupra)
        assertEquals(
            -462f,
            verticalScrollDeltaPx(
                firstVisibleIndex = 1,
                firstVisibleScrollOffset = 0,
                visibleOffsets = mapOf(1 to 0, 2 to 462),
                targetIndex = 0,
                estimatedOffsetFromFirstPx = -462f,
            ),
            0.001f,
        )

        // Sus (Up-nav) când lista era deja derulată parțial cu +100px în interiorul rândului 1
        assertEquals(
            -562f,
            verticalScrollDeltaPx(
                firstVisibleIndex = 1,
                firstVisibleScrollOffset = 100,
                visibleOffsets = mapOf(1 to -100, 2 to 362),
                targetIndex = 0,
                estimatedOffsetFromFirstPx = -462f,
            ),
            0.001f,
        )

        // Jos (Down-nav rapid) către rândul 3 aflat în afara ecranului
        assertEquals(
            824f,
            verticalScrollDeltaPx(
                firstVisibleIndex = 1,
                firstVisibleScrollOffset = 100,
                visibleOffsets = mapOf(1 to -100, 2 to 362),
                targetIndex = 3,
                estimatedOffsetFromFirstPx = 924f,
            ),
            0.001f,
        )

        // Când ținta este vizibilă, folosește offset-ul măsurat exact
        assertEquals(
            362f,
            verticalScrollDeltaPx(
                firstVisibleIndex = 1,
                firstVisibleScrollOffset = 100,
                visibleOffsets = mapOf(1 to -100, 2 to 362),
                targetIndex = 2,
                estimatedOffsetFromFirstPx = 999f,
            ),
            0.001f,
        )
    }

    @Test
    fun fixedFocusRowScopeIsSlotActivePresizesTargetSlotEvenWhenRowIsInactive() {
        var currentFocused = 2
        var rowActive = false
        val scope = FixedFocusRowScope(
            requesterLookup = { androidx.compose.ui.focus.FocusRequester() },
            onItemFocused = { currentFocused = it },
            getFocusedIndex = { currentFocused },
            getRowHasFocus = { rowActive },
        )

        // R3: Chiar și când rândul nu are focus (rowActive = false), slotul țintă (index == focusedIndex)
        // este marcat activ pentru pre-lărgire landscape (298dp) pe durata deplasării verticale LazyColumn.
        assertFalse(scope.rowHasFocus)
        assertEquals(2, scope.focusedIndex)
        assertTrue("Slotul 2 trebuie să fie activ pentru pre-mărire", scope.isSlotActive(2))
        assertFalse("Slotul 0 nu trebuie să fie activ", scope.isSlotActive(0))
        assertFalse("Slotul 1 nu trebuie să fie activ", scope.isSlotActive(1))
        assertFalse("Slotul 3 nu trebuie să fie activ", scope.isSlotActive(3))

        // Când rândul primește focus efectiv
        rowActive = true
        assertTrue(scope.rowHasFocus)
        assertTrue(scope.isSlotActive(2))
    }

    @Test
    fun unitaryCardLandscapeResolutionBetweenTwoVisibleRows() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val cardWidth = tv.cardWidth // 298.dp
        val posterWidth = tv.posterWidth // 112.dp

        // Cazul 1: Două rânduri vizibile simultan (niciunul nu e entrant, isEnteringRow = false)
        // Rândul A are focus (rowHasFocus = true)
        val rowAFocusedCard = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = true,
            isFocused = false,
            isTargetSlot = true,
            isEnteringRow = false,
        )
        assertTrue("Rândul care deține focusul trebuie să aibă cardul activ mărit în landscape", rowAFocusedCard)
        assertEquals(cardWidth, resolveCardTargetWidth(rowAFocusedCard, cardWidth, posterWidth))

        val rowANonTargetCard = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = true,
            isFocused = false,
            isTargetSlot = false,
            isEnteringRow = false,
        )
        assertFalse("Cardurile ne-focalizate din rândul activ rămân portrait", rowANonTargetCard)
        assertEquals(posterWidth, resolveCardTargetWidth(rowANonTargetCard, cardWidth, posterWidth))

        // Rândul B este vizibil dar NU deține focusul (rowHasFocus = false)
        val rowBTargetCard = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = false,
            isFocused = false,
            isTargetSlot = true,
            isEnteringRow = false,
        )
        assertFalse("Rândul ne-focalizat NU trebuie să-și mărească cardurile nici la targetSlot", rowBTargetCard)
        assertEquals(posterWidth, resolveCardTargetWidth(rowBTargetCard, cardWidth, posterWidth))

        val rowBNonTargetCard = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = false,
            isFocused = false,
            isTargetSlot = false,
            isEnteringRow = false,
        )
        assertFalse("Toate cardurile rândului ne-focalizat rămân portrait", rowBNonTargetCard)
        assertEquals(posterWidth, resolveCardTargetWidth(rowBNonTargetCard, cardWidth, posterWidth))

        // Tranziția între cele 2 rânduri vizibile se face animat cu durata normală de 150ms
        assertEquals(150, resolveCardAnimationDurationMs(isEnteringRow = false))
    }

    @Test
    fun enteringRowFromOffscreenPresizesTargetCardDirectlyInLandscapeWithoutAnimation() {
        val tv = layoutSpecFor(isTv = true, widthDp = 960)
        val cardWidth = tv.cardWidth // 298.dp
        val posterWidth = tv.posterWidth // 112.dp

        // Rândul intră din exterior (isEnteringRow = true), chiar dacă nu are încă focusul pe primul cadru
        val enteringTargetCard = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = false,
            isFocused = false,
            isTargetSlot = true,
            isEnteringRow = true,
        )
        assertTrue("Rândul entrant trebuie să aibă cardul țintă deja extins landscape la intrarea pe ecran", enteringTargetCard)
        assertEquals(cardWidth, resolveCardTargetWidth(enteringTargetCard, cardWidth, posterWidth))

        // Durata animației pentru rând entrant este 0ms (snap direct, fără lățire ulterioară pe ecran)
        assertEquals(0, resolveCardAnimationDurationMs(isEnteringRow = true))

        // Cardurile non-țintă din rândul entrant rămân portrait
        val enteringNonTargetCard = resolveCardLandscape(
            canExpand = true,
            rowHasFocus = false,
            isFocused = false,
            isTargetSlot = false,
            isEnteringRow = true,
        )
        assertFalse(enteringNonTargetCard)
        assertEquals(posterWidth, resolveCardTargetWidth(enteringNonTargetCard, cardWidth, posterWidth))
    }

    @Test
    fun nonTvDevicesNeverExpandToLandscapeRegardlessOfFocusState() {
        val nonTvTargetCard = resolveCardLandscape(
            canExpand = false,
            rowHasFocus = true,
            isFocused = true,
            isTargetSlot = true,
            isEnteringRow = true,
        )
        assertFalse("Pe dispozitive non-TV sau grile fără canExpand, cardul nu devine landscape", nonTvTargetCard)
    }

    private class FakeLazyListItemInfo(
        override val index: Int,
        override val size: Int,
        override val offset: Int = 0,
        override val key: Any = index,
    ) : LazyListItemInfo

    @Test
    fun zeroAllocPendingShrinkMatchesListOverloadAndIgnoresTargetAndRightNeighbors() {
        val unfocusedWidthPx = 224f
        val visible = listOf(
            FakeLazyListItemInfo(index = 0, size = 400), // +176
            FakeLazyListItemInfo(index = 1, size = 596), // +372
            FakeLazyListItemInfo(index = 2, size = 200), // sub unfocused -> 0
            FakeLazyListItemInfo(index = 3, size = 596), // ținta (>= targetIndex -> ignorată)
            FakeLazyListItemInfo(index = 4, size = 596), // dreapta țintei (ignorată)
        )
        val expected = fixedFocusPendingShrinkPx(listOf(400f, 596f, 200f), unfocusedWidthPx)
        val actual = fixedFocusPendingShrinkPx(visible, targetIndex = 3, unfocusedWidthPx = unfocusedWidthPx)
        assertEquals(expected, actual, 0.001f)
        assertEquals(0f, fixedFocusPendingShrinkPx(emptyList(), targetIndex = 0, unfocusedWidthPx = unfocusedWidthPx), 0.001f)
        assertEquals(0f, fixedFocusPendingShrinkPx(visible, targetIndex = 0, unfocusedWidthPx = unfocusedWidthPx), 0.001f)
    }

    @Test
    fun itemModifierCachesInstancesPerIndexAndPrunesOnShrink() {
        val scope = FixedFocusRowScope(
            requesterLookup = { FocusRequester() },
            onItemFocused = {},
        )
        val mod0First = scope.itemModifier(0)
        val mod0Second = scope.itemModifier(0)
        val mod1First = scope.itemModifier(1)
        val mod2First = scope.itemModifier(2)

        assertSame("Apelurile repetate pentru același index trebuie să returneze același Modifier", mod0First, mod0Second)
        assertNotSame(mod0First, mod1First)

        scope.pruneItemModifiers(maxCount = 1)
        assertSame("Indexul 0 rămas sub maxCount trebuie păstrat în cache", mod0First, scope.itemModifier(0))
        assertNotSame("Indexul 2 eliminat la prune trebuie recreat la următorul acces", mod2First, scope.itemModifier(2))

        // Chei sparse: doar {0, 7, 9} în cache (size == 3), dar maxCount scade la 5 -> 7 și 9 trebuie curățate.
        val mod7 = scope.itemModifier(7)
        val mod9 = scope.itemModifier(9)
        scope.pruneItemModifiers(maxCount = 5)
        assertSame(mod0First, scope.itemModifier(0))
        assertNotSame("Cheia sparsă 7 >= maxCount (5) trebuie curățată chiar dacă size < maxCount", mod7, scope.itemModifier(7))
        assertNotSame("Cheia sparsă 9 >= maxCount (5) trebuie curățată chiar dacă size < maxCount", mod9, scope.itemModifier(9))
    }

    @Test
    fun slotActiveDerivedStateOnlyInvalidatesPreviouslyAndNewlyFocusedSlots() {
        val focusedIndex = mutableIntStateOf(0)
        val scope = FixedFocusRowScope(
            requesterLookup = { FocusRequester() },
            onItemFocused = { focusedIndex.intValue = it },
            getFocusedIndex = { focusedIndex.intValue },
        )
        val slot0 = derivedStateOf { scope.isSlotActive(0) }
        val slot1 = derivedStateOf { scope.isSlotActive(1) }
        val slot2 = derivedStateOf { scope.isSlotActive(2) }

        val observer = SnapshotStateObserver { it() }
        observer.start()
        try {
            var inv0 = 0
            var inv1 = 0
            var inv2 = 0
            observer.observeReads("slot0", { inv0++ }) { slot0.value }
            observer.observeReads("slot1", { inv1++ }) { slot1.value }
            observer.observeReads("slot2", { inv2++ }) { slot2.value }

            Snapshot.withMutableSnapshot { focusedIndex.intValue = 1 }
            assertEquals("Slotul 0 pierzător trebuie invalidat", 1, inv0)
            assertEquals("Slotul 1 câștigător trebuie invalidat", 1, inv1)
            assertEquals("Slotul 2 neafectat NU trebuie invalidat", 0, inv2)
        } finally {
            observer.stop()
            observer.clear()
        }
    }
}
