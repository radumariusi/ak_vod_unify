package ro.ak.vodunify.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.painter.Painter
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import coil.transform.Transformation
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.playback.AppRole
import ro.ak.vodunify.core.playback.TargetApp
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.mediaKey
import ro.ak.vodunify.core.playback.PosterActivity
import ro.ak.vodunify.core.playback.PosterBadge
import ro.ak.vodunify.core.playback.PosterBadgeRequest
import ro.ak.vodunify.core.playback.ServiceBadge
import ro.ak.vodunify.core.playback.PosterStage

/*
 * Etichetele de pe postere (nota TMDb, sigla platformei, cinema, „S02E05 · 25 nov”) au aceeași formă:
 * aceeași înălțime, același fundal negru transparent și aceleași colțuri.
 */

/** Înălțimea tuturor etichetelor de pe poster (16 dp uniform pe TV și telefon, claritate supersampled la 64×64 px). */
val BadgeHeight = 16.dp
val ServiceBadgeHeightTv = 16.dp
val BadgeShape = RoundedCornerShape(3.dp)
val BadgeBackground = Color(0xCC000000)

private const val BADGE_BITMAP_PX = 64
private const val BADGE_CORNER_PX = 12f
private const val BADGE_RIM_ARGB = 0x38FFFFFF
private const val ADAPTIVE_INSET_FRACTION = 0.14f

private val BadgeLabelStyle = TextStyle(
    fontSize = 10.sp,
    lineHeight = 11.sp,
    fontWeight = FontWeight.SemiBold,
    color = Color.White,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
)

internal data class BadgeCropRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

internal fun adaptiveCropBounds(width: Int, height: Int, insetFraction: Float): BadgeCropRect {
    if (width <= 2 || height <= 2 || insetFraction <= 0f) {
        return BadgeCropRect(0, 0, width.coerceAtLeast(1), height.coerceAtLeast(1))
    }
    val dx = (width * insetFraction).roundToInt().coerceIn(0, (width - 1) / 2)
    val dy = (height * insetFraction).roundToInt().coerceIn(0, (height - 1) / 2)
    return BadgeCropRect(dx, dy, (width - dx).coerceAtLeast(dx + 1), (height - dy).coerceAtLeast(dy + 1))
}

internal fun hasOpaqueCorners(
    alphaTopLeft: Int,
    alphaTopRight: Int,
    alphaBottomLeft: Int,
    alphaBottomRight: Int,
): Boolean = alphaTopLeft >= 200 && alphaTopRight >= 200 && alphaBottomLeft >= 200 && alphaBottomRight >= 200

enum class BadgeShapeKind {
    STANDARD,
    DIAMOND,
    CIRCLE,
}

internal fun badgeShapeForPackage(packageName: String?, appLabel: String? = null): BadgeShapeKind {
    val combined = "${packageName.orEmpty()} ${appLabel.orEmpty()}".lowercase()
    return when {
        "stremio" in combined -> BadgeShapeKind.DIAMOND
        "wuplay" in combined -> BadgeShapeKind.CIRCLE
        else -> BadgeShapeKind.STANDARD
    }
}

