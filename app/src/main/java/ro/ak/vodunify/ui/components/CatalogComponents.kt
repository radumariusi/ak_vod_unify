package ro.ak.vodunify.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import java.util.Locale

internal data class TvGridColumns(val cols: Int, val horizontalGap: Dp)

/** Împarte lățimea disponibilă în coloane de exact [itemWidth] pe TV, fără tăieri și fără spațiu gol în dreapta. */
internal fun tvGridColumns(availableWidth: Dp, itemWidth: Dp, minGap: Dp = 14.dp): TvGridColumns {
    val cols = ((availableWidth + minGap) / (itemWidth + minGap)).toInt().coerceAtLeast(1)
    val horizontalGap = if (cols > 1) ((availableWidth - itemWidth * cols) / (cols - 1)).coerceAtLeast(minGap) else 0.dp
    return TvGridColumns(cols, horizontalGap)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    val spec = layoutSpec()
    val inHomeRow = LocalHomeRows.current != null
    when {
        compact -> Box(
            modifier.fillMaxWidth().height(23.dp).padding(horizontal = spec.screenPadding),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.titleMedium.merge(LogoText),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        spec.isTv && inHomeRow -> Box(
            modifier.fillMaxWidth().height(40.dp).padding(horizontal = spec.screenPadding),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        else -> Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = modifier.padding(horizontal = spec.screenPadding, vertical = 6.dp),
        )
    }
}

/** Culoare de fundal gri neutru elegant pentru cardurile landscape pe durata încărcării. */
val LandscapeNeutralPlaceholderColor = Color(0xFF242428)

/**
 * Rezolvă underlay-ul activ pentru NetworkImage.
 * În modul landscape (targetSize landscape) când imaginea nouă nu s-a încărcat încă cu succes,
 * returnează null pentru a preveni afișarea posterului portrait trunchiat dedesubt.
 */
internal fun resolveActiveUnderlay(
    isTargetLandscape: Boolean,
    currentSuccess: Boolean,
    lastSuccessModel: Any?,
    underlayUrl: String?,
    currentUrl: String? = null,
): Any? {
    if (currentSuccess || isTargetLandscape) return null
    val candidate = lastSuccessModel ?: underlayUrl ?: return null
    if (currentUrl != null) {
        val candidateUrl = (candidate as? ImageRequest)?.data?.toString() ?: candidate as? String
        if (candidateUrl == currentUrl) return null
    }
    return candidate
}

/**
 * Rezolvă fundalul pentru NetworkImage.
 * Când cardul este în modul landscape și imaginea nu a finalizat încă descărcarea,
 * afișează fundalul gri neutru elegant (Color(0xFF242428)).
 */
internal fun resolveNetworkImagePlaceholder(
    isFailed: Boolean,
    hasFallbackText: Boolean,
    isTargetLandscape: Boolean,
    currentSuccess: Boolean,
    placeholderColor: Color,
    fallbackColor: Color,
    neutralLandscapeColor: Color = LandscapeNeutralPlaceholderColor,
): Color = when {
    isFailed && hasFallbackText -> fallbackColor
    isTargetLandscape && !currentSuccess -> if (placeholderColor != Color.Transparent) placeholderColor else neutralLandscapeColor
    else -> placeholderColor
}

/** Imagine de rețea cu fundal neutru și text de rezervă când lipsește imaginea sau eșuează descărcarea. */
@Composable
fun NetworkImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    fallbackText: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderColor: Color = Color.Transparent,
    targetSize: Pair<Dp, Dp>? = null,
    allowRgb565: Boolean = true,
    underlayUrl: String? = null,
    onError: (() -> Unit)? = null,
) {
    var failed by remember(url) { mutableStateOf(false) }
    val isFailed = url == null || failed
    val isTargetLandscape = targetSize != null && targetSize.first > targetSize.second
    var currentSuccess by remember(url) { mutableStateOf(false) }
    val fallbackBg = MaterialTheme.colorScheme.surfaceVariant
    val bg = resolveNetworkImagePlaceholder(
        isFailed = isFailed,
        hasFallbackText = fallbackText != null,
        isTargetLandscape = isTargetLandscape,
        currentSuccess = currentSuccess,
        placeholderColor = placeholderColor,
        fallbackColor = fallbackBg,
    )
    Box(modifier.background(bg), contentAlignment = Alignment.Center) {
        if (isFailed) {
            if (fallbackText != null) {
                Text(
                    fallbackText,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            val context = LocalContext.current
            val density = LocalDensity.current
            val model: Any = remember(url, targetSize, contentScale, allowRgb565, context, density) {
                if (targetSize != null) {
                    val wPx = with(density) { targetSize.first.roundToPx() }.coerceAtLeast(1)
                    val hPx = with(density) { targetSize.second.roundToPx() }.coerceAtLeast(1)
                    ImageRequest.Builder(context)
                        .data(url)
                        .size(wPx, hPx)
                        .precision(Precision.INEXACT)
                        .scale(if (contentScale == ContentScale.Fit) Scale.FIT else Scale.FILL)
                        .apply { if (!allowRgb565) allowRgb565(false) }
                        .build()
                } else {
                    url
                }
            }

            var lastSuccessModel by remember(isTargetLandscape) { mutableStateOf<Any?>(null) }
            val activeUnderlay = resolveActiveUnderlay(
                isTargetLandscape = isTargetLandscape,
                currentSuccess = currentSuccess,
                lastSuccessModel = lastSuccessModel,
                underlayUrl = underlayUrl,
                currentUrl = url,
            )

            // Menține imaginea anterioară (sau underlay) dedesubt până când noua imagine este descărcată și decodată,
            // dar niciodată în modul landscape pentru a preveni afișarea posterului portrait trunchiat.
            if (activeUnderlay != null) {
                AsyncImage(
                    model = activeUnderlay,
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            AsyncImage(
                model = model,
                contentDescription = contentDescription,
                contentScale = contentScale,
                onSuccess = {
                    currentSuccess = true
                    lastSuccessModel = model
                },
                onError = {
                    failed = true
                    onError?.invoke()
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

fun formatRating(rating: Double?): String? = rating?.let { String.format(Locale.US, "★ %.1f", it) }

/** Insigna TMDb de pe poster (ca în AK VOD Hub): sigla în culorile TMDb + nota, mică, să nu acopere posterul. */
@Composable
fun RatingChip(rating: Double, modifier: Modifier = Modifier) {
    BrandRating("TMDb", rating, modifier) { TmdbSquareLogo() }
}

/** Nota IMDb, cu sigla pătrată IMDb (galbenă). */
@Composable
fun ImdbChip(rating: Double, modifier: Modifier = Modifier) {
    BrandRating("IMDb", rating, modifier) { ImdbSquareLogo() }
}

/** Textul siglelor mici: fără spațiu în plus deasupra / dedesubt, ca literele să stea în pătrat. */
internal val LogoText = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
)
private val CardCornerShape = RoundedCornerShape(10.dp)
private val TmdbLogoBrush = Brush.horizontalGradient(listOf(Color(0xFF90CEA1), Color(0xFF01B4E4)))
private val TmdbLogoStyle = LogoText.copy(brush = TmdbLogoBrush, fontSize = 6.5.sp, lineHeight = 6.5.sp, fontWeight = FontWeight.Black)
private val ImdbLogoStyle = LogoText.copy(color = Color.Black, fontSize = 5.5.sp, lineHeight = 5.5.sp, fontWeight = FontWeight.Black, letterSpacing = (-0.2).sp)

/** Sigla pătrată TMDb: pătrat bleumarin cu „TM / DB” în degradeul verde → albastru TMDb. */
@Composable
fun TmdbSquareLogo(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(BadgeHeight)
            .background(Color(0xFF0D253F), BadgeShape),
        contentAlignment = Alignment.Center,
    ) {
        // Degradeul direct pe TextStyle într-un singur nod Text (fără layer offscreen sau Column per poster).
        Text(
            "TM\nDB",
            style = TmdbLogoStyle,
            textAlign = TextAlign.Center,
            maxLines = 2,
            softWrap = false,
        )
    }
}

/** Sigla pătrată IMDb: pătrat galben cu „IMDb” negru (ca iconița aplicației IMDb). */
@Composable
fun ImdbSquareLogo(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(BadgeHeight)
            .background(Color(0xFFF5C518), BadgeShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "IMDb",
            style = ImdbLogoStyle,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun BrandRating(brand: String, rating: Double, modifier: Modifier, logo: @Composable () -> Unit) {
    // Aceeași etichetă ca sigla platformei și „S01E02 · 25 nov” (PosterBadges): înălțime, fundal și colțuri.
    // Sigla pătrată lipită în stânga (ca siglele aplicațiilor), nota alături.
    val score = remember(rating) { String.format(Locale.US, "%.1f", rating) }
    Row(
        modifier
            .height(BadgeHeight)
            .background(BadgeBackground, BadgeShape)
            .clearAndSetSemantics { contentDescription = "$brand $score" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        logo()
        Text(
            score,
            fontSize = 10.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 3.dp),
        )
    }
}

/** Cum află un card focalizat sigla titlului (pe ecranele fără Hero); dat de AppNavigation. */
val LocalTitleLogo = staticCompositionLocalOf<TitleLookup<String>?> { null }

private val PosterFocusScrim = Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xCC000000))

internal fun Modifier.animatedWidth(widthState: State<Dp>): Modifier = layout { measurable, constraints ->
    val w = constraints.constrainWidth(widthState.value.roundToPx())
    val placeable = measurable.measure(constraints.copy(minWidth = w, maxWidth = w))
    layout(placeable.width, placeable.height) {
        placeable.placeRelative(0, 0)
    }
}

/**
 * Posterul unui titlu: pe telefon/grilă adaptivă 2:3; pe TV, la focus se extinde orizontal în format
 * landscape 16:9 (`298 × 168 dp`) cu imaginea backdrop și, pe ecranele fără Hero, sigla titlului jos-stânga.
 */
@Composable
fun PosterCard(
    item: CatalogItem,
    modifier: Modifier = Modifier,
    rowKey: String = "",
    fillCell: Boolean = false,
    badge: BadgeSpec? = null,
    targetSize: Pair<Dp, Dp>? = null,
    showTitleLogoOnFocus: Boolean = false,
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    isTargetSlot: Boolean = false,
    rowHasFocus: Boolean? = null,
    isEnteringRow: Boolean = false,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val backdrop = LocalBackdrop.current
    val longPress = LocalPosterLongPress.current
    val canExpand = spec.isTv && !fillCell
    var isFocused by remember { mutableStateOf(false) }
    val effectiveRowHasFocus = ((rowHasFocus ?: isFocused) || isEnteringRow)
    val isLandscape = canExpand && effectiveRowHasFocus && (isFocused || isTargetSlot)
    val activeFocus = isFocused && (!spec.isTv || effectiveRowHasFocus)
    val widthState = animateDpAsState(
        targetValue = if (isLandscape) spec.cardWidth else spec.posterWidth,
        animationSpec = if (isEnteringRow) snap() else tween(150),
        label = "posterWidth",
    )
    val backdropImage = remember(item.backdropUrl, item.posterUrl) {
        item.backdropUrl?.replace("/w1280/", "/w780/") ?: item.posterUrl
    }
    val imageUrl = if (isLandscape) backdropImage else item.posterUrl
    val resolvedTargetSize: Pair<Dp, Dp> = targetSize ?: if (isLandscape) {
        spec.cardWidth to spec.cardHeight
    } else {
        spec.posterWidth to spec.posterHeight
    }
    val cardModifier = when {
        fillCell -> modifier.fillMaxWidth().aspectRatio(2f / 3)
        spec.isTv -> modifier
            .onFocusChanged { isFocused = it.hasFocus }
            .height(spec.posterHeight)
            .animatedWidth(widthState)
        else -> modifier.wrapContentSize().size(spec.posterWidth, spec.posterHeight)
    }
    FocusCard(
        onClick = { actions.openTitle(item.kind, item.id) },
        modifier = cardModifier,
        restoreKey = "$rowKey|${item.mediaKey}",
        onFocused = { backdrop?.focus(FocusedTitle.of(item).copy(badge = badge)) },
        focusScale = if (spec.isTv) 1f else CARD_FOCUS_SCALE,
        showFocusBorder = showFocusBorder,
        focusRequester = focusRequester,
        onLongClick = longPress ?: { actions.titleMenu(item) },
        onPlay = { actions.playTitle(item) },
    ) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = item.title }) {
            NetworkImage(
                imageUrl,
                null,
                Modifier.fillMaxSize(),
                fallbackText = item.title,
                targetSize = resolvedTargetSize,
                underlayUrl = if (isLandscape) null else item.posterUrl,
            )
            if (activeFocus && showTitleLogoOnFocus) {
                Box(Modifier.fillMaxSize().background(PosterFocusScrim))
            }
            PosterRatings(item.kind, item.id, item.rating, Modifier.align(Alignment.TopStart).padding(4.dp))
            PosterViewingStatus(item.kind, item.id, Modifier.align(Alignment.TopEnd).padding(4.dp), episodeCount = item.episodeCount)
            if (activeFocus && showTitleLogoOnFocus) {
                val logoLookup = LocalTitleLogo.current
                val cachedLogo = remember(logoLookup, item.kind, item.id) {
                    logoLookup?.peek(item.kind, item.id)
                }
                var fetchedLogo by remember(logoLookup, item.kind, item.id) { mutableStateOf<String?>(null) }
                if (cachedLogo == null && fetchedLogo == null && logoLookup != null) {
                    LaunchedEffect(logoLookup, item.kind, item.id) {
                        delay(120)
                        fetchedLogo = logoLookup.load(item.kind, item.id) ?: ""
                    }
                }
                val logo = cachedLogo ?: fetchedLogo
                TitleLogo(
                    title = item.title,
                    logoUrl = logo?.ifEmpty { null },
                    height = 40.dp,
                    maxWidth = 176.dp,
                    textStyle = MaterialTheme.typography.titleMedium,
                    pending = logoLookup != null && logo == null,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                )
            }
            TitleBadge(
                badge,
                item.kind,
                item.id,
                Modifier
                    .align(if (activeFocus && showTitleLogoOnFocus) Alignment.BottomEnd else Alignment.BottomStart)
                    .padding(
                        start = 4.dp,
                        end = if (activeFocus && showTitleLogoOnFocus) 8.dp else 4.dp,
                        bottom = if (activeFocus && showTitleLogoOnFocus) 8.dp else 4.dp,
                    ),
            )
        }
    }
}

/**
 * Ce face apăsarea lungă pe un poster (titlul are deja focusul); null = meniul rapid al titlului.
 * Acasă o folosește ca să sară la butoanele din hero (ca în AK VOD Hub).
 */
val LocalPosterLongPress = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Spațiul dintre carduri: destul cât cardul mărit la focus să nu atingă vecinii. */
@Composable
fun rowSpacing() = if (layoutSpec().isTv) 20.dp else 12.dp

/** Spațiul vertical dintre rândurile unei grile (permite 2 rânduri întregi + filtre sub bara de sus pe TV). */
@Composable
fun gridVerticalSpacing() = if (layoutSpec().isTv) 14.dp else 12.dp

@Composable
fun TitleRow(
    title: String,
    items: List<CatalogItem>,
    modifier: Modifier = Modifier,
    badge: BadgeSpec? = null,
    hasMore: Boolean = false,
    loadingMore: Boolean = false,
    onLoadMore: (() -> Unit)? = null,
    compactTitle: Boolean = false,
    showTitleLogoOnFocus: Boolean = false,
    topPadding: Dp = if (compactTitle) 9.dp else 12.dp,
    bottomPadding: Dp = if (compactTitle) 11.dp else 12.dp,
    rowHandle: FixedFocusRowHandle? = null,
) {
    if (items.isEmpty()) return
    val spec = layoutSpec()
    val returning = returningFocus()
    val homeRow = LocalHomeRowKey.current
    val returningIndex = remember(returning, homeRow, title, items) {
        val target = returning?.takeIf { it.homeRow == homeRow }?.cardKey
            ?.takeIf { it.startsWith("$title|") }
            ?.removePrefix("$title|")
            ?: return@remember null
        items.indexOfFirst { it.mediaKey == target }.takeIf { it >= 0 }
    }
    Column(modifier.peekRow()) {
        SectionTitle(title, compact = compactTitle)
        val state = rememberRestoringRowState(title, items) { it.mediaKey }
        if (onLoadMore != null) {
            InfiniteRowEffect(state, hasMore = hasMore, loading = loadingMore, onLoadMore = onLoadMore)
        }
        PrefetchRowImages(state, items.size, spec.posterWidth, spec.posterHeight) { items.getOrNull(it)?.posterUrl }
        val fallbackHandle = remember(title) { FixedFocusRowHandle() }
        val resolvedHandle = rowHandle ?: fallbackHandle
        if (spec.isTv) {
            PrefetchLandscapeNeighbors(
                focusedIndex = { resolvedHandle.focusedIndex },
                itemsCount = items.size,
                cardWidth = spec.cardWidth,
                cardHeight = spec.cardHeight,
            ) { index ->
                items.getOrNull(index)?.let { item ->
                    item.backdropUrl?.replace("/w1280/", "/w780/") ?: item.posterUrl
                }
            }
        }
        FixedFocusRow(
            state = state,
            itemCount = items.size,
            focusedWidth = spec.cardWidth,
            focusedHeight = spec.cardHeight,
            unfocusedWidth = spec.posterWidth,
            horizontalSpacing = rowSpacing(),
            topPadding = topPadding,
            bottomPadding = bottomPadding,
            isReturningTarget = returningIndex != null,
            returningIndex = returningIndex,
            handle = resolvedHandle,
        ) { row ->
            itemsIndexed(items, key = { _, it -> it.mediaKey }, contentType = { _, _ -> "poster" }) { index, item ->
                PosterCard(
                    item = item,
                    rowKey = title,
                    badge = badge,
                    showTitleLogoOnFocus = showTitleLogoOnFocus,
                    showFocusBorder = false,
                    focusRequester = row.requester(index),
                    modifier = row.itemModifier(index),
                    isTargetSlot = row.rememberIsSlotActive(index),
                    rowHasFocus = row.rowHasFocus,
                    isEnteringRow = row.isEntering,
                )
            }
            if (loadingMore) {
                item(key = "${title}_more", contentType = "loading") {
                    Box(Modifier.size(width = 48.dp, height = spec.posterHeight), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

/** Actor / membru al echipei, ca în AK VOD Hub: fotografie cât un poster (112×168 dp pe TV), numele și rolul dedesubt. */
@Composable
fun PersonCard(
    person: PersonSummary,
    modifier: Modifier = Modifier,
    fillCell: Boolean = false,
    rowKey: String = "person",
    compactText: Boolean = false,
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val actions = LocalCatalogActions.current
    val spec = layoutSpec()
    val w = if (spec.isTv) spec.posterWidth else 84.dp
    val h = if (spec.isTv) spec.posterHeight else 84.dp * 1.5f
    val nameStyle = remember(spec.isTv, compactText) {
        when {
            spec.isTv && compactText -> LogoText.copy(fontSize = 11.5.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold)
            spec.isTv -> LogoText.copy(fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)
            else -> TextStyle.Default
        }
    }
    val roleStyle = remember(spec.isTv, compactText) {
        when {
            spec.isTv && compactText -> LogoText.copy(fontSize = 10.5.sp, lineHeight = 12.sp)
            spec.isTv -> LogoText.copy(fontSize = 11.sp, lineHeight = 13.sp)
            else -> TextStyle.Default
        }
    }
    val spacerH = when {
        spec.isTv && compactText -> 6.dp
        spec.isTv -> 9.dp
        else -> 4.dp
    }
    Column(
        modifier = if (fillCell) modifier.fillMaxWidth() else modifier.wrapContentSize().width(w),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FocusCard(
            onClick = { actions.openPerson(person.id) },
            modifier = if (fillCell) Modifier.fillMaxWidth().aspectRatio(2f / 3) else Modifier.size(w, h),
            shape = CardCornerShape,
            restoreKey = "$rowKey|${person.id}|${person.role}",
            focusScale = if (spec.isTv) 1f else CARD_FOCUS_SCALE,
            showFocusBorder = showFocusBorder,
            focusRequester = focusRequester,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {
                        contentDescription = listOfNotNull(person.name, person.role?.takeIf { it.isNotBlank() }).joinToString(", ")
                    },
            ) {
                NetworkImage(
                    person.profileUrl,
                    null,
                    Modifier.fillMaxSize(),
                    fallbackText = initials(person.name),
                    targetSize = w to h,
                )
            }
        }
        Spacer(Modifier.height(spacerH))
        Text(
            person.name,
            style = if (spec.isTv) nameStyle else MaterialTheme.typography.labelLarge,
            maxLines = 1,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
        Text(
            person.role.orEmpty(),
            style = if (spec.isTv) roleStyle else MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        )
    }
}

private fun initials(name: String) = name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }

@Composable
fun PersonRow(
    title: String,
    people: List<PersonSummary>,
    rowKey: String = "person",
    compactTitle: Boolean = layoutSpec().isTv,
) {
    if (people.isEmpty()) return
    val spec = layoutSpec()
    val w = if (spec.isTv) spec.posterWidth else 84.dp
    val h = if (spec.isTv) spec.posterHeight else 84.dp * 1.5f
    val state = rememberRestoringRowState(rowKey, people) { "${it.id}|${it.role}" }
    val returning = returningFocus()
    val homeRow = LocalHomeRowKey.current
    val returningIndex = remember(returning, homeRow, rowKey, people) {
        val target = returning?.takeIf { it.homeRow == homeRow }?.cardKey
            ?.takeIf { it.startsWith("$rowKey|") }
            ?.removePrefix("$rowKey|")
            ?: return@remember null
        people.indexOfFirst { "${it.id}|${it.role}" == target }.takeIf { it >= 0 }
    }
    PrefetchRowImages(state, people.size, w, h) { people.getOrNull(it)?.profileUrl }
    Column {
        SectionTitle(title, compact = compactTitle)
        FixedFocusRow(
            state = state,
            itemCount = people.size,
            focusedWidth = w,
            focusedHeight = h,
            horizontalSpacing = rowSpacing(),
            topPadding = if (spec.isTv) 9.dp else 12.dp,
            bottomPadding = if (spec.isTv) 2.dp else 12.dp,
            isReturningTarget = returningIndex != null,
            returningIndex = returningIndex,
        ) { row ->
            itemsIndexed(people, key = { index, p -> "$index:${p.id}:${p.role}" }, contentType = { _, _ -> "person" }) { index, person ->
                PersonCard(
                    person,
                    rowKey = rowKey,
                    compactText = spec.isTv,
                    showFocusBorder = false,
                    focusRequester = row.requester(index),
                    modifier = row.itemModifier(index),
                )
            }
        }
    }
}

@Composable
fun LoadingPanel(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

/** Mesaj de eroare clar; pentru cheia lipsă afișează pașii de configurare. */
@Composable
fun ErrorPanel(error: CatalogError, onRetry: (() -> Unit)?, modifier: Modifier = Modifier) {
    val actions = LocalCatalogActions.current
    val (title, body) = when (error) {
        CatalogError.NotConfigured -> "Catalogul TMDb nu e configurat" to
            "Aplicația a fost compilată fără cheia TMDb.\n\n" +
            "1. Creează un cont gratuit pe themoviedb.org.\n" +
            "2. Settings → API → cere o cheie (Developer) și copiază „API Read Access Token”.\n" +
            "3. În GitHub: repo → Settings → Secrets and variables → Actions → secret nou TMDB_API_KEY.\n" +
            "4. Construiește din nou APK-ul (Actions → Release APK) și actualizează aplicația."
        CatalogError.Unauthorized -> "TMDb a respins cheia" to
            "Cheia TMDB_API_KEY din GitHub nu e validă sau a fost revocată. Copiază din nou " +
            "„API Read Access Token” din themoviedb.org → Settings → API, actualizează secretul și refă APK-ul."
        is CatalogError.Other -> "Nu am putut încărca datele" to error.message
    }
    Box(modifier.fillMaxWidth().padding(layoutSpec().screenPadding), contentAlignment = Alignment.Center) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.widthIn(max = 720.dp),
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (onRetry != null && error !is CatalogError.NotConfigured) {
                        Button(onClick = onRetry) { Text("Reîncearcă") }
                    }
                    OutlinedButton(onClick = actions.openSettings) { Text("Setări") }
                }
            }
        }
    }
}

/** Rând rezervat pentru funcții din etapele următoare (ex. „Continuă” din Trakt). */
@Composable
fun PlaceholderRow(title: String, message: String) {
    val spec = layoutSpec()
    Column {
        SectionTitle(title)
        Box(
            Modifier
                .padding(horizontal = spec.screenPadding, vertical = 8.dp)
                .fillMaxWidth()
                .height(spec.cardHeight / 1.5f)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

/** Preîncarcă un șir scurt de imagini în cache-ul de memorie/disc Coil (la dimensiunea exactă de afișare). */
internal fun prefetchImageUrls(
    context: android.content.Context,
    urls: Sequence<String?>,
    wPx: Int,
    hPx: Int,
    maxCount: Int = 8,
) {
    val loader = context.imageLoader
    var queued = 0
    for (raw in urls) {
        if (queued >= maxCount) break
        val url = raw?.takeIf { it.isNotBlank() } ?: continue
        loader.enqueue(
            ImageRequest.Builder(context)
                .data(url)
                .size(wPx.coerceAtLeast(1), hPx.coerceAtLeast(1))
                .precision(Precision.INEXACT)
                .scale(Scale.FILL)
                .build(),
        )
        queued++
    }
}

/**
 * Calculează indicii cardurilor vecine pentru prefetch landscape:
 * indexul curent I, vecinii din dreapta (I + 1, I + 2) și vecinul din stânga (I - 1).
 */
internal fun prefetchLandscapeIndices(focusedIndex: Int, itemsCount: Int): List<Int> {
    if (itemsCount <= 0 || focusedIndex < 0 || focusedIndex >= itemsCount) return emptyList()
    val result = ArrayList<Int>(4)
    result.add(focusedIndex)
    if (focusedIndex + 1 < itemsCount) result.add(focusedIndex + 1)
    if (focusedIndex + 2 < itemsCount) result.add(focusedIndex + 2)
    if (focusedIndex - 1 >= 0) result.add(focusedIndex - 1)
    return result
}

/**
 * Preîncarcă instantaneu imaginile landscape (backdrop 16:9 la 298×168 dp / w780)
 * în cache-ul Coil pentru cardul focalizat și vecinii imediați (I, I + 1, I + 2, I - 1).
 * Fără delay lung la focus change, asigurând disponibilitatea imaginii la navigarea cu D-pad.
 */
@Composable
fun PrefetchLandscapeNeighbors(
    focusedIndex: () -> Int,
    itemsCount: Int,
    cardWidth: Dp,
    cardHeight: Dp,
    urlAt: (Int) -> String?,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val currentFocusedIndex by rememberUpdatedState(focusedIndex)
    val currentUrlAt by rememberUpdatedState(urlAt)
    val wPx = with(density) { cardWidth.roundToPx() }.coerceAtLeast(1)
    val hPx = with(density) { cardHeight.roundToPx() }.coerceAtLeast(1)
    val seen = remember(wPx, hPx) { LinkedHashSet<String>() }

    LaunchedEffect(itemsCount, wPx, hPx) {
        snapshotFlow { currentFocusedIndex() }
            .distinctUntilChanged()
            .collect { idx ->
                val indices = prefetchLandscapeIndices(idx, itemsCount)
                for (i in indices) {
                    val rawUrl = currentUrlAt(i)?.takeIf { it.isNotBlank() } ?: continue
                    val landscapeUrl = rawUrl.replace("/w1280/", "/w780/")
                    if (landscapeUrl in seen) continue
                    if (seen.size >= 80) {
                        val eldest = seen.iterator()
                        if (eldest.hasNext()) {
                            eldest.next()
                            eldest.remove()
                        }
                    }
                    seen.add(landscapeUrl)
                    context.imageLoader.enqueue(
                        ImageRequest.Builder(context)
                            .data(landscapeUrl)
                            .size(wPx, hPx)
                            .precision(Precision.INEXACT)
                            .scale(Scale.FILL)
                            .build(),
                    )
                }
            }
    }
}

/** Indicii următoarelor carduri dintr-un rând orizontal, de preîncărcat înainte să intre în ecran. */
internal fun prefetchRowIndices(lastVisibleIndex: Int, totalCount: Int, ahead: Int = 2): IntRange =
    if (lastVisibleIndex >= 0 && lastVisibleIndex + 1 < totalCount && ahead > 0) {
        (lastVisibleIndex + 1)..minOf(totalCount - 1, lastVisibleIndex + ahead)
    } else {
        IntRange.EMPTY
    }

/** Preîncarcă imaginile următoarelor carduri după ce derularea se oprește scurt, fără risipă la fling rapid. */
@Composable
fun PrefetchRowImages(
    state: LazyListState,
    count: Int,
    width: Dp,
    height: Dp,
    ahead: Int = 2,
    urlAt: (Int) -> String?,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val currentUrlAt by rememberUpdatedState(urlAt)
    val scrollActive = LocalScrollActive.current
    val wPx = with(density) { width.roundToPx() }.coerceAtLeast(1)
    val hPx = with(density) { height.roundToPx() }.coerceAtLeast(1)
    val seen = remember(wPx, hPx) { LinkedHashSet<String>() }
    LaunchedEffect(state, count, wPx, hPx, ahead) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
            .distinctUntilChanged()
            .collectLatest { last ->
                if (last == null) return@collectLatest
                if (scrollActive()) {
                    snapshotFlow { scrollActive() }.filter { !it }.first()
                }
                delay(350L)
                for (i in prefetchRowIndices(last, count, ahead)) {
                    val url = currentUrlAt(i)?.takeIf { it.isNotBlank() } ?: continue
                    if (url in seen) continue
                    if (seen.size >= 80) {
                        val eldest = seen.iterator()
                        if (eldest.hasNext()) {
                            eldest.next()
                            eldest.remove()
                        }
                    }
                    seen.add(url)
                    context.imageLoader.enqueue(
                        ImageRequest.Builder(context)
                            .data(url)
                            .size(wPx, hPx)
                            .precision(Precision.INEXACT)
                            .scale(Scale.FILL)
                            .build(),
                    )
                }
            }
    }
}

/** Atribuirea cerută de TMDb și JustWatch. */
@Composable
fun AttributionNote(
    modifier: Modifier = Modifier,
    includeJustWatch: Boolean = true,
    includeWhatToWatch: Boolean = false,
    includeHomeCharts: Boolean = false,
) {
    Text(
        buildString {
            append("Date despre titluri: TMDb. Acest produs folosește API-ul TMDb, dar nu este aprobat sau certificat de TMDb.")
            if (includeJustWatch) append(" Disponibilitatea pe servicii este furnizată de JustWatch.")
            if (includeWhatToWatch) append(" Catalog VOYO România: WhatToWatch.ro.")
            if (includeHomeCharts) append(" Topuri pe țări: Netflix Tudum.")
        },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = layoutSpec().screenPadding, vertical = 12.dp),
    )
}
