package ro.ak.vodunify.ui.components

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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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

/** Calculează deplasarea pe cadru sincronizată cu lățimile animate ale cardurilor din stânga țintei. */
internal fun fixedFocusFrameScrollDelta(
    visibleOffsetPx: Float,
    dtNanos: Long,
    remainingNanos: Long,
): Float {
    if (remainingNanos <= 0L) return visibleOffsetPx
    val fraction = (dtNanos.toFloat() / remainingNanos.toFloat()).coerceIn(0f, 1f)
    return visibleOffsetPx * fraction
}

@Stable
class FixedFocusRowScope internal constructor(
    private val requesterLookup: (Int) -> FocusRequester,
    private val onItemFocused: (Int) -> Unit,
) {
    fun requester(index: Int): FocusRequester = requesterLookup(index)

    fun itemModifier(index: Int): Modifier = Modifier.onFocusChanged {
        if (it.hasFocus) onItemFocused(index)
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
    horizontalSpacing: Dp = rowSpacing(),
    topPadding: Dp = 12.dp,
    bottomPadding: Dp = 12.dp,
    resetOnBlur: Boolean = false,
    isReturningTarget: Boolean = false,
    returningIndex: Int? = null,
    requesterAt: ((Int) -> FocusRequester)? = null,
    onFocusedIndexChanged: ((Int) -> Unit)? = null,
    content: LazyListScope.(FixedFocusRowScope) -> Unit,
) {
    val spec = layoutSpec()
    val scope = rememberCoroutineScope()
    val internalRequesters = remember { HashMap<Int, FocusRequester>() }
    val currentRequesterAt by rememberUpdatedState(requesterAt)
    val currentOnFocusedIndexChanged by rememberUpdatedState(onFocusedIndexChanged)
    val currentItemCount by rememberUpdatedState(itemCount)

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

    LaunchedEffect(itemCount) {
        if (itemCount > 0) {
            if (focusedIndex >= itemCount) focusedIndex = itemCount - 1
            if (currentRequesterAt == null) {
                internalRequesters.keys.removeAll { it >= itemCount }
            }
        } else {
            focusedIndex = 0
        }
    }

    if (spec.isTv) {
        LaunchedEffect(returningIndex, itemCount) {
            val idx = returningIndex ?: return@LaunchedEffect
            if (idx in 0 until itemCount) {
                focusedIndex = idx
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
                    if (state.firstVisibleItemIndex != 0 || state.firstVisibleItemScrollOffset != 0) {
                        state.scrollToItem(0, 0)
                    }
                }
            }
        }

        LaunchedEffect(focusedIndex, rowHasFocus, itemCount) {
            if (!rowHasFocus || itemCount <= 0) return@LaunchedEffect
            val target = focusedIndex.coerceIn(0, itemCount - 1)
            if (state.firstVisibleItemIndex != target || state.firstVisibleItemScrollOffset != 0) {
                val initialVisible = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                if (initialVisible == null) {
                    state.scrollToItem(target, 0)
                } else {
                    state.scroll {
                        var startNanos = -1L
                        var prevNanos = -1L
                        while (true) {
                            val done = withFrameNanos { frameNanos ->
                                if (startNanos < 0L) {
                                    startNanos = frameNanos
                                    prevNanos = frameNanos
                                    return@withFrameNanos false
                                }
                                val dt = (frameNanos - prevNanos).coerceAtLeast(0L)
                                prevNanos = frameNanos
                                val remaining = FIXED_FOCUS_SCROLL_NANOS - (frameNanos - startNanos)
                                val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                                if (info == null || remaining <= 0L) {
                                    true
                                } else {
                                    val delta = fixedFocusFrameScrollDelta(info.offset.toFloat(), dt, remaining)
                                    if (delta != 0f) {
                                        scrollBy(delta)
                                    }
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

    val rowScope = remember(requesterFor) {
        FixedFocusRowScope(
            requesterLookup = requesterFor,
            onItemFocused = { idx ->
                if (pendingTarget[0] == idx) pendingTarget[0] = null
                focusedIndex = idx
                currentOnFocusedIndexChanged?.invoke(idx)
            },
        )
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val leadPad = spec.screenPadding
        val trailPad = if (spec.isTv) {
            fixedFocusRowTrailingPad(maxWidth, leadPad, focusedWidth)
        } else {
            spec.screenPadding
        }
        val rowModifier = if (spec.isTv) {
            Modifier
                .fillMaxWidth()
                .onFocusChanged {
                    val has = it.hasFocus
                    rowHasFocus = has
                    rowHasFocusRef[0] = has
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
            if (rowHasFocus && itemCount > 0) {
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
