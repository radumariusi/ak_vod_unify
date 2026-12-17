package ro.ak.vodunify.ui.details

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubePlayerHelperTest {

    @Test
    fun `sanitizeVideoKey accepts valid keys and rejects invalid or dangerous input`() {
        assertEquals("dQw4w9WgXcQ", YoutubePlayerHelper.sanitizeVideoKey("dQw4w9WgXcQ"))
        assertEquals("s_761G_v-7M", YoutubePlayerHelper.sanitizeVideoKey(" s_761G_v-7M "))
        assertEquals("abc_123-XYZ", YoutubePlayerHelper.sanitizeVideoKey("abc_123-XYZ"))

        // Exact boundary length checks: 6 is min, 32 is max
        assertEquals("abcdef", YoutubePlayerHelper.sanitizeVideoKey("abcdef"))
        assertEquals("123456", YoutubePlayerHelper.sanitizeVideoKey("123456"))
        assertEquals("_-_-_-", YoutubePlayerHelper.sanitizeVideoKey("_-_-_-"))
        assertEquals("a".repeat(32), YoutubePlayerHelper.sanitizeVideoKey("a".repeat(32)))

        // Boundary violations: 5 chars is too short, 33 is too long
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("abcde"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("12345"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("a".repeat(33)))

        // Rejects null, blank, spaces, or malicious characters
        assertNull(YoutubePlayerHelper.sanitizeVideoKey(null))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey(""))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("   "))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("abc def"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("abc\ndef"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("dQw4w9WgXcQ<script>"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("dQw4w9WgXcQ' OR '1'='1"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("dQw4w9WgXcQ; rm -rf /"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("dQw4w9WgXcQ\"onload=\"alert(1)"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("\u0000dQw4w9WgXcQ"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("dQw4w9WgXc🔥"))
        assertNull(YoutubePlayerHelper.sanitizeVideoKey("dqw4w9wgxcä"))
    }

    @Test
    fun `isEmbedFallbackError recognizes 101 150 152 153 and ignores all other codes`() {
        assertTrue(YoutubePlayerHelper.isEmbedFallbackError(101))
        assertTrue(YoutubePlayerHelper.isEmbedFallbackError(150))
        assertTrue(YoutubePlayerHelper.isEmbedFallbackError(152))
        assertTrue(YoutubePlayerHelper.isEmbedFallbackError(153))

        // Boundary codes adjacent to embed fallback codes
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(100))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(102))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(149))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(151))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(154))

        // Common errors and extreme values
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(0))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(-1))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(2))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(5))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(200))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(404))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(500))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(Int.MAX_VALUE))
        assertFalse(YoutubePlayerHelper.isEmbedFallbackError(Int.MIN_VALUE))
    }

    @Test
    fun `iframeHtml injects sanitized key and strips single quotes on un-sanitized fallback`() {
        val normalHtml = YoutubePlayerHelper.iframeHtml("dQw4w9WgXcQ")
        assertTrue(normalHtml.contains("videoId: 'dQw4w9WgXcQ'"))
        assertTrue(normalHtml.contains("https://www.youtube-nocookie.com"))
        assertTrue(normalHtml.contains("strict-origin-when-cross-origin"))
        assertTrue(normalHtml.contains("origin: window.location.origin"))

        // Malformed or injection attempts in key
        val injectedHtml = YoutubePlayerHelper.iframeHtml("bad'key'inject")
        assertFalse(injectedHtml.contains("bad'key'inject"))
        assertTrue(injectedHtml.contains("badkeyinject"))
    }

    @Test
    fun `resolveRemoteKey maps dpad and media controls correctly`() {
        // Back / Escape -> CLOSE
        assertEquals(
            YoutubeRemoteAction.CLOSE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.Back,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.CLOSE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.Escape,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = true,
            ),
        )

        // DirectionLeft / MediaRewind -> SEEK_BACK (only when external button not focused)
        assertEquals(
            YoutubeRemoteAction.SEEK_BACK,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.SEEK_BACK,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.MediaRewind,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.NONE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionLeft,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = true,
            ),
        )

        // DirectionRight / MediaFastForward -> SEEK_FORWARD (only when external button not focused)
        assertEquals(
            YoutubeRemoteAction.SEEK_FORWARD,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.SEEK_FORWARD,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.MediaFastForward,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.NONE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionRight,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = true,
            ),
        )

        // Center / Enter / PlayPause -> TOGGLE_PLAY_PAUSE
        assertEquals(
            YoutubeRemoteAction.TOGGLE_PLAY_PAUSE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionCenter,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.TOGGLE_PLAY_PAUSE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.MediaPlayPause,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
        assertEquals(
            YoutubeRemoteAction.NONE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionCenter,
                type = KeyEventType.KeyDown,
                repeatCount = 0,
                onExternalButtonFocused = true,
            ),
        )

        // KeyUp ignored
        assertEquals(
            YoutubeRemoteAction.NONE,
            YoutubePlayerHelper.resolveRemoteKey(
                key = Key.DirectionCenter,
                type = KeyEventType.KeyUp,
                repeatCount = 0,
                onExternalButtonFocused = false,
            ),
        )
    }

    @Test
    fun `watchUrl and embedUrl construct valid YouTube URLs`() {
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", YoutubePlayerHelper.watchUrl("dQw4w9WgXcQ"))
        assertEquals(
            "https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ?autoplay=1&rel=0&modestbranding=1&playsinline=1&enablejsapi=1",
            YoutubePlayerHelper.embedUrl("dQw4w9WgXcQ"),
        )
    }
}
