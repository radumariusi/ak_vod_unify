package ro.ak.vodunify.core.imports

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ro.ak.vodimport.NetflixRecent
import ro.ak.vodimport.WebViewCleanup
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Izolează WebView și CookieManager într-un proces separat și efemer (`:webimport`), astfel încât procesul
 * principal al interfeței să nu încarce niciodată Chromium (~540 MB spațiu nativ / 100–200 MB RAM).
 */
object WebImportProcess {
    val activeActivities = AtomicInteger(0)
    val activeScans = AtomicInteger(0)

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var pendingExit: Runnable? = null

    fun hasLocalNetflixCookieFile(context: Context): Boolean {
        val dataDir = context.applicationInfo.dataDir?.let(::File) ?: context.filesDir.parentFile
        return hasCookieFileInDataDir(dataDir)
    }

    internal fun hasCookieFileInDataDir(dataDir: File?): Boolean {
        if (dataDir == null) return false
        return listOf(
            File(dataDir, "app_webview/Default/Cookies"),
            File(dataDir, "app_webview/Default/Network/Cookies"),
        ).any { it.isFile && it.length() > 0L }
    }

    fun inboxDir(context: Context): File = File(context.filesDir, "webimport_inbox")

    fun sanitizeInboxFileName(name: String?): String? {
        if (name.isNullOrBlank()) return null
        if (!name.endsWith(".json")) return null
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return null
        return name
    }

    fun scheduleExitIfIdle(delayMs: Long = 1_500L) {
        mainHandler.post {
            pendingExit?.let(mainHandler::removeCallbacks)
            val exitTask = Runnable {
                pendingExit = null
                if (activeActivities.get() <= 0 && activeScans.get() <= 0) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }
            }
            pendingExit = exitTask
            mainHandler.postDelayed(exitTask, delayMs)
        }
    }

    fun cancelScheduledExit() {
        mainHandler.post {
            pendingExit?.let(mainHandler::removeCallbacks)
            pendingExit = null
        }
    }

    suspend fun scanNetflixInIsolatedProcess(context: Context, timeoutMs: Long = 48_000L): JSONObject? {
        if (!hasLocalNetflixCookieFile(context)) return null
        val app = context.applicationContext
        val dir = File(app.filesDir, "netflix_activity").apply { mkdirs() }
        val output = File(dir, "scan-${System.currentTimeMillis()}-${System.nanoTime()}.json")
        return try {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                            if (!cont.isActive) return
                            val parsed = runCatching {
                                if (output.isFile) JSONObject(output.readText()) else null
                            }.getOrNull()
                            runCatching { output.delete() }
                            cont.resume(parsed)
                        }
                    }
                    val intent = Intent(app, NetflixScanService::class.java)
                        .putExtra(EXTRA_OUTPUT_PATH, output.absolutePath)
                        .putExtra(EXTRA_RECEIVER, receiver)
                    val started = runCatching { app.startService(intent) != null }.getOrDefault(false)
                    if (!started && cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        } finally {
            runCatching { output.delete() }
        }
    }

    internal const val EXTRA_OUTPUT_PATH = "output_path"
    internal const val EXTRA_RECEIVER = "receiver"
}

/** Rulează scanarea headless Netflix WebView în procesul `:webimport` și scrie rezultatul în fișier. */
class NetflixScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        WebImportProcess.cancelScheduledExit()
        if (intent == null) {
            stopSelf(startId)
            WebImportProcess.scheduleExitIfIdle()
            return START_NOT_STICKY
        }
        val outputPath = intent.getStringExtra(WebImportProcess.EXTRA_OUTPUT_PATH)
        val receiver: ResultReceiver? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(WebImportProcess.EXTRA_RECEIVER, ResultReceiver::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(WebImportProcess.EXTRA_RECEIVER)
        }
        if (outputPath.isNullOrBlank()) {
            receiver?.send(Activity.RESULT_CANCELED, null)
            stopSelf(startId)
            WebImportProcess.scheduleExitIfIdle()
            return START_NOT_STICKY
        }

        WebImportProcess.activeScans.incrementAndGet()
        scope.launch {
            try {
                runCatching { WebViewCleanup.pruneBeforeInit(applicationContext) }
                val payload = if (NetflixRecent.hasSession()) {
                    withTimeoutOrNull(42_000L) { NetflixRecent.scan(applicationContext) }
                        ?: NetflixRecent.result("error", "Timeout WebView Netflix (42s)")
                } else {
                    NetflixRecent.result("not_logged_in", "Conectează-te la Netflix și alege profilul folosit la vizionare.")
                }
                val file = File(outputPath)
                file.parentFile?.mkdirs()
                file.writeText(payload.toString())
                receiver?.send(Activity.RESULT_OK, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching {
                    val file = File(outputPath)
                    file.parentFile?.mkdirs()
                    file.writeText(NetflixRecent.result("error", e.message ?: "Eroare WebView").toString())
                }
                receiver?.send(Activity.RESULT_OK, null)
            } finally {
                WebImportProcess.activeScans.decrementAndGet()
                stopSelf(startId)
                WebImportProcess.scheduleExitIfIdle()
            }
        }
        return START_NOT_STICKY
    }
}
