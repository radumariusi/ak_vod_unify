package ro.ak.vodunify.ui.search

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchHelperTest {

    @Test
    fun pickBestResultReturnsFirstNonBlankTrimmedMatch() {
        assertNull(VoiceSearchHelper.pickBestResult(null))
        assertNull(VoiceSearchHelper.pickBestResult(emptyList()))
        assertNull(VoiceSearchHelper.pickBestResult(listOf(" ", "\t")))
        assertEquals("Lord of the Rings", VoiceSearchHelper.pickBestResult(listOf(" ", "  Lord of the Rings ", "The Hobbit")))
    }

    @Test
    fun errorMessageRoCoversCommonSpeechErrors() {
        assertTrue(VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_NO_MATCH).contains("Încearcă"))
        assertTrue(VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_SPEECH_TIMEOUT).contains("telecomandă"))
        assertTrue(VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_AUDIO).contains("Microfonul"))
        assertTrue(VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_NETWORK).contains("conexiune"))
        assertTrue(VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS).contains("permisiunea"))
        assertTrue(VoiceSearchHelper.errorMessageRo(999).isNotBlank())
    }
}