internal fun bakeBadgeBitmap(
    source: Bitmap,
    outSizePx: Int = BADGE_BITMAP_PX,
    cornerRadiusPx: Float = BADGE_CORNER_PX,
    cropInsetFraction: Float = 0f,
    rimColorArgb: Int = BADGE_RIM_ARGB,
    packageName: String? = null,
    appLabel: String? = null,
    nativeShape: BadgeShapeKind = badgeShapeForPackage(packageName, appLabel),
): Bitmap {
    val out = Bitmap.createBitmap(outSizePx, outSizePx, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(out)
    val crop = if (cropInsetFraction > 0f) {
        adaptiveCropBounds(source.width, source.height, cropInsetFraction)
    } else {
        BadgeCropRect(0, 0, source.width.coerceAtLeast(1), source.height.coerceAtLeast(1))
    }
    val insetX = (crop.width * 0.08f).toInt().coerceAtMost((crop.width - 1).coerceAtLeast(0) / 2)
    val insetY = (crop.height * 0.08f).toInt().coerceAtMost((crop.height - 1).coerceAtLeast(0) / 2)
    val maxX = (source.width - 1).coerceAtLeast(0)
    val maxY = (source.height - 1).coerceAtLeast(0)
    val lx = (crop.left + insetX).coerceIn(0, maxX)
    val rx = (crop.right - 1 - insetX).coerceIn(0, maxX)
    val tyPx = (crop.top + insetY).coerceIn(0, maxY)
    val byPx = (crop.bottom - 1 - insetY).coerceIn(0, maxY)
    val opaqueSquare = hasOpaqueCorners(
        android.graphics.Color.alpha(source.getPixel(lx, tyPx)),
        android.graphics.Color.alpha(source.getPixel(rx, tyPx)),
        android.graphics.Color.alpha(source.getPixel(lx, byPx)),
        android.graphics.Color.alpha(source.getPixel(rx, byPx)),
    )
    val sizeF = outSizePx.toFloat()
    when (nativeShape) {
        BadgeShapeKind.DIAMOND -> {
            // Decupaj nativ Stremio (romb), fără chenar pătrat sau margine
            val scale = if (opaqueSquare) {
                maxOf(sizeF / crop.width, sizeF / crop.height)
            } else {
                minOf(sizeF / source.width.coerceAtLeast(1), sizeF / source.height.coerceAtLeast(1))
            }
            val tx = if (opaqueSquare) {
                (outSizePx - crop.width * scale) * 0.5f - crop.left * scale
            } else {
                (sizeF - source.width * scale) * 0.5f
            }
            val ty = if (opaqueSquare) {
                (outSizePx - crop.height * scale) * 0.5f - crop.top * scale
            } else {
                (sizeF - source.height * scale) * 0.5f
            }
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate(tx, ty)
            })
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            val diamondPath = android.graphics.Path().apply {
                moveTo(sizeF * 0.5f, 0f)
                lineTo(sizeF, sizeF * 0.5f)
                lineTo(sizeF * 0.5f, sizeF)
                lineTo(0f, sizeF * 0.5f)
                close()
            }
            canvas.drawPath(diamondPath, fillPaint)
        }
        BadgeShapeKind.CIRCLE -> {
            // Decupaj nativ Wuplay (cerc), fără chenar pătrat sau margine
            val scale = if (opaqueSquare) {
                maxOf(sizeF / crop.width, sizeF / crop.height)
            } else {
                minOf(sizeF / source.width.coerceAtLeast(1), sizeF / source.height.coerceAtLeast(1))
            }
            val tx = if (opaqueSquare) {
                (outSizePx - crop.width * scale) * 0.5f - crop.left * scale
            } else {
                (sizeF - source.width * scale) * 0.5f
            }
            val ty = if (opaqueSquare) {
                (outSizePx - crop.height * scale) * 0.5f - crop.top * scale
            } else {
                (sizeF - source.height * scale) * 0.5f
            }
            val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate(tx, ty)
            })
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            canvas.drawCircle(sizeF * 0.5f, sizeF * 0.5f, sizeF * 0.5f, fillPaint)
        }
        BadgeShapeKind.STANDARD -> {
            if (opaqueSquare) {
                val scale = maxOf(sizeF / crop.width, sizeF / crop.height)
                val tx = (outSizePx - crop.width * scale) * 0.5f - crop.left * scale
                val ty = (outSizePx - crop.height * scale) * 0.5f - crop.top * scale
                val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val matrix = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(tx, ty)
                }
                shader.setLocalMatrix(matrix)
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    this.shader = shader
                }
                canvas.drawRoundRect(RectF(0f, 0f, sizeF, sizeF), cornerRadiusPx, cornerRadiusPx, fillPaint)
                val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                    color = rimColorArgb
                }
                val rimRadius = (cornerRadiusPx - 1f).coerceAtLeast(0f)
                canvas.drawRoundRect(RectF(1f, 1f, sizeF - 1f, sizeF - 1f), rimRadius, rimRadius, rimPaint)
            } else {
                // Siglele cu formă proprie (romb, cerc etc.) se desenează direct, fără chenar pătrat sau margine.
                val scale = minOf(sizeF / source.width.coerceAtLeast(1), sizeF / source.height.coerceAtLeast(1))
                val dstW = source.width * scale
                val dstH = source.height * scale
                val left = (sizeF - dstW) * 0.5f
                val top = (sizeF - dstH) * 0.5f
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(source, null, RectF(left, top, left + dstW, top + dstH), paint)
            }
        }
    }
    return out
}

