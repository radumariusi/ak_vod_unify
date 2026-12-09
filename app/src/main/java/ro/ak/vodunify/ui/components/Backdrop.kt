package ro.ak.vodunify.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import kotlinx.coroutines.delay
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.TitleKind

/**
 * Fundalul panoramic din Acasă (ca în AK VOD Hub): imaginea titlului cu focus acoperă tot ecranul, sub meniu,
 * și se schimbă după un focus stabil, nu la fiecare poster peste care treci.
 */
@Stable
class BackdropState {
    var url: String? by mutableStateOf(null)

    /** Titlul cu focus (poster sau card „Continuă”): îl afișează hero-ul din Acasă. */
    var focused: FocusedTitle? by mutableStateOf(null)

    fun focus(title: FocusedTitle) {
        focused = title
        url = title.backdropUrl
    }
}

/** Ce arată hero-ul pentru cardul cu focus. */
data class FocusedTitle(
    val kind: TitleKind,
    val id: Long,
    val title: String,
    val meta: String,
    val overview: String,
    val backdropUrl: String?,
    val rating: Double? = null,
    /** Sigla de lângă note (aplicația, cinema…), ca pe poster; null = sigla platformei din catalog. */
    val badge: BadgeSpec? = null,
) {
    companion object {
        fun of(item: CatalogItem) = FocusedTitle(
            kind = item.kind,
            id = item.id,
            title = item.title,
            meta = listOfNotNull(item.year?.toString(), item.kind.label).joinToString(" · "),
            overview = item.overview,
            backdropUrl = item.backdropUrl,
            rating = item.rating,
        )
    }
}

val LocalBackdrop = staticCompositionLocalOf<BackdropState?> { null }

internal fun tvBackdropUrl(url: String?): String? = url?.replace("/t/p/w780/", "/t/p/w1280/")

/** Imaginea de fundal cu degradeurile AK VOD: stânga și jos se topesc în culoarea fundalului. */
@Composable
fun TitleBackdrop(url: String?, modifier: Modifier = Modifier, opacity: Float = 0.86f, settleMillis: Long = 240) {
    val isTv = layoutSpec().isTv
    val effectiveSettle = if (isTv && settleMillis > 0) 180L else settleMillis
    var shown by remember { mutableStateOf(url) }
    LaunchedEffect(url, effectiveSettle) {
        if (shown != null && url != shown) delay(effectiveSettle)
        shown = url
    }
    val background = MaterialTheme.colorScheme.background
    val context = LocalContext.current
    val targetW = if (isTv) 1280 else 960
    val targetH = if (isTv) 720 else 540
    Box(modifier.clipToBounds()) {
        if (isTv) {
            var lastLoadedKey by remember { mutableStateOf<coil.memory.MemoryCache.Key?>(null) }
            val currentShown = tvBackdropUrl(shown)
            if (currentShown == null) {
                lastLoadedKey = null
            } else {
                val request = remember(currentShown, targetW, targetH, context) {
                    ImageRequest.Builder(context)
                        .data(currentShown)
                        .size(targetW, targetH)
                        .precision(Precision.INEXACT)
                        .scale(Scale.FILL)
                        .apply { lastLoadedKey?.let { placeholderMemoryCacheKey(it) } }
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                    alpha = 1f,
                    onSuccess = { resultState ->
                        resultState.result.memoryCacheKey?.let { lastLoadedKey = it }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Crossfade(shown, animationSpec = tween(220), label = "backdrop") { image ->
                if (image != null) {
                    val request = remember(image, targetW, targetH, context) {
                        ImageRequest.Builder(context)
                            .data(image)
                            .size(targetW, targetH)
                            .precision(Precision.INEXACT)
                            .build()
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alpha = opacity,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val dimAlpha = if (isTv) (1f - opacity).coerceIn(0f, 1f) else 0f
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val leftWidth = size.width * 0.78f
                val bottomTop = size.height * 0.45f
                val bottomHeight = size.height - bottomTop
                val horizontal = Brush.horizontalGradient(
                    0f to background,
                    0.40f to background.copy(alpha = 0.78f),
                    0.72f to background.copy(alpha = 0.15f),
                    1f to Color.Transparent,
                    startX = 0f,
                    endX = leftWidth,
                )
                val vertical = Brush.verticalGradient(
                    0f to Color.Transparent,
                    1f to background,
                    startY = bottomTop,
                    endY = size.height,
                )
                val dimOverlay = if (dimAlpha > 0f) background.copy(alpha = dimAlpha) else null
                onDrawBehind {
                    if (dimOverlay != null) drawRect(dimOverlay)
                    drawRect(horizontal, topLeft = Offset.Zero, size = Size(leftWidth, size.height))
                    drawRect(vertical, topLeft = Offset(0f, bottomTop), size = Size(size.width, bottomHeight))
                }
            },
        )
    }
}
