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
class SplashTimingTest {

    @Test
    fun splashTimeConstantsMatchSpecR1() {
        assertEquals(1_500L, MIN_SPLASH_MS)
        assertEquals(15_000L, MAX_SPLASH_MS)
        assertTrue(MAX_SPLASH_MS > MIN_SPLASH_MS)
        assertEquals(13_500L, MAX_SPLASH_MS - MIN_SPLASH_MS)
    }

    @Test
    fun fastStartupDismissesAtMinSplashTimeWhenDataIsInstantlyReady() = runTest {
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

        // La 1400ms splash-ul încă este vizibil
        advanceTimeBy(1_400L)
        assertTrue("Splash screen-ul trebuie să rămână vizibil cel puțin MIN_SPLASH_MS (1500ms)", splashVisible)

        // La 1500ms splash-ul se retrage imediat pentru pornire rapidă
        advanceTimeBy(100L)
        testScheduler.runCurrent()
        assertFalse("Splash screen-ul trebuie să se retragă la 1500ms când datele sunt gata", splashVisible)
    }

    @Test
    fun slowNetworkDismissesAsSoonAsHomeReadyArrivesBetweenMinAndMax() = runTest {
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

        advanceTimeBy(1_500L)
        testScheduler.runCurrent()
        assertTrue("La 1500ms cu date neîncărcate splash-ul continuă să aștepte", splashVisible)

        advanceTimeBy(2_000L) // t = 3500ms
        testScheduler.runCurrent()
        assertTrue("La 3500ms încă așteaptă rețeaua", splashVisible)

        // Datele sosesc la t = 3500ms
        homeReady.value = true
        testScheduler.runCurrent()
        assertFalse("Splash-ul trebuie să se închidă prompt la sosirea datelor", splashVisible)
    }

    @Test
    fun hungStartupForcesDismissAtMaxTimeout15Seconds() = runTest {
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

        advanceTimeBy(14_900L)
        testScheduler.runCurrent()
        assertTrue("La 14.9s splash-ul este încă activ pentru a proteja randarea parțială", splashVisible)

        advanceTimeBy(200L) // t = 15100ms
        testScheduler.runCurrent()
        assertFalse("La expirarea timeout-ului de 15s (MAX_SPLASH_MS), splash-ul trebuie forțat să dispară", splashVisible)
    }
}
