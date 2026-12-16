package ro.ak.vodunify.ui.navigation

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabBackTest {

    @Test
    fun resolveMainTabBackStepCoversAllThreeSteps() {
        assertEquals(
            MainTabBackStep.ROW_START,
            resolveMainTabBackStep(step1CanMoveToRowStart = true, step2CanMoveToTop = true),
        )
        assertEquals(
            MainTabBackStep.ROW_START,
            resolveMainTabBackStep(step1CanMoveToRowStart = true, step2CanMoveToTop = false),
        )
        assertEquals(
            MainTabBackStep.TOP,
            resolveMainTabBackStep(step1CanMoveToRowStart = false, step2CanMoveToTop = true),
        )
        assertEquals(
            MainTabBackStep.EXIT_PROMPT,
            resolveMainTabBackStep(step1CanMoveToRowStart = false, step2CanMoveToTop = false),
        )
    }

    @Test
    fun threeStepBackChainAdvancesFromRowItemToRowStartToTopToExitPrompt() {
        var rowIndex = 2
        var itemIndex = 3
        var exitOpened = false

        fun pressBack() {
            val step1 = itemIndex > 0
            val step2 = rowIndex > 0
            when (resolveMainTabBackStep(step1, step2)) {
                MainTabBackStep.ROW_START -> itemIndex = 0
                MainTabBackStep.TOP -> {
                    rowIndex = 0
                    itemIndex = 0
                }
                MainTabBackStep.EXIT_PROMPT -> exitOpened = true
            }
        }

        // Pasul 1: element din interiorul rândului -> începutul rândului curent
        pressBack()
        assertEquals(2, rowIndex)
        assertEquals(0, itemIndex)
        assertEquals(false, exitOpened)

        // Pasul 2: de la începutul rândului -> începutul primului rând / zona de sus
        pressBack()
        assertEquals(0, rowIndex)
        assertEquals(0, itemIndex)
        assertEquals(false, exitOpened)

        // Pasul 3: de la începutul primului rând / zona de sus -> dialogul de ieșire
        pressBack()
        assertEquals(true, exitOpened)
    }

    @Test
    fun derivedStateOfIsolatesHotScrollAndFocusReadsFromScreenComposition() {
        val firstVisibleItemIndex = mutableIntStateOf(0)
        val firstVisibleItemScrollOffset = mutableIntStateOf(0)
        val rowHasFocus = mutableStateOf(true)
        val rowFocusedIndex = mutableIntStateOf(0)

        val step1 = derivedStateOf { rowHasFocus.value && rowFocusedIndex.intValue > 0 }
        val step2 = derivedStateOf {
            firstVisibleItemIndex.intValue > 0 || firstVisibleItemScrollOffset.intValue > 0
        }
        val enabled = derivedStateOf { step1.value || step2.value }

        val observer = SnapshotStateObserver { it() }
        observer.start()
        try {
            var stepInvalidations = 0
            var enabledInvalidations = 0
            val stepScopeKey = Any()
            val enabledScopeKey = Any()
            val onStepChanged: (Any) -> Unit = { stepInvalidations++ }
            val onEnabledChanged: (Any) -> Unit = { enabledInvalidations++ }

            fun observeHandlerState(): MainTabBackStep {
                var result = MainTabBackStep.EXIT_PROMPT
                observer.observeReads(stepScopeKey, onStepChanged) {
                    val isEnabled = enabled.value
                    val s1 = step1.value
                    val s2 = step2.value
                    result = if (isEnabled) resolveMainTabBackStep(s1, s2) else MainTabBackStep.EXIT_PROMPT
                }
                observer.observeReads(enabledScopeKey, onEnabledChanged) {
                    enabled.value
                }
                return result
            }

            assertEquals(MainTabBackStep.EXIT_PROMPT, observeHandlerState())
            assertEquals(0, stepInvalidations)
            assertEquals(0, enabledInvalidations)

            // 1. Scroll vertical pornește (0 -> 15px): step2 devine true, enabled devine true (1 invalidare)
            Snapshot.withMutableSnapshot { firstVisibleItemScrollOffset.intValue = 15 }
            assertEquals(1, stepInvalidations)
            assertEquals(1, enabledInvalidations)
            assertEquals(MainTabBackStep.TOP, observeHandlerState())

            // 2. Scroll continuu (15 -> 48 -> 120px, index 0 -> 3): starea derivată rămâne true -> 0 invalidări noi
            Snapshot.withMutableSnapshot {
                firstVisibleItemIndex.intValue = 1
                firstVisibleItemScrollOffset.intValue = 48
            }
            Snapshot.withMutableSnapshot {
                firstVisibleItemIndex.intValue = 3
                firstVisibleItemScrollOffset.intValue = 120
            }
            assertEquals(1, stepInvalidations)
            assertEquals(1, enabledInvalidations)

            // 3. Navigare orizontală pe rând (0 -> 1): step1 devine true (trecere TOP -> ROW_START),
            //    în timp ce enabled rămâne true -> 0 invalidări noi pentru `enabled`!
            Snapshot.withMutableSnapshot { rowFocusedIndex.intValue = 1 }
            assertEquals(2, stepInvalidations)
            assertEquals(1, enabledInvalidations)
            assertEquals(MainTabBackStep.ROW_START, observeHandlerState())

            // 4. Navigare orizontală mai departe (1 -> 2 -> 4): step1 rămâne true -> 0 invalidări noi
            Snapshot.withMutableSnapshot { rowFocusedIndex.intValue = 2 }
            Snapshot.withMutableSnapshot { rowFocusedIndex.intValue = 4 }
            assertEquals(2, stepInvalidations)
            assertEquals(1, enabledInvalidations)

            // 5. Revenire la începutul rândului (4 -> 0) și apoi la top (index=0, offset=0)
            Snapshot.withMutableSnapshot { rowFocusedIndex.intValue = 0 }
            assertEquals(3, stepInvalidations)
            assertEquals(1, enabledInvalidations)
            assertEquals(MainTabBackStep.TOP, observeHandlerState())

            Snapshot.withMutableSnapshot {
                firstVisibleItemIndex.intValue = 0
                firstVisibleItemScrollOffset.intValue = 0
            }
            assertEquals(4, stepInvalidations)
            assertEquals(2, enabledInvalidations)
            assertEquals(MainTabBackStep.EXIT_PROMPT, observeHandlerState())
            assertFalse(step1.value)
            assertFalse(step2.value)
            assertFalse(enabled.value)
        } finally {
            observer.stop()
            observer.clear()
        }
    }
}
