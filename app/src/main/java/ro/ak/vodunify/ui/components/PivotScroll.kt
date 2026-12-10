@file:OptIn(ExperimentalFoundationApi::class)

package ro.ak.vodunify.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import androidx.compose.ui.Modifier
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Derulare verticală „cu pivot”, ca pe TV (preluată din AK VOD Hub): rândul cu focus ajunge mereu la aceeași
 * înălțime ([pivot] de la marginea de sus), deci se vede întreg, cu titlul lui, și nu „sare” diferit de la un
 * poster la altul. Rândurile orizontale din interior păstrează derularea obișnuită (vezi [DefaultScroll]).
 */
@Composable
fun PivotScroll(pivot: Dp, enabled: Boolean = true, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val density = LocalDensity.current
    val pivotPx = with(density) { pivot.toPx() }
    // Toleranța: mărirea cardului cu focus (1.05) și conturul îi schimbă puțin marginile; fără ea, fiecare
    // pas stânga / dreapta în rând ar mișca rândul cu câțiva pixeli („țopăie”). E inegală: rândul poate sta
    // puțin mai jos de pivot, dar aproape deloc mai sus, altfel titlul rândului (deasupra posterelor) se taie.
    val belowPx = with(density) { 20.dp.toPx() }
    val abovePx = with(density) { 6.dp.toPx() }
    val default = LocalBringIntoViewSpec.current
    val spec = remember(pivotPx, belowPx, abovePx, default) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (size + pivotPx > containerSize) return default.calculateScrollDistance(offset, size, containerSize)
                val distance = offset - pivotPx
                val visible = offset >= 0f && offset + size <= containerSize
                return if (visible && distance >= -abovePx && distance <= belowPx) 0f else distance
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, LocalDefaultScroll provides default) { content() }
}

private val LocalDefaultScroll = staticCompositionLocalOf<BringIntoViewSpec?> { null }

/** Readuce derularea orizontală pentru un rând aflat într-un [PivotScroll] / [FixedRowsScroll], cu margine comodă pe TV. */
@Composable
fun DefaultScroll(content: @Composable () -> Unit) {
    val default = LocalDefaultScroll.current
    val spec = layoutSpec()
    val density = LocalDensity.current
    val horizontalSpec = if (spec.isTv && default != null) {
        val leadPx = with(density) { spec.screenPadding.toPx() }
        remember(leadPx, default) {
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                    // Păstrăm o zonă comodă: marginea din stânga la padding și ~1 poster vizibil înainte în dreapta.
                    val trailPx = leadPx + size * 0.85f
                    if (containerSize <= leadPx + trailPx + size) {
                        return default.calculateScrollDistance(offset, size, containerSize)
                    }
                    return when {
                        offset < leadPx - 1f -> offset - leadPx
                        offset + size > containerSize - trailPx + 1f -> (offset + size) - (containerSize - trailPx)
                        else -> 0f
                    }
                }
            }
        }
    } else {
        default
    }
    if (horizontalSpec == null) {
        content()
    } else {
        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalSpec) { content() }
    }
}

internal const val VERTICAL_ROW_SCROLL_MS = 150

/** Calculează delta verticală în pixeli către [targetIndex], inclusiv când ținta nu este compusă/vizibilă. */
internal fun verticalScrollDeltaPx(
    firstVisibleIndex: Int,
    firstVisibleScrollOffset: Int,
    visibleOffsets: Map<Int, Int>,
    targetIndex: Int,
    estimatedOffsetFromFirstPx: Float,
): Float = visibleOffsets[targetIndex]?.toFloat()
    ?: (estimatedOffsetFromFirstPx - firstVisibleScrollOffset)

internal suspend fun animateVerticalToRow(
    state: LazyListState,
    targetIndex: Int,
    estimatedDeltaPx: Float,
    animate: Boolean,
    durationMillis: Int = VERTICAL_ROW_SCROLL_MS,
) {
    if (!animate) {
        if (state.firstVisibleItemIndex != targetIndex || state.firstVisibleItemScrollOffset != 0) {
            state.scrollToItem(targetIndex)
        }
        return
    }
    val visibleOffset = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIndex }?.offset?.toFloat()
    val delta = visibleOffset ?: estimatedDeltaPx
    if (abs(delta) >= 0.5f) {
        state.animateScrollBy(
            delta,
            tween(durationMillis = durationMillis, easing = FastOutSlowInEasing),
        )
    }
    if (state.firstVisibleItemIndex != targetIndex || state.firstVisibleItemScrollOffset != 0) {
        state.scrollToItem(targetIndex)
    }
}

