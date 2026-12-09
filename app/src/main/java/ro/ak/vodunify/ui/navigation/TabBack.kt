package ro.ak.vodunify.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import ro.ak.vodunify.ui.components.clearReturningFocus

internal enum class MainTabBackStep {
    ROW_START,
    TOP,
    EXIT_PROMPT,
}

internal fun resolveMainTabBackStep(
    step1CanMoveToRowStart: Boolean,
    step2CanMoveToTop: Boolean,
): MainTabBackStep = when {
    step1CanMoveToRowStart -> MainTabBackStep.ROW_START
    step2CanMoveToTop -> MainTabBackStep.TOP
    else -> MainTabBackStep.EXIT_PROMPT
}

@Composable
internal fun MainTabBackHandler(
    step1CanMoveToRowStart: Boolean,
    onStep1RowStart: suspend () -> Unit,
    step2CanMoveToTop: Boolean,
    onStep2Top: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clearFocus = clearReturningFocus()
    val currentStep1 by rememberUpdatedState(step1CanMoveToRowStart)
    val currentOnStep1 by rememberUpdatedState(onStep1RowStart)
    val currentStep2 by rememberUpdatedState(step2CanMoveToTop)
    val currentOnStep2 by rememberUpdatedState(onStep2Top)

    BackHandler(enabled = step1CanMoveToRowStart || step2CanMoveToTop) {
        when (resolveMainTabBackStep(currentStep1, currentStep2)) {
            MainTabBackStep.ROW_START -> {
                clearFocus()
                scope.launch { currentOnStep1() }
            }
            MainTabBackStep.TOP -> {
                clearFocus()
                scope.launch { currentOnStep2() }
            }
            MainTabBackStep.EXIT_PROMPT -> Unit
        }
    }
}

@Composable
internal fun TabBackToStart(scrollToStart: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    val clearFocus = clearReturningFocus()
    val focusTab = LocalTabTopFocus.current
    BackHandler {
        clearFocus()
        scope.launch {
            scrollToStart()
            focusTab()
        }
    }
}
