package ro.ak.vodunify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VodUnifyAppCacheTest {
    private val minBytes = 32 * 1024 * 1024
    private val maxBytes = 72 * 1024 * 1024

    @Test
    fun `tvCoilMemoryCacheBytes clamps low memory classes to 32 MB`() {
        assertEquals(minBytes, tvCoilMemoryCacheBytes(-1))
        assertEquals(minBytes, tvCoilMemoryCacheBytes(0))
        assertEquals(minBytes, tvCoilMemoryCacheBytes(64))
        assertEquals(minBytes, tvCoilMemoryCacheBytes(128))
        assertEquals(minBytes, tvCoilMemoryCacheBytes(177))
    }

    @Test
    fun `tvCoilMemoryCacheBytes computes 18 percent within safe bounds`() {
        val expected192 = ((192L * 1024L * 1024L * 18L) / 100L).toInt()
        val expected256 = ((256L * 1024L * 1024L * 18L) / 100L).toInt()

        assertEquals(expected192, tvCoilMemoryCacheBytes(192))
        assertEquals(expected256, tvCoilMemoryCacheBytes(256))
        assertTrue(tvCoilMemoryCacheBytes(178) > minBytes)
        assertTrue(tvCoilMemoryCacheBytes(192) in minBytes..maxBytes)
        assertTrue(tvCoilMemoryCacheBytes(256) in minBytes..maxBytes)
    }

    @Test
    fun `tvCoilMemoryCacheBytes clamps high memory classes to 72 MB`() {
        assertEquals(maxBytes, tvCoilMemoryCacheBytes(400))
        assertEquals(maxBytes, tvCoilMemoryCacheBytes(401))
        assertEquals(maxBytes, tvCoilMemoryCacheBytes(512))
        assertEquals(maxBytes, tvCoilMemoryCacheBytes(1024))
    }
}
