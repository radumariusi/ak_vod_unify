package ro.ak.vodunify.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ro.ak.vodunify.ui.theme.FocusBorder

private val FixedFocusCardShape = RoundedCornerShape(10.dp)
private const val FIXED_FOCUS_SCROLL_NANOS = 150_000_000L

internal val LocalInFixedFocusRow = staticCompositionLocalOf { false }

internal data class FixedFocusStep(
    val targetIndex: Int?,
    val consumeEvent: Boolean,
)

/** Calculează padding-ul din dreapta astfel încât și ultimul element să poată glisa până în chenarul fix din stânga. */
internal fun fixedFocusRowTrailingPad(maxWidth: Dp, leadPad: Dp, focusedWidth: Dp): Dp =
    (maxWidth - leadPad - focusedWidth).coerceAtLeast(leadPad)

/** Calculează pasul D-pad Stânga / Dreapta cu blocare pe capătul din dreapta și ieșire la index 0 spre stânga. */
internal fun fixedFocusStep(
    currentIndex: Int,
    step: Int,
    navigableCount: Int,
): FixedFocusStep {
    if (navigableCount <= 0 || step == 0) return FixedFocusStep(null, consumeEvent = false)
    val cur = currentIndex.coerceIn(0, navigableCount - 1)
    return if (step > 0) {
        if (cur < navigableCount - 1) {
            FixedFocusStep(cur + 1, consumeEvent = true)
        } else {
            FixedFocusStep(null, consumeEvent = true)
        }
    } else {
        if (cur > 0) {
            FixedFocusStep(cur - 1, consumeEvent = true)
        } else {
            FixedFocusStep(null, consumeEvent = false)
        }
    }
}

/** Suma pixelilor pe care vecinii din stânga țintei îi mai au de pierdut până la lățimea ne-focalizată. */
internal fun fixedFocusPendingShrinkPx(
    leftNeighborSizesPx: List<Float>,
    unfocusedWidthPx: Float,
): Float = leftNeighborSizesPx.sumOf { (it - unfocusedWidthPx).coerceAtLeast(0f).toDouble() }.toFloat()

/** Variantă fără alocări pe heap pentru bucla de cadru din [FixedFocusRow]. */
internal fun fixedFocusPendingShrinkPx(
    visible: List<LazyListItemInfo>,
    targetIndex: Int,
    unfocusedWidthPx: Float,
): Float {
    var sum = 0f
    for (i in 0 until visible.size) {
        val item = visible[i]
        if (item.index < targetIndex) {
            val extra = item.size.toFloat() - unfocusedWidthPx
            if (extra > 0f) sum += extra
        }
    }
    return sum
}

/**
 * Distanța reală rămasă până când marginea stângă a țintei ajunge la x = leadPad,
 * scăzând micșorarea încă nefinalizată a vecinilor din stânga (invariantă la easing și lag).
 */
internal fun fixedFocusTrueScrollOffsetPx(
    targetOffsetPx: Float,
    leftNeighborSizesPx: List<Float>,
    unfocusedWidthPx: Float,
): Float = targetOffsetPx - fixedFocusPendingShrinkPx(leftNeighborSizesPx, unfocusedWidthPx)

/**
 * Pasul pe cadru folosind [FastOutSlowInEasing] pe distanța reală [initialTrueOffsetPx],
 * plafonat astfel încât semnul să nu se inverseze niciodată (zero recul / balans).
 */
internal fun fixedFocusEasedFrameDeltaPx(
    initialTrueOffsetPx: Float,
    currentTrueOffsetPx: Float,
    progress: Float,
): Float {
    val clampedProgress = progress.coerceIn(0f, 1f)
    val eased = FastOutSlowInEasing.transform(clampedProgress)
    val desiredRemaining = initialTrueOffsetPx * (1f - eased)
    val rawDelta = currentTrueOffsetPx - desiredRemaining
    return when {
        initialTrueOffsetPx > 0f -> rawDelta.coerceIn(0f, currentTrueOffsetPx.coerceAtLeast(0f))
        initialTrueOffsetPx < 0f -> rawDelta.coerceIn(currentTrueOffsetPx.coerceAtMost(0f), 0f)
        else -> 0f
    }
}

