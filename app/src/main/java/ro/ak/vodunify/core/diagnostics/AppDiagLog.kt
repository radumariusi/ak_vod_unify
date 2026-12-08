package ro.ak.vodunify.core.diagnostics

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Jurnal persistent de diagnostic pentru AK VOD Unify (erori, scrobble-uri, excepții neprinse).
 * Scrie asincron pe un singur fir de fundal, fără a bloca interfața TV.
 */
object AppDiagLog {
    private const val PREFS = "app_diag_log"
    private const val KEY = "lines"
    private const val MAX_LINES = 500
    private const val SAVE_DELAY_MS = 400L

    private val lock = Any()
    private var lines: ArrayDeque<String>? = null
    private val pendingBeforeLoad = ArrayList<String>()
    private var loadQueued = false
    private var appContext: Context? = null
    private val fmt = SimpleDateFormat("dd.MM HH:mm:ss", Locale.ROOT)

    private val ioThread by lazy { HandlerThread("AppDiagLogIO").apply { start() } }
    private val ioHandler by lazy { Handler(ioThread.looper) }
    private val saveTask = Runnable { flushNow() }

    fun init(context: Context) {
        synchronized(lock) {
            if (appContext == null) appContext = context.applicationContext
            if (lines == null && !loadQueued) {
                loadQueued = true
                ioHandler.post { synchronized(lock) { ensureLoaded() } }
            }
        }
    }

    fun installCrashHandler(context: Context) {
        init(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            add("CRASH (${thread.name}): ${throwable.javaClass.simpleName}: ${throwable.message}\n${throwable.stackTraceToString().take(1200)}")
            flushNow()
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun add(message: String) {
        val stamp = synchronized(fmt) { fmt.format(Date()) }
        val formatted = message.lines().filter { it.isNotBlank() }.mapIndexed { i, l ->
            if (i == 0) "$stamp  $l" else "                $l"
        }
        if (formatted.isEmpty()) return
        synchronized(lock) {
            val buf = lines
            if (buf != null) {
                formatted.forEach { buf.addLast(it) }
                while (buf.size > MAX_LINES) buf.removeFirst()
            } else {
                pendingBeforeLoad.addAll(formatted)
                if (pendingBeforeLoad.size > MAX_LINES) {
                    pendingBeforeLoad.subList(0, pendingBeforeLoad.size - MAX_LINES).clear()
                }
                if (appContext != null && !loadQueued) {
                    loadQueued = true
                    ioHandler.post { synchronized(lock) { ensureLoaded() } }
                }
            }
            scheduleSave()
        }
    }

    fun asText(): String = synchronized(lock) { ensureLoaded().joinToString("\n") }

    fun clear() {
        synchronized(lock) {
            pendingBeforeLoad.clear()
            ensureLoaded().clear()
            ioHandler.removeCallbacks(saveTask)
            ioHandler.post { flushNow() }
        }
    }

    private fun ensureLoaded(): ArrayDeque<String> {
        lines?.let { return it }
        val buf = ArrayDeque<String>()
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY, null)?.let { raw ->
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) buf.addLast(arr.getString(i))
            }
        }
        if (pendingBeforeLoad.isNotEmpty()) {
            pendingBeforeLoad.forEach { buf.addLast(it) }
            pendingBeforeLoad.clear()
        }
        while (buf.size > MAX_LINES) buf.removeFirst()
        lines = buf
        return buf
    }

    private fun scheduleSave() {
        if (appContext == null) return
        ioHandler.removeCallbacks(saveTask)
        ioHandler.postDelayed(saveTask, SAVE_DELAY_MS)
    }

    private fun flushNow() {
        val ctx: Context
        val snapshot: List<String>
        synchronized(lock) {
            ctx = appContext ?: return
            snapshot = ensureLoaded().toList()
        }
        val arr = JSONArray()
        snapshot.forEach { arr.put(it) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }
}