private object BadgeIconTransformation : Transformation {
    override val cacheKey: String = "badge_icon_64"
    override suspend fun transform(input: Bitmap, size: coil.size.Size): Bitmap = bakeBadgeBitmap(input)
}

@Composable
private fun serviceIconSize(): Dp = if (layoutSpec().isTv) ServiceBadgeHeightTv else BadgeHeight

/** Etichetă mică pe poster, în același stil cu nota TMDb (ex. „S02E05 · 21:00”). */
@Composable
fun PosterLabel(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(BadgeHeight)
            .background(BadgeBackground, BadgeShape)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = BadgeLabelStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** O informație despre un titlu, cu ce se știe deja ([peek], fără așteptare) și aflarea ei ([load], în fundal). */
@Stable
class TitleLookup<T : Any>(
    val peek: (TitleKind, Long) -> T?,
    val load: suspend (TitleKind, Long) -> T?,
)

/** La fel, după o cheie (pachetul aplicației, id-ul serviciului). */
@Stable
class KeyLookup(
    val peek: (String) -> String?,
    val load: suspend (String) -> String?,
)

/**
 * Cum află un poster sigla pătrată a unui serviciu de streaming (Netflix „N”…): după pachetul aplicației sau
 * după id-ul serviciului ([ro.ak.vodunify.core.playback.StreamingService.id]). Dat de AppNavigation.
 */
@Stable
class ServiceLogoLookup(val byPackage: KeyLookup, val byService: KeyLookup)

val LocalServiceLogos = staticCompositionLocalOf<ServiceLogoLookup?> { null }

/** Cât timp lista chiar se derulează rapid, amânăm interogările neîncărcate; chiar și în repaus cedăm scurt la scroll rapid cu D-pad. */
private suspend fun awaitScrollIdle(scrollActive: () -> Boolean) {
    if (scrollActive()) {
        snapshotFlow { scrollActive() }.filter { !it }.first()
        delay(180)
    } else {
        delay(120)
    }
}

/**
 * Ce se știe deja (din [KeyLookup.peek]) se arată din primul cadru; altfel se află în fundal. [ready] devine
 * true după răspuns (cu sau fără siglă).
 */
@Composable
private fun rememberKeyLookup(lookup: KeyLookup?, key: String?): Pair<String?, Boolean> {
    val initial = remember(lookup, key) { if (lookup == null || key == null) null else lookup.peek(key) }
    var url by remember(lookup, key) { mutableStateOf(initial) }
    var ready by remember(lookup, key) { mutableStateOf(lookup == null || key == null || initial != null) }
    val scrollActive = LocalScrollActive.current
    if (!ready && lookup != null && key != null) {
        LaunchedEffect(lookup, key) {
            awaitScrollIdle(scrollActive)
            url = runCatching { lookup.load(key) }.getOrNull()
            ready = true
        }
    }
    return url to ready
}

internal fun clearAppIconCache() {
    AppIcons.clear()
}

internal fun iconPackageCandidates(packageName: String): List<String> =
    TargetApp.byPackage(packageName)?.packages
        ?.let { siblings -> listOf(packageName) + siblings.filter { it != packageName } }
        ?: listOf(packageName)

/**
 * Iconițele aplicațiilor, citite din sistem în fundal la dimensiune potrivită (64 px) și partajate între postere.
 */
private object AppIcons {
    data class InstalledIcon(val bitmap: ImageBitmap?, val label: String?)

    private val cache = LruCache<String, InstalledIcon>(32)
    private val lock = Mutex()

    fun peek(packageName: String): InstalledIcon? = cache.get(packageName)

    fun clear() {
        cache.evictAll()
    }

    suspend fun load(context: Context, packageName: String): InstalledIcon = lock.withLock {
        peek(packageName) ?: withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val app = iconPackageCandidates(packageName)
                .firstNotNullOfOrNull { pkg -> runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() }
            val drawable = app?.let { info ->
                val defaultDrawable = runCatching { pm.getApplicationIcon(info) }.getOrNull()
                if (defaultDrawable == null || (defaultDrawable.intrinsicWidth in 1 until 64 && info.icon != 0)) {
                    runCatching {
                        pm.getResourcesForApplication(info)
                            .getDrawableForDensity(info.icon, android.util.DisplayMetrics.DENSITY_XHIGH, null)
                    }.getOrNull() ?: defaultDrawable
                } else {
                    defaultDrawable
                }
            }
            val label = app?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            val bitmap = drawable?.let { d ->
                runCatching {
                    val isAdaptive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && d is AdaptiveIconDrawable
                    val renderPx = if (isAdaptive) 96 else BADGE_BITMAP_PX
                    val raw = d.toBitmap(renderPx, renderPx, Bitmap.Config.ARGB_8888)
                    val baked = bakeBadgeBitmap(
                        source = raw,
                        cropInsetFraction = if (isAdaptive) ADAPTIVE_INSET_FRACTION else 0f,
                        packageName = packageName,
                        appLabel = label,
                    )
                    if (baked !== raw) raw.recycle()
                    baked.asImageBitmap()
                }.getOrNull()
            }
            InstalledIcon(bitmap, label).also { cache.put(packageName, it) }
        }
    }
}

