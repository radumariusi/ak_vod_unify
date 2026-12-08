package ro.ak.vodunify.ui.components

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusScaleStateTest {
    @Test
    fun instantUpdateChangesCurrentScaleAndNotifiesSnapshotObserverReadBeforeFocus() {
        val state = FocusScaleState()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            assertEquals(1f, state.currentScale, 0.0001f)

            var invalidated = false
            val readStates = mutableSetOf<Any>()
            var initialRead = 0f
            Snapshot.observe(readObserver = { readStates += it }) {
                initialRead = state.currentScale
            }
            assertEquals(1f, initialRead, 0.0001f)
            assertTrue("Citirea inițială trebuie să înregistreze state-ul observabil", readStates.isNotEmpty())

            val handle = Snapshot.registerApplyObserver { changed, _ ->
                if (changed.any { it in readStates }) invalidated = true
            }
            try {
                Snapshot.withMutableSnapshot {
                    state.update(focused = true, targetScale = CARD_FOCUS_SCALE, scope = scope, instant = true)
                }
                assertEquals(CARD_FOCUS_SCALE, state.currentScale, 0.0001f)
                assertTrue("Modificarea cu instant=true trebuie să invalideze observatorii care au citit currentScale înainte de focus", invalidated)

                Snapshot.withMutableSnapshot {
                    state.update(focused = false, targetScale = CARD_FOCUS_SCALE, scope = scope, instant = true)
                }
                assertEquals(1f, state.currentScale, 0.0001f)
            } finally {
                handle.dispose()
            }
        } finally {
            scope.cancel()
        }
    }
}