internal suspend fun animateVerticalToWindow(
    listState: LazyListState,
    targetIndex: Int,
    slotHeightPx: Float,
    animate: Boolean,
    durationMillis: Int = VERTICAL_ROW_SCROLL_MS,
) {
    val visibleItems = listState.layoutInfo.visibleItemsInfo
    val visibleOffsets = visibleItems.associate { it.index to it.offset }
    val resolvedSlotPx = if (slotHeightPx > 0f) {
        slotHeightPx
    } else {
        visibleItems.firstOrNull { it.size > 0 }?.size?.toFloat() ?: 0f
    }
    val first = listState.firstVisibleItemIndex
    val estimatedOffsetFromFirstPx = (targetIndex - first) * resolvedSlotPx
    val delta = verticalScrollDeltaPx(
        firstVisibleIndex = first,
        firstVisibleScrollOffset = listState.firstVisibleItemScrollOffset,
        visibleOffsets = visibleOffsets,
        targetIndex = targetIndex,
        estimatedOffsetFromFirstPx = estimatedOffsetFromFirstPx,
    )
    animateVerticalToRow(
        state = listState,
        targetIndex = targetIndex,
        estimatedDeltaPx = delta,
        animate = animate,
        durationMillis = durationMillis,
    )
}

/** Focusul vertical se mută între elementele listei, chiar dacă următorul rând nu e compus încă. */
class HomeRows(
    val slotHeight: Dp,
    private val state: LazyListState,
    private val scope: CoroutineScope,
    private val canScrollOnEnter: (Int) -> Boolean = { true },
    private val visibleRows: Int = 1,
    private val rowHeightAt: ((Int) -> Dp)? = null,
) {
    private val requesters = mutableMapOf<String, FocusRequester>()
    private var focused: String? = null
    private var moving: String? = null
    private var targetIndex: Int? = null
    private var scroll: Job? = null
    var enteringRowKey: String? by mutableStateOf<String?>(null)
        internal set

    fun register(key: String, requester: FocusRequester) { requesters[key] = requester }

    fun unregister(key: String, requester: FocusRequester) { requesters.remove(key, requester) }

    private fun windowFor(index: Int, totalCount: Int): Int {
        if (visibleRows <= 1 || totalCount <= visibleRows) return index
        val first = state.firstVisibleItemIndex
        val start = when {
            index < first -> index
            index >= first + visibleRows -> index - visibleRows + 1
            else -> first
        }
        return start.coerceIn(0, (totalCount - visibleRows).coerceAtLeast(0))
    }

    private fun estimatedOffsetFromFirstPx(first: Int, targetScroll: Int): Float {
        if (first == targetScroll) return 0f
        val visible = state.layoutInfo.visibleItemsInfo
        val visibleSizes = visible.associate { it.index to it.size }
        val pxPerDp = visible.firstNotNullOfOrNull { item ->
            val dp = (rowHeightAt?.invoke(item.index) ?: slotHeight).value
            if (item.size > 0 && dp > 0f) item.size.toFloat() / dp else null
        } ?: 0f
        fun itemHeightPx(index: Int): Float =
            visibleSizes[index]?.toFloat()
                ?: ((rowHeightAt?.invoke(index) ?: slotHeight).value * pxPerDp)
        return if (targetScroll > first) {
            var sum = 0f
            for (i in first until targetScroll) sum += itemHeightPx(i)
            sum
        } else {
            var sum = 0f
            for (i in targetScroll until first) sum += itemHeightPx(i)
            -sum
        }
    }

    fun entered(key: String, index: Int) {
        focused = key
        if (moving == null && enteringRowKey != null && enteringRowKey != key) {
            enteringRowKey = null
        }
        if (!canScrollOnEnter(index) || moving != null) return
        val total = state.layoutInfo.totalItemsCount
        val targetScroll = if (visibleRows > 1 && total > 0) windowFor(index, total) else index
        if (state.firstVisibleItemIndex == targetScroll && state.firstVisibleItemScrollOffset == 0) return
        scroll?.cancel()
        scroll = scope.launch { state.scrollToItem(targetScroll) }
    }

    fun move(event: KeyEvent, keys: List<String?>, animate: Boolean): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val step = when (event.key) {
            Key.DirectionUp -> -1
            Key.DirectionDown -> 1
            else -> return false
        }
        val current = targetIndex?.takeIf { moving != null } ?: keys.indexOf(focused ?: return false)
        if (current < 0) return false
        val next = if (step > 0) {
            (current + 1 until keys.size).firstOrNull { keys[it] != null }
        } else {
            (current - 1 downTo 0).firstOrNull { keys[it] != null }
        }
        if (next == null) return step > 0
        val target = checkNotNull(keys[next])
        val scrollTarget = windowFor(next, keys.size)
        val wasVisible = state.layoutInfo.visibleItemsInfo.any { it.index == next && it.size > 0 }
        enteringRowKey = if (!wasVisible) target else null
        scroll?.cancel()
        moving = target
        targetIndex = next
        // Mutăm focusul imediat dacă rândul adiacent e deja compus, ca chenarul și Hero să răspundă pe loc
        // și să nu pierdem focusul cât timp rândul vechi iese din ecran.
        runCatching { requesters[target]?.requestFocus() }
        scroll = scope.launch {
            try {
                if (scrollTarget == state.firstVisibleItemIndex && state.firstVisibleItemScrollOffset == 0) {
                    repeat(4) {
                        withFrameNanos { }
                        runCatching { requesters[target]?.requestFocus() }
                        if (focused == target) {
                            enteringRowKey = null
                            return@launch
                        }
                    }
                    return@launch
                }
                val first = state.firstVisibleItemIndex
                val visibleOffsets = state.layoutInfo.visibleItemsInfo.associate { it.index to it.offset }
                val estimatedDelta = verticalScrollDeltaPx(
                    firstVisibleIndex = first,
                    firstVisibleScrollOffset = state.firstVisibleItemScrollOffset,
                    visibleOffsets = visibleOffsets,
                    targetIndex = scrollTarget,
                    estimatedOffsetFromFirstPx = estimatedOffsetFromFirstPx(first, scrollTarget),
                )
                animateVerticalToRow(state, scrollTarget, estimatedDelta, animate)
                repeat(6) {
                    withFrameNanos { }
                    // Rândul se poate schimba între derulare și următorul cadru, la încărcarea datelor.
                    runCatching { requesters[target]?.requestFocus() }
                    if (focused == target) {
                        enteringRowKey = null
                        return@launch
                    }
                }
            } finally {
                if (moving == target) {
                    moving = null
                    targetIndex = null
                }
                if (enteringRowKey == target) {
                    enteringRowKey = null
                }
            }
        }
        return true
    }
}

