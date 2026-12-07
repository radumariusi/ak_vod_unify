package ro.ak.vodscrobbler

import android.accessibilityservice.AccessibilityService
import android.annotation.TargetApi
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/** Un cuvânt citit de OCR cu poziția lui pe ecran (pur, testabil pe JVM). */
data class OcrWord(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Fallback OCR offline (ML Kit) pentru aplicații randate pe canvas nativ (DebridStream v4: Rust + Skia),
 * care nu expun noduri de accesibilitate și nici MediaSession. Rulează doar pe Android 11+ (API 30).
 */
object ScreenOcr {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val inFlight = AtomicBoolean(false)
    @Volatile private var recognizer: TextRecognizer? = null

    private fun recognizer(): TextRecognizer =
        recognizer ?: synchronized(this) {
            recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also { recognizer = it }
        }

    fun capture(
        service: AccessibilityService,
        onResult: (List<ScreenItem>) -> Unit,
        onError: (Int) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (!inFlight.compareAndSet(false, true)) return
        captureApi30(service, onResult, onError)
    }

    @TargetApi(Build.VERSION_CODES.R)
    private fun captureApi30(
        service: AccessibilityService,
        onResult: (List<ScreenItem>) -> Unit,
        onError: (Int) -> Unit,
    ) {
        runCatching {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val soft = try {
                            val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                                ?: run {
                                    inFlight.set(false)
                                    return
                                }
                            try {
                                hw.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hw.recycle()
                            }
                        } finally {
                            result.hardwareBuffer.close()
                        }
                        if (soft == null) {
                            inFlight.set(false)
                            return
                        }
                        val bitmap = downscale(soft, MAX_WIDTH_PX)
                        if (bitmap !== soft) soft.recycle()
                        val image = InputImage.fromBitmap(bitmap, 0)
                        recognizer().process(image)
                            .addOnSuccessListener(executor) { visionText ->
                                val items = fromVisionText(visionText)
                                main.post { onResult(items) }
                            }
                            .addOnFailureListener(executor) {
                                main.post { onError(-1) }
                            }
                            .addOnCompleteListener(executor) {
                                bitmap.recycle()
                                inFlight.set(false)
                            }
                    }

                    override fun onFailure(errorCode: Int) {
                        inFlight.set(false)
                        main.post { onError(errorCode) }
                    }
                },
            )
        }.onFailure {
            inFlight.set(false)
            main.post { onError(-2) }
        }
    }

    fun close() {
        synchronized(this) {
            runCatching { recognizer?.close() }
            recognizer = null
        }
    }

    private fun downscale(src: Bitmap, maxWidth: Int): Bitmap {
        if (src.width <= maxWidth) return src
        val h = (src.height.toLong() * maxWidth / src.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, maxWidth, h, true)
    }

    private fun fromVisionText(text: Text): List<ScreenItem> {
        val lines = text.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val words = line.elements.mapNotNull { el ->
                    val box = el.boundingBox ?: return@mapNotNull null
                    val t = el.text.trim()
                    if (t.isEmpty()) null else OcrWord(t, box.left, box.top, box.right, box.bottom)
                }
                words.ifEmpty {
                    val box = line.boundingBox
                    val t = line.text.trim()
                    if (box != null && t.isNotEmpty()) listOf(OcrWord(t, box.left, box.top, box.right, box.bottom)) else null
                }
            }
        }
        return extractItems(lines)
    }

    /**
     * Ordonează textele de sus în jos / stânga la dreapta și separă fragmentele aflate la distanță
     * mare pe aceeași linie (ex. „MobLand” în stânga și „12:46 AM” în dreapta sau „43:53” și „02:12”).
     */
    fun extractItems(lines: List<List<OcrWord>>): List<ScreenItem> {
        data class Chunk(val top: Int, val left: Int, val text: String)
        val chunks = mutableListOf<Chunk>()
        for (rawLine in lines) {
            if (rawLine.isEmpty()) continue
            val words = rawLine.sortedBy { it.left }
            val lineHeight = words.maxOf { (it.bottom - it.top).coerceAtLeast(1) }
            val gapThreshold = max((lineHeight * 1.8f).toInt(), MIN_SPLIT_GAP_PX)
            val current = mutableListOf(words.first())
            for (i in 1 until words.size) {
                val prev = words[i - 1]
                val next = words[i]
                if (next.left - prev.right > gapThreshold) {
                    chunks += Chunk(
                        top = current.minOf { it.top },
                        left = current.first().left,
                        text = current.joinToString(" ") { it.text },
                    )
                    current.clear()
                }
                current += next
            }
            if (current.isNotEmpty()) {
                chunks += Chunk(
                    top = current.minOf { it.top },
                    left = current.first().left,
                    text = current.joinToString(" ") { it.text },
                )
            }
        }
        return chunks
            .sortedWith(compareBy<Chunk> { it.top / ROW_BUCKET_PX }.thenBy { it.left })
            .mapNotNull { c -> c.text.trim().takeIf { it.isNotEmpty() }?.let { ScreenItem(it) } }
    }

    private const val MAX_WIDTH_PX = 960
    private const val MIN_SPLIT_GAP_PX = 40
    private const val ROW_BUCKET_PX = 16
}
