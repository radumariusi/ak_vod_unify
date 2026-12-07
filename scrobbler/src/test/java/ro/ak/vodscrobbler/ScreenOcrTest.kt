package ro.ak.vodscrobbler

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenOcrTest {
    @Test
    fun splitsWideHorizontalGapsAndFeedsDebridStreamParser() {
        val items = ScreenOcr.extractItems(
            listOf(
                listOf(
                    OcrWord("MobLand", 40, 30, 180, 60),
                    OcrWord("12:46", 780, 30, 845, 60),
                    OcrWord("AM", 852, 30, 895, 60),
                ),
                listOf(
                    OcrWord("S2:E10", 40, 72, 130, 96),
                    OcrWord("-", 138, 72, 150, 96),
                    OcrWord("The", 158, 72, 200, 96),
                    OcrWord("Queen", 208, 72, 280, 96),
                    OcrWord("Is", 288, 72, 310, 96),
                    OcrWord("Dead", 318, 72, 375, 96),
                    OcrWord("Ends", 730, 72, 785, 96),
                    OcrWord("at", 792, 72, 815, 96),
                    OcrWord("12:48", 822, 72, 885, 96),
                    OcrWord("AM", 892, 72, 930, 96),
                ),
                listOf(
                    OcrWord("43:53", 40, 480, 110, 505),
                    OcrWord("02:12", 830, 480, 900, 505),
                ),
            ),
        )
        val guess = ScreenText.guess(items, "DebridStream")
        val times = ScreenText.times(items)
        assertEquals("MobLand", guess?.title)
        assertEquals("S2:E10 - The Queen Is Dead", guess?.subtitle)
        assertEquals((43 * 60 + 53) * 1000L, times.positionMs)
        assertEquals((46 * 60 + 5) * 1000L, times.durationMs)
    }
}
