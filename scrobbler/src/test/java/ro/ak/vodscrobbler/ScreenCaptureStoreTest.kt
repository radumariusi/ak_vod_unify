package ro.ak.vodscrobbler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCaptureStoreTest {
    private fun frame(idx: Int, atMs: Long) = CaptureFrameMeta(
        id = "f_$idx",
        sessionId = "s_1",
        pkg = "com.debridstream.tv",
        app = "DebridStream",
        at = atMs,
        elapsedMs = atMs,
        lastSeenAt = atMs,
        ended = false,
    )

    @Test
    fun blankLumaDetectsBlackFrames() {
        assertTrue(ScreenCaptureStore.isBlankLuma(ByteArray(144) { 2 }))
        val bright = ByteArray(144) { 4 }
        bright[10] = 90
        assertFalse(ScreenCaptureStore.isBlankLuma(bright))
    }

    @Test
    fun meanAbsDiffDistinguishesStaticFromChanged() {
        val a = ByteArray(144) { 40 }
        val b = ByteArray(144) { 41 }
        val c = ByteArray(144) { 90 }
        assertTrue(ScreenCaptureStore.meanAbsDiff(a, b) < 4)
        assertTrue(ScreenCaptureStore.meanAbsDiff(a, c) >= 40)
    }

    @Test
    fun pruneFramesPreservesOpeningAndClosingOsd() {
        val all = (0 until 120).map { i -> frame(i, i * 5_000L) }
        val kept = ScreenCaptureStore.pruneFrames(all, maxFrames = 36, protectHead = 6, protectTail = 10)
        assertEquals(36, kept.size)
        // Primele 6 cadre (OSD de pornire) rămân intacte
        assertEquals((0 until 6).map { "f_$it" }, kept.take(6).map { it.id })
        // Ultimele 10 cadre (OSD de pauză / ieșire) rămân intacte
        assertEquals((110 until 120).map { "f_$it" }, kept.takeLast(10).map { it.id })
        // Rămân în ordine cronologică strictă
        assertTrue(kept.zipWithNext().all { (a, b) -> a.at < b.at })
    }
}
