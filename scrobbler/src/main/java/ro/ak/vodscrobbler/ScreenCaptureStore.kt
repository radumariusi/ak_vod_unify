package ro.ak.vodscrobbler

import android.accessibilityservice.AccessibilityService
import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Metadatele unui cadru mic JPEG capturat pentru OCR în AK VOD Unify. */
internal data class CaptureFrameMeta(
    val id: String,
    val sessionId: String,
    val pkg: String,
    val app: String,
    val at: Long,
    val elapsedMs: Long,
    val lastSeenAt: Long,
    val ended: Boolean,
)

/**
 * Stochează cadre mici JPEG (~15–25 KB) pentru aplicațiile video native fără noduri de accesibilitate
 * (ex. DebridStream v4 / Rust+Skia). Zero biblioteci externe: doar SDK Android, RAM minim,
 * și un buffer mărginit pe disc pe care AK VOD Unify îl preia și îl șterge când intră în prim-plan.
 */
internal class ScreenCaptureStore private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.cacheDir, DIR_NAME)
    private val indexFile = File(dir, INDEX_FILE)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ScreenCaptureStore").apply { isDaemon = true }
    }
    private val lock = Any()
    private val inFlight = AtomicBoolean(false)

    private var loaded = false
    private val frames = mutableListOf<CaptureFrameMeta>()
    private var activePkg: String? = null
    private var activeSessionId: String? = null
    private var lastSavedLuma: ByteArray? = null
    private var lastSavedPkg: String? = null
    private var lastHeartbeatSaveAt = 0L
    private var seq = 0

    fun pendingCount(): Int = synchronized(lock) {
        ensureLoaded()
        pruneExpiredLocked(System.currentTimeMillis())
        frames.size
    }

    fun listMetaJson(): String = synchronized(lock) {
        ensureLoaded()
        pruneExpiredLocked(System.currentTimeMillis())
        val arr = JSONArray()
        frames.forEach { arr.put(toJson(it)) }
        arr.toString()
    }

    fun readFrameBase64(id: String): String? {
        if (!SAFE_ID.matches(id)) return null
        val file = File(dir, "$id.jpg")
        if (!file.isFile) return null
        return runCatching {
            Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        }.getOrNull()
    }

    fun ackIds(ids: Set<String>): Int {
        if (ids.isEmpty()) return 0
        return synchronized(lock) {
            ensureLoaded()
            var removed = 0
            val it = frames.iterator()
            while (it.hasNext()) {
                val f = it.next()
                if (f.id in ids) {
                    it.remove()
                    File(dir, "${f.id}.jpg").delete()
                    removed++
                }
            }
            if (removed > 0) saveIndexLocked()
            removed
        }
    }

    /**
     * Actualizează starea sesiunii curente după aplicația din față. Când utilizatorul iese din
     * aplicația monitorizată (ex. DebridStream -> Google TV / Unify), marcăm ultimul cadru al
     * sesiunii cu [CaptureFrameMeta.ended] = true și momentul exact al ieșirii.
     */
    fun onForegroundChanged(frontPkg: String?) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            ensureLoaded()
            val cur = activePkg ?: return
            val sid = activeSessionId ?: return
            if (frontPkg == cur) {
                if (updateSessionTailLocked(sid, now, ended = false) && now - lastHeartbeatSaveAt >= HEARTBEAT_SAVE_MS) {
                    lastHeartbeatSaveAt = now
                    saveIndexLocked()
                }
            } else {
                val changed = updateSessionTailLocked(sid, now, ended = true)
                activePkg = null
                activeSessionId = null
                lastSavedLuma = null
                lastSavedPkg = null
                if (changed) saveIndexLocked()
            }
        }
    }

    /**
     * Face o captură de ecran pe Android 11+ (API 30+), o micșorează la max 854 px lățime,
     * sare peste cadre negre sau identice și salvează JPEG-ul mic în cache.
     */
    fun capture(service: AccessibilityService, pkg: String, appLabel: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!inFlight.compareAndSet(false, true)) return
        takeScreenshotR(service, pkg, appLabel)
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun takeScreenshotR(service: AccessibilityService, pkg: String, appLabel: String) {
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        var soft: Bitmap? = null
                        var scaled: Bitmap? = null
                        try {
                            val hb = screenshot.hardwareBuffer
                            soft = try {
                                val hw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                                try {
                                    hw?.copy(Bitmap.Config.ARGB_8888, false)
                                } finally {
                                    hw?.recycle()
                                }
                            } finally {
                                hb.close()
                            }
                            val src = soft ?: return
                            scaled = downscale(src, MAX_WIDTH)
                            val target = scaled ?: src
                            saveFrameIfUseful(target, pkg, appLabel)
                        } catch (t: Throwable) {
                            DiagLog.add("OCR captură $appLabel: eroare procesare (${t.javaClass.simpleName}: ${t.message})")
                        } finally {
                            if (scaled != null && scaled !== soft && !scaled.isRecycled) scaled.recycle()
                            if (soft != null && !soft.isRecycled) soft.recycle()
                            inFlight.set(false)
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        DiagLog.add("OCR captură $appLabel: eșuată (cod=$errorCode)")
                        inFlight.set(false)
                    }
                },
            )
        } catch (t: Throwable) {
            DiagLog.add("OCR captură $appLabel: apel eșuat (${t.javaClass.simpleName}: ${t.message})")
            inFlight.set(false)
        }
    }

    private fun saveFrameIfUseful(bitmap: Bitmap, pkg: String, appLabel: String) {
        val now = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val luma = computeLumaThumb(bitmap)
        if (isBlankLuma(luma)) return

        val meta: CaptureFrameMeta
        val totalAfter: Int
        val fileBytes: Int
        synchronized(lock) {
            ensureLoaded()
            pruneExpiredLocked(now)
            if (activePkg != pkg || activeSessionId == null) {
                activeSessionId?.let { oldSid -> updateSessionTailLocked(oldSid, now, ended = true) }
                activePkg = pkg
                activeSessionId = "s_${now}_${++seq}"
                lastSavedLuma = null
                lastSavedPkg = null
            }
            val sid = activeSessionId!!
            val prev = if (lastSavedPkg == pkg) lastSavedLuma else null
            if (prev != null && meanAbsDiff(prev, luma) < MIN_FRAME_DIFF) {
                if (updateSessionTailLocked(sid, now, ended = false) && now - lastHeartbeatSaveAt >= HEARTBEAT_SAVE_MS) {
                    lastHeartbeatSaveAt = now
                    saveIndexLocked()
                }
                return
            }

            if (!dir.exists()) dir.mkdirs()
            val id = "f_${now}_${++seq}"
            val outFile = File(dir, "$id.jpg")
            val ok = runCatching {
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
                }
            }.getOrDefault(false)
            if (!ok || !outFile.isFile) {
                outFile.delete()
                return
            }
            fileBytes = outFile.length().toInt()
            meta = CaptureFrameMeta(
                id = id,
                sessionId = sid,
                pkg = pkg,
                app = appLabel,
                at = now,
                elapsedMs = elapsed,
                lastSeenAt = now,
                ended = false,
            )
            frames.add(meta)
            lastSavedLuma = luma
            lastSavedPkg = pkg
            lastHeartbeatSaveAt = now

            if (frames.size > MAX_FRAMES) {
                val kept = pruneFrames(frames, MAX_FRAMES, PROTECT_HEAD, PROTECT_TAIL)
                val keptIds = kept.mapTo(HashSet(kept.size)) { it.id }
                frames.filter { it.id !in keptIds }.forEach { dropped ->
                    File(dir, "${dropped.id}.jpg").delete()
                }
                frames.clear()
                frames.addAll(kept)
            }
            totalAfter = frames.size
            saveIndexLocked()
        }
        if (totalAfter == 1 || totalAfter % 10 == 0) {
            DiagLog.add("OCR captură $appLabel: cadru salvat (${max(1, fileBytes / 1024)} KB, în coadă=$totalAfter)")
        }
    }

    private fun updateSessionTailLocked(sessionId: String, now: Long, ended: Boolean): Boolean {
        val idx = frames.indexOfLast { it.sessionId == sessionId }
        if (idx < 0) return false
        val cur = frames[idx]
        val nextLastSeen = max(cur.lastSeenAt, now)
        val nextEnded = cur.ended || ended
        if (nextLastSeen == cur.lastSeenAt && nextEnded == cur.ended) return false
        frames[idx] = cur.copy(lastSeenAt = nextLastSeen, ended = nextEnded)
        return true
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!indexFile.isFile) return
        runCatching {
            val arr = JSONArray(indexFile.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (!SAFE_ID.matches(id) || !File(dir, "$id.jpg").isFile) continue
                frames.add(
                    CaptureFrameMeta(
                        id = id,
                        sessionId = o.optString("session_id").ifBlank { id },
                        pkg = o.optString("pkg"),
                        app = o.optString("app").ifBlank { o.optString("pkg") },
                        at = o.optLong("at"),
                        elapsedMs = o.optLong("elapsed_ms"),
                        lastSeenAt = o.optLong("last_seen_at", o.optLong("at")),
                        ended = o.optBoolean("ended", false),
                    ),
                )
            }
        }
        // Curăță eventuale JPG-uri orfane rămase după un crash.
        val validFiles = frames.mapTo(HashSet()) { "${it.id}.jpg" }
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".jpg") && f.name !in validFiles) f.delete()
        }
    }

    private fun pruneExpiredLocked(now: Long) {
        val cutoff = now - MAX_AGE_MS
        var changed = false
        val it = frames.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.lastSeenAt < cutoff) {
                it.remove()
                File(dir, "${f.id}.jpg").delete()
                changed = true
            }
        }
        if (changed) saveIndexLocked()
    }

    private fun saveIndexLocked() {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val arr = JSONArray()
            frames.forEach { arr.put(toJson(it)) }
            val tmp = File(dir, "$INDEX_FILE.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(indexFile)) {
                indexFile.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    private fun toJson(m: CaptureFrameMeta): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("session_id", m.sessionId)
        put("pkg", m.pkg)
        put("app", m.app)
        put("at", m.at)
        put("elapsed_ms", m.elapsedMs)
        put("last_seen_at", m.lastSeenAt)
        put("ended", m.ended)
    }

    private fun downscale(src: Bitmap, maxWidth: Int): Bitmap? {
        if (src.width <= maxWidth || src.width <= 0 || src.height <= 0) return null
        val ratio = maxWidth.toFloat() / src.width.toFloat()
        val dstH = max(1, (src.height * ratio).roundToInt())
        return Bitmap.createScaledBitmap(src, maxWidth, dstH, true)
    }

    private fun computeLumaThumb(bitmap: Bitmap): ByteArray {
        val out = ByteArray(THUMB_W * THUMB_H)
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return out
        var idx = 0
        for (ty in 0 until THUMB_H) {
            val y = ((ty + 0.5f) * h / THUMB_H).toInt().coerceIn(0, h - 1)
            for (tx in 0 until THUMB_W) {
                val x = ((tx + 0.5f) * w / THUMB_W).toInt().coerceIn(0, w - 1)
                val px = bitmap.getPixel(x, y)
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val yVal = ((r * 30 + g * 59 + b * 11) / 100).coerceIn(0, 255)
                out[idx++] = yVal.toByte()
            }
        }
        return out
    }

    companion object {
        private const val DIR_NAME = "ocr_frames"
        private const val INDEX_FILE = "index.json"
        private const val MAX_WIDTH = 854
        private const val JPEG_QUALITY = 72
        private const val MAX_FRAMES = 48
        private const val PROTECT_HEAD = 6
        private const val PROTECT_TAIL = 12
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
        private const val HEARTBEAT_SAVE_MS = 15_000L
        private const val THUMB_W = 16
        private const val THUMB_H = 9
        private const val MIN_FRAME_DIFF = 4
        private val SAFE_ID = Regex("^[a-zA-Z0-9_-]{3,64}$")

        @Volatile
        private var instance: ScreenCaptureStore? = null

        fun get(context: Context): ScreenCaptureStore =
            instance ?: synchronized(this) {
                instance ?: ScreenCaptureStore(context).also { instance = it }
            }

        /** True dacă tot cadrul e practic negru (ecran de tranziție / încărcare). */
        internal fun isBlankLuma(luma: ByteArray): Boolean {
            if (luma.isEmpty()) return true
            var sum = 0
            var peak = 0
            for (b in luma) {
                val v = b.toInt() and 0xFF
                sum += v
                if (v > peak) peak = v
            }
            val mean = sum / luma.size
            return mean < 6 && peak < 20
        }

        /** Diferența medie absolută (0..255) între două miniaturi 16×9. */
        internal fun meanAbsDiff(a: ByteArray, b: ByteArray): Int {
            val n = minOf(a.size, b.size)
            if (n == 0) return 255
            var sum = 0
            for (i in 0 until n) {
                sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            }
            return sum / n
        }

        /**
         * Menține cel mult [maxFrames] cadre fără să piardă niciodată începutul (OSD de pornire)
         * sau finalul (OSD de pauză / ieșire): protejează primele [protectHead] și ultimele
         * [protectTail] cadre și subțiază uniform zona de mijloc eliminând cadrul cu cel mai mic
         * decalaj de timp față de vecinii lui.
         */
        internal fun pruneFrames(
            frames: List<CaptureFrameMeta>,
            maxFrames: Int = MAX_FRAMES,
            protectHead: Int = PROTECT_HEAD,
            protectTail: Int = PROTECT_TAIL,
        ): List<CaptureFrameMeta> {
            if (frames.size <= maxFrames) return frames
            val list = frames.toMutableList()
            while (list.size > maxFrames) {
                val start = protectHead.coerceAtMost(list.size)
                val endExclusive = (list.size - protectTail).coerceAtLeast(start)
                if (endExclusive <= start) {
                    list.removeAt(0)
                    continue
                }
                var bestIdx = start
                var bestGap = Long.MAX_VALUE
                for (i in start until endExclusive) {
                    val prevAt = if (i > 0) list[i - 1].at else list[i].at
                    val nextAt = if (i + 1 < list.size) list[i + 1].at else list[i].at
                    val gap = (nextAt - prevAt).coerceAtLeast(0L)
                    if (gap < bestGap) {
                        bestGap = gap
                        bestIdx = i
                    }
                }
                list.removeAt(bestIdx)
            }
            return list
        }
    }
}
