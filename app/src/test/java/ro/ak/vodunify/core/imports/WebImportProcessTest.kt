package ro.ak.vodunify.core.imports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.isMainAppProcess
import java.io.File
import kotlin.io.path.createTempDirectory

class WebImportProcessTest {
    @Test
    fun isMainAppProcessRecognizesPrimaryAndIsolatesWebimport() {
        assertTrue(isMainAppProcess(null, "ro.ak.vodunify"))
        assertTrue(isMainAppProcess("", "ro.ak.vodunify"))
        assertTrue(isMainAppProcess("ro.ak.vodunify", "ro.ak.vodunify"))
        assertFalse(isMainAppProcess("ro.ak.vodunify:webimport", "ro.ak.vodunify"))
    }

    @Test
    fun sanitizeInboxFileNameRejectsTraversalAndInvalidExtensions() {
        assertEquals("batch-123.json", WebImportProcess.sanitizeInboxFileName("batch-123.json"))
        assertNull(WebImportProcess.sanitizeInboxFileName(null))
        assertNull(WebImportProcess.sanitizeInboxFileName(""))
        assertNull(WebImportProcess.sanitizeInboxFileName("../secret.json"))
        assertNull(WebImportProcess.sanitizeInboxFileName("sub/batch.json"))
        assertNull(WebImportProcess.sanitizeInboxFileName("sub\\batch.json"))
        assertNull(WebImportProcess.sanitizeInboxFileName("batch.txt"))
    }

    @Test
    fun hasCookieFileInDataDirDetectsCookiesWithoutLoadingWebView() {
        val dir = createTempDirectory("webimport-test").toFile()
        try {
            assertFalse(WebImportProcess.hasCookieFileInDataDir(null))
            assertFalse(WebImportProcess.hasCookieFileInDataDir(dir))

            val emptyCookie = File(dir, "app_webview/Default/Cookies").apply {
                parentFile?.mkdirs()
                createNewFile()
            }
            assertFalse(WebImportProcess.hasCookieFileInDataDir(dir))

            emptyCookie.writeText("SQLite format 3")
            assertTrue(WebImportProcess.hasCookieFileInDataDir(dir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