@Composable
fun HomeRowFocus(key: String, index: Int, content: @Composable () -> Unit) {
    val rows = LocalHomeRows.current
    if (rows == null) {
        content()
        return
    }
    val requester = remember { FocusRequester() }
    DisposableEffect(rows, key, requester) {
        rows.register(key, requester)
        onDispose { rows.unregister(key, requester) }
    }
    val isEntering = rows.enteringRowKey == key
    Box(
        Modifier.focusRequester(requester)
            .onFocusChanged { if (it.hasFocus) rows.entered(key, index) }
            .focusGroup(),
    ) {
        CompositionLocalProvider(
            LocalHomeRowKey provides key,
            LocalEnteringRowKey provides if (isEntering) key else null,
            content = content,
        )
    }
}

val LocalHomeRows = staticCompositionLocalOf<HomeRows?> { null }
val LocalEnteringRowKey = staticCompositionLocalOf<String?> { null }

/** Lista din Acasă (TV): nu se derulează singură după focus; rândurile se aduc sus prin [HomeRows]. */
@Composable
fun FixedRowsScroll(enabled: Boolean = true, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val default = LocalBringIntoViewSpec.current
    val none = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides none, LocalDefaultScroll provides default) { content() }
}

/**
 * Derulare pentru fișa titlului (Detalii) pe TV: în zona de sus permite derularea normală (ex. descriere lungă),
 * iar pe secțiunile de jos lasă derularea pe secțiuni întregi (fără tăierea rândurilor) păstrând [DefaultScroll]
 * orizontal în rândurile de carduri.
 */