internal fun isFixedFocusRowAtStart(
    isTv: Boolean,
    focusedIndex: Int,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean = if (isTv) {
    focusedIndex <= 0 && firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0
} else {
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0
}

@Stable
class FixedFocusRowHandle {
    var hasFocus by mutableStateOf(false)
        internal set
    var focusedIndex by mutableIntStateOf(0)
        internal set
    var listState by mutableStateOf<LazyListState?>(null)
        internal set

    internal var isTv: Boolean = false
    internal var requestFocusAtStart: (() -> Boolean)? = null
    internal var onResetFocusedIndex: (() -> Unit)? = null

    val isHorizontallyScrolled: Boolean
        get() = listState?.let { it.firstVisibleItemIndex > 0 || it.firstVisibleItemScrollOffset > 0 } == true

    val isAtStart: Boolean
        get() {
            val st = listState
            return isFixedFocusRowAtStart(
                isTv = isTv,
                focusedIndex = focusedIndex,
                firstVisibleItemIndex = st?.firstVisibleItemIndex ?: 0,
                firstVisibleItemScrollOffset = st?.firstVisibleItemScrollOffset ?: 0,
            )
        }

    suspend fun scrollToStartAndFocus() {
        onResetFocusedIndex?.invoke()
        focusedIndex = 0
        val st = listState
        if (st != null && (st.firstVisibleItemIndex != 0 || st.firstVisibleItemScrollOffset != 0)) {
            st.scrollToItem(0, 0)
        }
        if (isTv) {
            repeat(6) {
                val currentState = listState
                if (currentState != null && (currentState.firstVisibleItemIndex != 0 || currentState.firstVisibleItemScrollOffset != 0)) {
                    currentState.scrollToItem(0, 0)
                }
                if (requestFocusAtStart?.invoke() == true) {
                    return
                }
                withFrameNanos { }
            }
        }
    }
}

@Composable
fun rememberFixedFocusRowHandle(): FixedFocusRowHandle = remember { FixedFocusRowHandle() }

/**
 * Determină dacă un card trebuie afișat în format landscape (extins) conform contractului unitar TV:
 * 1. Pe TV și când cardul poate fi extins ([canExpand] == true).
 * 2. Rândul deține focusul ([rowHasFocus] == true) sau intră din afara ecranului ([isEnteringRow] == true).
 * 3. Cardul este cel focalizat ([isFocused] == true) sau ocupă slotul activ al rândului ([isTargetSlot] == true).
 */
internal fun resolveCardLandscape(
    canExpand: Boolean,
    rowHasFocus: Boolean,
    isFocused: Boolean,
    isTargetSlot: Boolean,
    isEnteringRow: Boolean = false,
): Boolean {
    val effectiveRowHasFocus = rowHasFocus || isEnteringRow
    return canExpand && effectiveRowHasFocus && (isFocused || isTargetSlot)
}

/**
 * Lățimea țintă a cardului în funcție de starea [isLandscape].
 */
internal fun resolveCardTargetWidth(
    isLandscape: Boolean,
    cardWidth: Dp,
    posterWidth: Dp,
): Dp = if (isLandscape) cardWidth else posterWidth

/**
 * Durata animației de lățime: 0ms (fără animație intermediară) pentru rând entrant,
 * respectiv 150ms pentru tranziția între rânduri deja vizibile.
 */
internal fun resolveCardAnimationDurationMs(
    isEnteringRow: Boolean,
    normalDurationMs: Int = 150,
): Int = if (isEnteringRow) 0 else normalDurationMs

@Stable
class FixedFocusRowScope internal constructor(
    private val requesterLookup: (Int) -> FocusRequester,
    private val onItemFocused: (Int) -> Unit,
    private val getFocusedIndex: () -> Int = { 0 },
    private val getRowHasFocus: () -> Boolean = { false },
    private val getIsEntering: () -> Boolean = { false },
) {
    private val itemModifiers = HashMap<Int, Modifier>()

    fun requester(index: Int): FocusRequester = requesterLookup(index)

    val focusedIndex: Int
        get() = getFocusedIndex()

    val rowHasFocus: Boolean
        get() = getRowHasFocus()

    val isEntering: Boolean
        get() = getIsEntering()

    val isEnteringRow: Boolean
        get() = getIsEntering()

    fun isSlotActive(index: Int): Boolean = index == getFocusedIndex()

    @Composable
    fun rememberIsSlotActive(index: Int): Boolean =
        remember(this, index) { derivedStateOf { isSlotActive(index) } }.value

    fun itemModifier(index: Int): Modifier = itemModifiers.getOrPut(index) {
        Modifier.onFocusChanged {
            if (it.hasFocus) onItemFocused(index)
        }
    }

    internal fun pruneItemModifiers(maxCount: Int) {
        if (maxCount <= 0) {
            itemModifiers.clear()
        } else if (itemModifiers.isNotEmpty()) {
            itemModifiers.keys.removeAll { it >= maxCount }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private val NoOpBringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/**
 * Rând orizontal cu chenar fix de focus pe TV („trecerea prin chenar”):
 * cardul focalizat glisează sincronizat în slotul din stânga (`x = spec.screenPadding`),
 * fără double-scroll din Compose și fără overshoot când cardul vecin se micșorează.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun FixedFocusRow(
    state: LazyListState,
    itemCount: Int,
    focusedWidth: Dp,
    focusedHeight: Dp,
    modifier: Modifier = Modifier,
    unfocusedWidth: Dp = focusedWidth,
    horizontalSpacing: Dp = rowSpacing(),
    topPadding: Dp = 12.dp,
    bottomPadding: Dp = 12.dp,
    resetOnBlur: Boolean = false,
    isReturningTarget: Boolean = false,
    returningIndex: Int? = null,
    isEnteringRow: Boolean = LocalEnteringRowKey.current != null,
    requesterAt: ((Int) -> FocusRequester)? = null,
    onFocusedIndexChanged: ((Int) -> Unit)? = null,
    handle: FixedFocusRowHandle? = null,
    content: LazyListScope.(FixedFocusRowScope) -> Unit,
) {
    val spec = layoutSpec()
    val density = LocalDensity.current
    val unfocusedWidthPx = with(density) { unfocusedWidth.toPx() }
    val scope = rememberCoroutineScope()
    val internalRequesters = remember { HashMap<Int, FocusRequester>() }
    val currentRequesterAt by rememberUpdatedState(requesterAt)
    val currentOnFocusedIndexChanged by rememberUpdatedState(onFocusedIndexChanged)
    val currentItemCount by rememberUpdatedState(itemCount)
    val currentIsEnteringRow by rememberUpdatedState(isEnteringRow)
    val currentIsReturningTarget by rememberUpdatedState(isReturningTarget)

    val requesterFor = remember {
        { index: Int ->
            currentRequesterAt?.invoke(index) ?: internalRequesters.getOrPut(index) { FocusRequester() }
        }
    }

    var focusedIndex by remember { mutableIntStateOf(0) }
    var rowHasFocus by remember { mutableStateOf(false) }
    val rowHasFocusRef = remember { booleanArrayOf(false) }
    val pendingTarget = remember { arrayOfNulls<Int>(1) }
    val keyScrollJob = remember { arrayOfNulls<Job>(1) }

    val rowScope = remember(requesterFor, handle) {
        FixedFocusRowScope(
            requesterLookup = requesterFor,
            onItemFocused = { idx ->
                if (pendingTarget[0] == idx) pendingTarget[0] = null
                focusedIndex = idx
                handle?.focusedIndex = idx
                currentOnFocusedIndexChanged?.invoke(idx)
            },
            getFocusedIndex = { focusedIndex },
            getRowHasFocus = { rowHasFocus },
            getIsEntering = { currentIsEnteringRow || (currentIsReturningTarget && !rowHasFocus) },
        )
    }

    if (handle != null) {
        val resetFocusedIndexAction = remember(handle, state) {
            {
                pendingTarget[0] = null
                keyScrollJob[0]?.cancel()
                focusedIndex = 0
            }
        }
        val requestFocusAtStartAction = remember(handle, state) {
            {
                val count = currentItemCount
                if (count > 0 && state.layoutInfo.visibleItemsInfo.any { it.index == 0 }) {
                    runCatching {
                        requesterFor(0).requestFocus()
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
            }
        }
        SideEffect {
            handle.listState = state
            handle.isTv = spec.isTv
            handle.hasFocus = rowHasFocus
            handle.focusedIndex = focusedIndex
            handle.onResetFocusedIndex = resetFocusedIndexAction
            handle.requestFocusAtStart = requestFocusAtStartAction
        }
        DisposableEffect(handle, state) {
            onDispose {
                if (handle.listState === state) {
                    handle.hasFocus = false
                    handle.listState = null
                    handle.requestFocusAtStart = null
                    handle.onResetFocusedIndex = null
                }
            }
        }
    }

    LaunchedEffect(itemCount) {
        rowScope.pruneItemModifiers(itemCount)
        if (itemCount > 0) {
            if (focusedIndex >= itemCount) {
                focusedIndex = itemCount - 1
                handle?.focusedIndex = focusedIndex
            }
            if (currentRequesterAt == null) {
                internalRequesters.keys.removeAll { it >= itemCount }
            }
        } else {
            focusedIndex = 0
            handle?.focusedIndex = 0
        }
    }

    if (spec.isTv) {
        LaunchedEffect(returningIndex, itemCount) {
            val idx = returningIndex ?: return@LaunchedEffect
            if (idx in 0 until itemCount) {
                focusedIndex = idx
                handle?.focusedIndex = idx
                if (state.firstVisibleItemIndex != idx || state.firstVisibleItemScrollOffset != 0) {
                    state.scrollToItem(idx, 0)
                }
            }
        }

        LaunchedEffect(rowHasFocus) {
            if (!rowHasFocus) {
                pendingTarget[0] = null
                keyScrollJob[0]?.cancel()
            }
        }

        if (resetOnBlur) {
            LaunchedEffect(rowHasFocus, isReturningTarget) {
                if (!rowHasFocus && !isReturningTarget) {
                    focusedIndex = 0
                    handle?.focusedIndex = 0
                    if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) {
                        state.scrollToItem(0, 0)
                    }
                }
            }
        }

        LaunchedEffect(focusedIndex, rowHasFocus, itemCount, unfocusedWidthPx) {
            if (!rowHasFocus || itemCount <= 0) return@LaunchedEffect
            val target = focusedIndex.coerceIn(0, itemCount - 1)
            if (state.firstVisibleItemIndex != target || state.firstVisibleItemScrollOffset != 0) {
                val initialVisible = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                if (initialVisible == null) {
                    state.scrollToItem(target, 0)
                } else {
                    state.scroll {
                        var startNanos = -1L
                        var initialTrue = 0f
                        var extraFrames = 0
                        while (true) {
                            val done = withFrameNanos { frameNanos ->
                                val visible = state.layoutInfo.visibleItemsInfo
                                var info: LazyListItemInfo? = null
                                for (i in 0 until visible.size) {
                                    val candidate = visible[i]
                                    if (candidate.index == target) {
                                        info = candidate
                                        break
                                    }
                                }
                                if (info == null) return@withFrameNanos true
                                val pendingShrink = fixedFocusPendingShrinkPx(visible, target, unfocusedWidthPx)
                                val currentTrue = info.offset.toFloat() - pendingShrink
                                if (startNanos < 0L) {
                                    startNanos = frameNanos
                                    initialTrue = currentTrue
                                    if (abs(initialTrue) < 0.5f && pendingShrink <= 0.5f) {
                                        return@withFrameNanos true
                                    }
                                    return@withFrameNanos false
                                }
                                val progress = ((frameNanos - startNanos).toFloat() / FIXED_FOCUS_SCROLL_NANOS)
                                    .coerceIn(0f, 1f)
                                val delta = fixedFocusEasedFrameDeltaPx(initialTrue, currentTrue, progress)
                                if (delta != 0f) {
                                    scrollBy(delta)
                                }
                                if (progress >= 1f) {
                                    if (pendingShrink <= 0.5f || extraFrames >= 4) {
                                        true
                                    } else {
                                        extraFrames++
                                        false
                                    }
                                } else {
                                    false
                                }
                            }
                            if (done) break
                        }
                    }
                    if (state.firstVisibleItemIndex != target || state.firstVisibleItemScrollOffset != 0) {
                        state.scrollToItem(target, 0)
                    }
                }
            }
            // Re-aliniază dacă lățimea cardului focalizat (animateDpAsState) mai crește 1–2 cadre după scroll.
            snapshotFlow {
                if (state.isScrollInProgress) null
                else state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.let { it.offset to it.size }
            }
                .distinctUntilChanged()
                .collect { statePair ->
                    val offset = statePair?.first ?: return@collect
                    if (offset != 0) {
                        state.scrollToItem(target, 0)
                    }
                }
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val leadPad = spec.screenPadding
        val trailPad = if (spec.isTv) {
            fixedFocusRowTrailingPad(maxWidth, leadPad, focusedWidth)
        } else {
            spec.screenPadding
        }
        val rowModifier = remember(spec.isTv, state, scope, handle, requesterFor) {
            if (spec.isTv) {
                Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        val has = it.hasFocus
                        rowHasFocus = has
                        rowHasFocusRef[0] = has
                        handle?.hasFocus = has
                    }
                    .focusProperties {
                        enter = {
                            val count = currentItemCount
                            if (count <= 0) {
                                FocusRequester.Default
                            } else {
                                val idx = focusedIndex.coerceIn(0, count - 1)
                                val isVisible = state.layoutInfo.visibleItemsInfo.any { it.index == idx }
                                if (isVisible) requesterFor(idx) else FocusRequester.Default
                            }
                        }
                    }
                    .focusGroup()
                    .onPreviewKeyEvent { e ->
                        val count = currentItemCount
                        if (e.type != KeyEventType.KeyDown || count <= 0) return@onPreviewKeyEvent false
                        val step = when (e.key) {
                            Key.DirectionRight -> 1
                            Key.DirectionLeft -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        val base = pendingTarget[0] ?: focusedIndex
                        val decision = fixedFocusStep(base, step, count)
                        val next = decision.targetIndex ?: return@onPreviewKeyEvent decision.consumeEvent
                        val req = requesterFor(next)
                        val isVisible = state.layoutInfo.visibleItemsInfo.any { it.index == next }
                        val focusedNow = if (isVisible) {
                            runCatching {
                                req.requestFocus()
                                true
                            }.getOrDefault(false)
                        } else {
                            false
                        }
                        keyScrollJob[0]?.cancel()
                        if (focusedNow) {
                            pendingTarget[0] = null
                            focusedIndex = next
                            handle?.focusedIndex = next
                        } else {
                            pendingTarget[0] = next
                            keyScrollJob[0] = scope.launch {
                                try {
                                    if (!rowHasFocusRef[0]) return@launch
                                    state.scrollToItem(next, 0)
                                    repeat(6) {
                                        withFrameNanos { }
                                        if (!rowHasFocusRef[0]) return@launch
                                        val ok = runCatching {
                                            req.requestFocus()
                                            true
                                        }.getOrDefault(false)
                                        if (ok) {
                                            focusedIndex = next
                                            handle?.focusedIndex = next
                                            return@launch
                                        }
                                    }
                                } finally {
                                    if (pendingTarget[0] == next) pendingTarget[0] = null
                                }
                            }
                        }
                        true
                    }
            } else {
                Modifier.fillMaxWidth()
            }
        }

        val renderLazyRow: @Composable () -> Unit = {
            TrackScrollState({ state.isScrollInProgress }) {
                CompositionLocalProvider(LocalInFixedFocusRow provides spec.isTv) {
                    LazyRow(
                        state = state,
                        modifier = rowModifier,
                        contentPadding = PaddingValues(
                            start = leadPad,
                            top = topPadding,
                            end = trailPad,
                            bottom = bottomPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                    ) {
                        content(rowScope)
                    }
                }
            }
        }

        if (spec.isTv) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoOpBringIntoViewSpec) {
                renderLazyRow()
            }
            val showBorder = (rowHasFocus || isEnteringRow || (isReturningTarget && !rowHasFocus)) && itemCount > 0
            if (showBorder) {
                Box(
                    Modifier
                        .padding(start = leadPad, top = topPadding)
                        .size(focusedWidth, focusedHeight)
                        .border(FocusBorderWidth, FocusBorder, FixedFocusCardShape),
                )
            }
        } else {
            DefaultScroll {
                renderLazyRow()
            }
        }
    }
}