/** O siglă pătrată (imagine), cât o etichetă, cu aceleași colțuri, fără chenar. */
@Composable
private fun SquareLogo(
    url: String,
    fallback: Painter?,
    modifier: Modifier = Modifier,
    size: Dp = serviceIconSize(),
    onLoadError: () -> Unit = {},
) {
    val context = LocalContext.current
    val model = remember(url, context) {
        ImageRequest.Builder(context)
            .data(url)
            .size(BADGE_BITMAP_PX, BADGE_BITMAP_PX)
            .precision(Precision.EXACT)
            .scale(Scale.FILL)
            .allowRgb565(false)
            .allowHardware(false)
            .transformations(BadgeIconTransformation)
            .build()
    }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        filterQuality = FilterQuality.Medium,
        placeholder = fallback,
        error = fallback,
        onError = { onLoadError() },
        modifier = modifier.size(size),
    )
}

/** Inițiala unui nume într-un pătrat (când nu există nicio siglă), niciodată numele întreg. */
@Composable
private fun LetterLogo(name: String, modifier: Modifier = Modifier, size: Dp = serviceIconSize()) {
    Box(
        modifier.size(size).background(BadgeBackground, BadgeShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).uppercase(),
            fontSize = if (size > BadgeHeight) 12.sp else 10.sp,
            lineHeight = if (size > BadgeHeight) 13.sp else 11.sp,
            fontWeight = FontWeight.Black,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/**
 * Sigla pătrată a unei aplicații: pentru serviciile de streaming varianta pătrată a siglei (Netflix „N”, din
 * TMDb / JustWatch), pentru playere (Stremio, Nuvio…) iconița pătrată din sistem. Niciodată numele întreg
 * sau bannerul lat al aplicației.
 */
@Composable
fun AppIconBadge(
    packageName: String,
    modifier: Modifier = Modifier,
    fallbackLabel: String? = null,
    preferInstalledIcon: Boolean = false,
) {
    val context = LocalContext.current
    val scrollActive = LocalScrollActive.current
    val iconSize = serviceIconSize()
    var installed by remember(packageName) { mutableStateOf(AppIcons.peek(packageName)) }
    if (installed == null) LaunchedEffect(packageName) {
        awaitScrollIdle(scrollActive)
        installed = AppIcons.load(context, packageName)
    }
    val icon = installed?.bitmap
    val isService = remember(packageName) { TargetApp.byPackage(packageName)?.role == AppRole.OFFICIAL }
    val lookupOnline = isService && (!preferInstalledIcon || installed != null && icon == null)
    val (logoUrl, _) = rememberKeyLookup(LocalServiceLogos.current?.byPackage, packageName.takeIf { lookupOnline })
    var logoFailed by remember(logoUrl, packageName) { mutableStateOf(false) }
    val iconPainter = remember(icon) { icon?.let { BitmapPainter(it) } }
    val name = fallbackLabel ?: installed?.label
    when {
        logoUrl != null && !logoFailed -> SquareLogo(logoUrl, iconPainter, modifier, size = iconSize) { logoFailed = true }
        icon != null -> Image(
            icon,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            filterQuality = FilterQuality.Medium,
            modifier = modifier.size(iconSize),
        )
        !name.isNullOrBlank() -> LetterLogo(name, modifier, size = iconSize)
        else -> Box(modifier.size(iconSize))
    }
}

/**
 * Sigla pătrată a unui serviciu de streaming pe care nu-l ai instalat (ex. „apare pe Netflix”), după id-ul
 * serviciului; fără siglă, inițiala numelui.
 */
@Composable
fun ServiceLogoBadge(serviceId: String?, name: String, modifier: Modifier = Modifier) {
    val iconSize = serviceIconSize()
    val (logoUrl, ready) = rememberKeyLookup(LocalServiceLogos.current?.byService, serviceId)
    var logoFailed by remember(logoUrl, serviceId) { mutableStateOf(false) }
    when {
        logoUrl != null && !logoFailed -> SquareLogo(logoUrl, null, modifier, size = iconSize) { logoFailed = true }
        !ready -> Box(modifier.size(iconSize))
        else -> LetterLogo(name, modifier, size = iconSize)
    }
}

@Stable
class PosterBadgeLookup(
    val peek: (PosterBadgeRequest) -> List<PosterBadge>?,
    val load: suspend (PosterBadgeRequest) -> List<PosterBadge>,
)

private val EmptyPosterActivityState: State<Map<String, PosterActivity>> = mutableStateOf(emptyMap())
val LocalPosterBadge = compositionLocalOf<PosterBadgeLookup?> { null }
val LocalPosterActivity = staticCompositionLocalOf<State<Map<String, PosterActivity>>> { EmptyPosterActivityState }
val LocalPosterEpisodeTotal = staticCompositionLocalOf<TitleLookup<Int>?> { null }

/** O informație despre titlu: ce se știe deja din primul cadru, restul în fundal. */
@Composable
private fun <T : Any> rememberTitleLookup(lookup: TitleLookup<T>?, kind: TitleKind, id: Long?, refresh: Boolean = false): T? {
    val initial = remember(lookup, kind, id) { if (lookup == null || id == null) null else lookup.peek(kind, id) }
    var value by remember(lookup, kind, id) { mutableStateOf(initial) }
    val scrollActive = LocalScrollActive.current
    if ((initial == null || refresh) && lookup != null && id != null) {
        LaunchedEffect(lookup, kind, id) {
            awaitScrollIdle(scrollActive)
            lookup.load(kind, id)?.let { value = it }
        }
    }
    return value
}

/** Bifă pentru titluri văzute, ceas pentru filme și seriale începute. */
@Composable
fun PosterViewingStatus(
    kind: TitleKind,
    id: Long?,
    modifier: Modifier = Modifier,
    stage: PosterStage? = null,
    episodeCount: Int? = null,
) {
    val activityState = LocalPosterActivity.current
    val activity by remember(kind, id, stage, activityState) {
        derivedStateOf {
            if (stage == null && id != null) activityState.value[mediaKey(kind, id)] else null
        }
    }
    val currentActivity = activity
    val total = if (kind == TitleKind.TV && currentActivity?.watchedEpisodes != null && !currentActivity.hasActiveResume) {
        rememberTitleLookup(LocalPosterEpisodeTotal.current, kind, id, refresh = true) ?: episodeCount
    } else null
    val resolved = PosterBadgeRequest(kind, id, stage, currentActivity).resolvedStage(total)
    when {
        resolved == PosterStage.WATCHED -> ViewingStatusBadge(watched = true, modifier)
        resolved == PosterStage.IN_PROGRESS -> ViewingStatusBadge(watched = false, modifier)
    }
}

/** Desenat ca simbol, independent de fontul instalat pe televizor. */
@Composable
fun ViewingStatusBadge(watched: Boolean, modifier: Modifier = Modifier, size: Dp = BadgeHeight) {
    val ink = if (watched) Color(0xFF9CF5CE) else Color(0xFFFFCF76)
    val background = if (watched) Color(0xF210362E) else Color(0xF2332713)
    val stroke = (size / 16.dp).coerceIn(0.65f, 1.5f)
    Box(
        modifier
            .size(size)
            .background(background, BadgeShape)
            .clearAndSetSemantics { contentDescription = if (watched) "Văzut" else "Văzut parțial" }
            .drawWithCache {
                if (watched) {
                    val strokePx = (1.8f * stroke).dp.toPx()
                    val start = Offset(this.size.width * .24f, this.size.height * .51f)
                    val bend = Offset(this.size.width * .43f, this.size.height * .69f)
                    val end = Offset(this.size.width * .77f, this.size.height * .32f)
                    onDrawBehind {
                        drawLine(ink, start, bend, strokePx, StrokeCap.Round)
                        drawLine(ink, bend, end, strokePx, StrokeCap.Round)
                    }
                } else {
                    val ringStyle = Stroke((1.4f * stroke).dp.toPx())
                    val handStrokePx = (1.3f * stroke).dp.toPx()
                    val radius = this.size.minDimension * .32f
                    val boxCenter = Offset(this.size.width / 2f, this.size.height / 2f)
                    val top = boxCenter - Offset(0f, this.size.height * .18f)
                    val end = boxCenter + Offset(this.size.width * .12f, this.size.height * .07f)
                    onDrawBehind {
                        drawCircle(ink, radius = radius, center = boxCenter, style = ringStyle)
                        drawLine(ink, top, boxCenter, handStrokePx, StrokeCap.Round)
                        drawLine(ink, boxCenter, end, handStrokePx, StrokeCap.Round)
                    }
                }
            },
    )
}

/** Iconițele și eticheta stau pe un singur rând curat în colțul posterului. */
@Composable
fun PlatformBadge(
    kind: TitleKind,
    id: Long?,
    modifier: Modifier = Modifier,
    stage: PosterStage? = null,
    label: String? = null,
    confirmedService: ServiceBadge? = null,
) {
    val lookup = LocalPosterBadge.current
    val activityState = LocalPosterActivity.current
    val scrollActive = LocalScrollActive.current
    val activity by remember(kind, id, activityState) {
        derivedStateOf { id?.let { activityState.value[mediaKey(kind, it)] } }
    }
    val request = PosterBadgeRequest(kind, id, stage, activity, confirmedService)
    val initial = remember(lookup, request) { lookup?.peek?.invoke(request) }
    var badges by remember(lookup, request) { mutableStateOf(initial.orEmpty()) }
    if (initial == null && lookup != null) LaunchedEffect(lookup, request) {
        awaitScrollIdle(scrollActive)
        badges = lookup.load(request)
    }
    if (badges.isEmpty() && label.isNullOrBlank()) return
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformBadgesContent(badges, label)
    }
}

@Composable
private fun RowScope.PlatformBadgesContent(badges: List<PosterBadge>, label: String?) {
    badges.forEach { badge ->
        val iconModifier = Modifier.semantics { contentDescription = badge.label }
        val pkg = badge.packageName
        if (pkg == null) ServiceLogoBadge(badge.serviceId, badge.label, iconModifier)
        else AppIconBadge(pkg, iconModifier, fallbackLabel = badge.label)
    }
    label?.takeIf { it.isNotBlank() }?.let { PosterLabel(it, Modifier.weight(1f, fill = false)) }
}

/**
 * Ce siglă stă lângă un titlu: aplicația (pachetul), cinema RO / SUA, un serviciu neinstalat sau un text scurt
 * („Digital US”). Null = sigla platformei din catalog ([PlatformBadge]). Aceeași pe poster și în hero.
 */
sealed interface BadgeSpec {
    data class App(val packageName: String, val label: String? = null) : BadgeSpec
    data class PlaybackSource(val packageName: String?) : BadgeSpec
    data class ConfirmedService(val service: ServiceBadge) : BadgeSpec
    data object InProgress : BadgeSpec
    data class Cinema(val regions: List<String>) : BadgeSpec
    data class Service(val serviceId: String?, val name: String) : BadgeSpec
    data class Label(val text: String) : BadgeSpec
}

@Composable
fun TitleBadge(spec: BadgeSpec?, kind: TitleKind, id: Long?, modifier: Modifier = Modifier, label: String? = null) {
    if (spec is BadgeSpec.PlaybackSource && spec.packageName.isNullOrBlank()) {
        PlatformBadge(kind, id, modifier, stage = PosterStage.IN_PROGRESS, label = label)
        return
    }
    when (spec) {
        null -> PlatformBadge(kind, id, modifier, label = label)
        BadgeSpec.InProgress -> PlatformBadge(kind, id, modifier, stage = PosterStage.IN_PROGRESS, label = label)
        is BadgeSpec.ConfirmedService -> PlatformBadge(kind, id, modifier, label = label, confirmedService = spec.service)
        else -> PosterBottomRow(modifier, label) {
            when (spec) {
                is BadgeSpec.PlaybackSource -> {
                    val pkg = spec.packageName?.takeIf { it.isNotBlank() }
                    if (pkg != null) {
                        val app = TargetApp.byPackage(pkg)?.displayName ?: pkg.substringAfterLast('.')
                        AppIconBadge(pkg, Modifier.semantics { contentDescription = app }, fallbackLabel = app, preferInstalledIcon = false)
                    }
                }
                is BadgeSpec.App -> AppIconBadge(spec.packageName, fallbackLabel = spec.label)
                is BadgeSpec.Cinema -> CinemaBadges(spec.regions)
                is BadgeSpec.Service -> ServiceLogoBadge(spec.serviceId, spec.name)
                is BadgeSpec.Label -> PosterLabel(spec.text)
                BadgeSpec.InProgress -> Unit
                is BadgeSpec.ConfirmedService -> Unit
            }
        }
    }
}

/**
 * Sigla de cinema: o claketă (tabla de filmare) cu steagul țării în corpul ei. România: tricolorul;
 * SUA: dungile și cantonul albastru. Are forma și înălțimea celorlalte etichete de pe poster.
 */
@Composable
internal fun CinemaBadges(regions: List<String>, modifier: Modifier = Modifier, availableWidth: Dp? = null) {
    if (regions.isEmpty()) return
    val defaultScale = serviceIconSize() / BadgeHeight
    val gap = if (availableWidth == null) 3.dp else 1.dp
    val width = availableWidth?.let { ((it - gap * (regions.size - 1)) / regions.size).coerceIn(1.dp, 25.dp) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
        regions.forEach { region -> CinemaBadge(region, scale = width?.let { it / 25.dp } ?: defaultScale) }
    }
}

@Composable
private fun CinemaBadge(region: String, scale: Float) {
    val us = region.equals("US", ignoreCase = true)
    Box(
        Modifier
            .height(BadgeHeight * scale)
            .background(BadgeBackground, BadgeShape)
            .padding(horizontal = 3.dp * scale, vertical = 1.5.dp * scale)
            .semantics { contentDescription = if (us) "Cinema SUA" else "Cinema România" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 19.dp * scale, height = 13.dp * scale)
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val barH = h * 0.28f
                    val top = barH + h * 0.08f
                    val bodyH = h - top
                    val r = CornerRadius(w * 0.07f)
                    val stripe = w * 0.11f
                    val stripes = List(4) { i ->
                        val x = w * (0.06f + i * 0.25f)
                        Path().apply {
                            moveTo(x, barH); lineTo(x + stripe, 0f); lineTo(x + stripe * 2, 0f); lineTo(x + stripe, barH); close()
                        }
                    }
                    val body = Path().apply { addRoundRect(RoundRect(0f, top, w, h, r)) }
                    onDrawBehind {
                        // Bara de sus a claketei: albă, cu dungi oblice negre.
                        drawRoundRect(Color.White, Offset.Zero, Size(w, barH), r)
                        for (p in stripes) drawPath(p, Color.Black)
                        // Corpul claketei = steagul țării.
                        clipPath(body) {
                            if (!us) {
                                val third = w / 3f
                                drawRect(Color(0xFF002B7F), Offset(0f, top), Size(third, bodyH))
                                drawRect(Color(0xFFFCD116), Offset(third, top), Size(third, bodyH))
                                drawRect(Color(0xFFCE1126), Offset(third * 2, top), Size(w - third * 2, bodyH))
                            } else {
                                val band = bodyH / 7f
                                drawRect(Color.White, Offset(0f, top), Size(w, bodyH))
                                for (i in 0 until 7 step 2) drawRect(Color(0xFFB22234), Offset(0f, top + i * band), Size(w, band))
                                drawRect(Color(0xFF3C3B6E), Offset(0f, top), Size(w * 0.45f, band * 4))
                                for (row in 0..1) for (col in 0..2) {
                                    drawCircle(Color.White, radius = bodyH * 0.05f, center = Offset(w * (0.08f + col * 0.14f), top + band * (1f + row * 1.8f)))
                                }
                            }
                        }
                    }
                },
        )
    }
}

