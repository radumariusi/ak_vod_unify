package ro.ak.vodunify.ui.navigation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SplashChallengerTest {

    @Test
    fun boundaryCheckJustBeforeAndAfter1500MsWhenReadyEarly() = runTest {
        val homeReady = MutableStateFlow(true)
        var splashVisible = true

        backgroundScope.launch {
            delay(MIN_SPLASH_MS)
            if (!homeReady.value) {
                withTimeoutOrNull(MAX_SPLASH_MS - MIN_SPLASH_MS) {
                    homeReady.first { it }
                }
            }
            splashVisible = false
        }

        // Exact boundary probe: 1499ms -> must remain true
        advanceTimeBy(1499L)
        testScheduler.runCurrent()
        assertTrue("La 1499ms splash screen-ul încă trebuie să fie vizibil", splashVisible)

        // At 1500ms -> must become false immediately
        advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertFalse("La exact 1500ms cu date gata, splash-ul trebuie să dispară", splashVisible)
    }

    @Test
    fun boundaryCheckJustBeforeAndAfter15000MsWhenNeverReady() = runTest {
        val homeReady = MutableStateFlow(false)
        var splashVisible = true

        backgroundScope.launch {
            delay(MIN_SPLASH_MS)
            if (!homeReady.value) {
                withTimeoutOrNull(MAX_SPLASH_MS - MIN_SPLASH_MS) {
                    homeReady.first { it }
                }
            }
            splashVisible = false
        }

        // Advance to 14,999ms -> must still be visible
        advanceTimeBy(14_999L)
        testScheduler.runCurrent()
        assertTrue("La 14999ms cu rețeaua blocată, splash-ul încă protejează ecranul", splashVisible)

        // Advance 1ms to 15,000ms -> must be dismissed
        advanceTimeBy(1L)
        testScheduler.runCurrent()
        assertFalse("La exact 15000ms (timeout de siguranță R1), splash-ul trebuie forțat să dispară", splashVisible)
    }

    @Test
    fun rapidFlappingOfHomeReadyDoesNotCauseStallOrDoubleDismiss() = runTest {
        val homeReady = MutableStateFlow(false)
        var dismissCount = 0
        var splashVisible = true

        backgroundScope.launch {
            delay(MIN_SPLASH_MS)
            if (!homeReady.value) {
                withTimeoutOrNull(MAX_SPLASH_MS - MIN_SPLASH_MS) {
                    homeReady.first { it }
                }
            }
            splashVisible = false
            dismissCount++
        }

        // Flapping before 1500ms
        advanceTimeBy(500L)
        homeReady.value = true
        advanceTimeBy(200L)
        homeReady.value = false
        advanceTimeBy(300L)
        homeReady.value = true
        testScheduler.runCurrent()
        assertTrue("Înainte de MIN_SPLASH_MS flapping-ul nu trebuie să închidă prematur splash-ul", splashVisible)

        advanceTimeBy(500L) // t = 1500ms
        testScheduler.runCurrent()
        assertFalse("La 1500ms cu homeReady true, splash-ul s-a închis", splashVisible)
        assertEquals(1, dismissCount)

        // Further flapping after dismiss does not trigger double dismiss
        homeReady.value = false
        testScheduler.runCurrent()
        assertEquals(1, dismissCount)
    }

    @Test
    fun arrivalOfHomeReadyAtArbitraryPointBetweenMinAndMaxDismissesPromptly() = runTest {
        val homeReady = MutableStateFlow(false)
        var splashVisible = true

        backgroundScope.launch {
            delay(MIN_SPLASH_MS)
            if (!homeReady.value) {
                withTimeoutOrNull(MAX_SPLASH_MS - MIN_SPLASH_MS) {
                    homeReady.first { it }
                }
            }
            splashVisible = false
        }

        advanceTimeBy(7_320L)
        testScheduler.runCurrent()
        assertTrue(splashVisible)

        // Data arrives at t = 7320ms
        homeReady.value = true
        testScheduler.runCurrent()
        assertFalse("Splash screen-ul trebuie să se închidă instant când sosesc datele la 7.32s", splashVisible)
    }
}
