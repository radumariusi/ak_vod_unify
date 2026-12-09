package ro.ak.vodunify.ui.navigation

import org.junit.Assert.assertEquals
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
}