/** Cum află un poster nota IMDb (prin cheia OMDb); dat de AppNavigation. */
val LocalImdbRating = staticCompositionLocalOf<TitleLookup<Double>?> { null }

/** Notele de pe poster, sus: TMDb și, alături, IMDb (când se știe). */
@Composable
fun PosterRatings(kind: TitleKind, id: Long?, tmdb: Double?, modifier: Modifier = Modifier) {
    val imdb = rememberTitleLookup(LocalImdbRating.current, kind, id)
    PosterRatingChips(tmdb, imdb, modifier)
}

@Composable
fun PosterRatingChips(tmdb: Double?, imdb: Double?, modifier: Modifier = Modifier) {
    val t = tmdb?.takeIf { it > 0 }
    val i = imdb?.takeIf { it > 0 }
    if (t == null && i == null) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        t?.let { RatingChip(it) }
        i?.let { ImdbChip(it) }
    }
}

/**
 * Rândul de jos al unui poster: sigla (aplicația / cinema) și, alături, eticheta (data, „S01E02 · 45%”).
 * Eticheta se scurtează dacă nu încape.
 */
@Composable
fun PosterBottomRow(modifier: Modifier = Modifier, label: String? = null, badge: @Composable () -> Unit) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        badge()
        label?.takeIf { it.isNotBlank() }?.let { PosterLabel(it, Modifier.weight(1f, fill = false)) }
    }
}
