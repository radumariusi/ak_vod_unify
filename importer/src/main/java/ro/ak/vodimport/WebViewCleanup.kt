package ro.ak.vodimport

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import java.io.File

/**
 * Curăță datele grele acumulate de Chromium WebView (`Service Worker`, cache, `IndexedDB`, `GPUCache`)
 * păstrând intacte cookie-urile de autentificare (`Cookies`, `Local Storage`), ca sesiunea Netflix /
 * Prime Video să rămână activă fără zeci de MB blocați în Datele Utilizatorului.
 */
object WebViewCleanup {
    @Volatile
    private var webViewActiveInProcess = false

    fun markWebViewActive() {
        webViewActiveInProcess = true
    }

    /**
     * Șterge subfolderele de cache/Service Worker din `app_webview` înainte ca WebView să fie pornit
     * în acest proces (fără risc de conflict cu Chromium).
     */
    fun pruneBeforeInit(context: Context) {
        if (webViewActiveInProcess) return
        val dataDir = context.applicationInfo.dataDir?.let(::File)
            ?: context.filesDir.parentFile
            ?: return
        val webViewDir = File(dataDir, "app_webview")
        if (webViewDir.isDirectory) {
            val defaultDir = File(webViewDir, "Default")
            val targets = listOf(
                File(defaultDir, "Service Worker"),
                File(defaultDir, "Cache"),
                File(defaultDir, "Code Cache"),
                File(defaultDir, "GPUCache"),
                File(defaultDir, "IndexedDB"),
                File(defaultDir, "blob_storage"),
                File(defaultDir, "File System"),
                File(defaultDir, "VideoDecodeStats"),
                File(webViewDir, "ShaderCache"),
                File(webViewDir, "GrShaderCache"),
                File(webViewDir, "Crashpad"),
                File(webViewDir, "BrowserMetrics"),
            )
            targets.forEach { dir ->
                if (dir.exists()) runCatching { dir.deleteRecursively() }
            }
        }
        val cacheWebView = File(context.cacheDir, "WebView")
        if (cacheWebView.exists()) runCatching { cacheWebView.deleteRecursively() }
    }

    /** Salvează cookie-urile și golește cache-ul de disc al instanței WebView la închidere. */
    fun flushAndClearCache(webView: WebView) {
        runCatching { CookieManager.getInstance().flush() }
        runCatching {
            webView.clearCache(true)
            webView.clearHistory()
            webView.clearFormData()
        }
    }
}