@Composable
fun DetailsSectionScroll(
    enabled: Boolean,
    inTopSection: () -> Boolean,
    topMargin: Dp = 8.dp,
    bottomMargin: Dp = 16.dp,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    val density = LocalDensity.current
    val topPx = with(density) { topMargin.toPx() }
    val bottomPx = with(density) { bottomMargin.toPx() }
    val default = LocalBringIntoViewSpec.current
    val spec = remember(topPx, bottomPx, inTopSection) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (!inTopSection()) return 0f
                val safeEnd = containerSize - bottomPx
                if (offset <= topPx && offset + size >= safeEnd) return 0f
                if (offset < topPx) return offset - topPx
                return (offset + size - safeEnd).coerceAtLeast(0f)
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, LocalDefaultScroll provides default, content = content)
}

/** Focusul din Detalii derulează doar cât e necesar pentru a vedea elementul, păstrând margini comode. */
@Composable
fun KeepFocusedContentVisible(
    enabled: Boolean,
    topMargin: Dp = 0.dp,
    bottomMargin: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    val density = LocalDensity.current
    val topPx = with(density) { topMargin.toPx() }
    val bottomPx = with(density) { bottomMargin.toPx() }
    val spec = remember(topPx, bottomPx) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val safeEnd = containerSize - bottomPx
                if (offset <= topPx && offset + size >= safeEnd) return 0f
                if (offset < topPx) return offset - topPx
                return (offset + size - safeEnd).coerceAtLeast(0f)
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * Derulare pentru grile pe TV: cât timp rândul focalizat e complet vizibil între marginile de siguranță,
 * ecranul nu se mișcă; când treci pe un rând ieșit din ecran, îl aduce curat sus, ca rândurile de dedesubt să
 * se vadă întregi și nimic să nu rămână tăiat sus sub bara de meniu.
 */
@Composable
fun GridFocusScroll(enabled: Boolean, suppress: () -> Boolean = { false }, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val density = LocalDensity.current
    val topPx = with(density) { 10.dp.toPx() }
    val bottomPx = with(density) { 16.dp.toPx() }
    val spec = remember(topPx, bottomPx, suppress) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (suppress()) return 0f
                val safeEnd = containerSize - bottomPx
                if (offset >= topPx - 2f && offset + size <= safeEnd + 2f) return 0f
                if (size + topPx + bottomPx > containerSize) {
                    if (offset <= topPx && offset + size >= safeEnd) return 0f
                    return if (offset < topPx) offset - topPx else (offset + size) - safeEnd
                }
                return offset - topPx
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/** În Acasă pe TV, toate rândurile de carduri ocupă același spațiu. */
@Composable
fun Modifier.peekRow(): Modifier =
    LocalHomeRows.current?.let { height(it.slotHeight) } ?: this

/** Declanșează încărcarea următoarei pagini când utilizatorul se apropie de capătul unui rând orizontal. */
@Composable
fun InfiniteRowEffect(
    state: LazyListState,
    hasMore: Boolean,
    loading: Boolean,
    onLoadMore: () -> Unit,
    threshold: Int = 6,
) {
    if (!hasMore || loading) return
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(state, hasMore, loading) {
        snapshotFlow {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 0 && last >= total - 1 - threshold
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { currentOnLoadMore() }
    }
}

/** Declanșează încărcarea următoarei pagini când utilizatorul se apropie de capătul unei grile. */
@Composable
fun InfiniteGridEffect(
    state: LazyGridState,
    hasMore: Boolean,
    loading: Boolean,
    onLoadMore: () -> Unit,
    threshold: Int = 8,
) {
    if (!hasMore || loading) return
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(state, hasMore, loading) {
        snapshotFlow {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 0 && last >= total - 1 - threshold
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { currentOnLoadMore() }
    }
}

/** Spune copiilor (ex. etichetelor de pe postere) dacă o listă/grilă părinte se derulează activ chiar acum. */
val LocalScrollActive = staticCompositionLocalOf<() -> Boolean> { { false } }

@Composable
fun TrackScrollState(isScrolling: () -> Boolean, content: @Composable () -> Unit) {
    val parent = LocalScrollActive.current
    val currentScrolling by rememberUpdatedState(isScrolling)
    val combined = remember(parent) { { parent() || currentScrolling() } }
    CompositionLocalProvider(LocalScrollActive provides combined, content = content)
}
