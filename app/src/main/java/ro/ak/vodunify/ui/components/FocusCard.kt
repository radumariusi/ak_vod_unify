package ro.ak.vodunify.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import ro.ak.vodunify.ui.theme.FocusBorder

/** Mărirea cardurilor la focus: vizibilă pe TV, în spațiul dedicat dintre carduri. */
const val CARD_FOCUS_SCALE = 1.10f

/** Grosimea conturului de focus: vizibil de la 3 m pe orice poster sau fundal. */
val FocusBorderWidth = 3.dp

private val DefaultCardShape = RoundedCornerShape(10.dp)

/**
 * Card care funcționează și cu D-pad (focus vizibil: mărire pe GPU + contur alb) și cu touch (tap).
 * [restoreKey]: cheia cardului; la întoarcerea dintr-o fișă deschisă de pe acest card, focusul revine aici.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FocusCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = DefaultCardShape,
    restoreKey: String? = null,
    onFocused: (() -> Unit)? = null,
    focusScale: Float = CARD_FOCUS_SCALE,
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    /** Apăsare lungă (ex. meniul rapid al titlului); null = doar apăsare. */
    onLongClick: (() -> Unit)? = null,
    /** Scurtătură de redare directă (tasta Play / PlayPause de pe telecomandă). */
    onPlay: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focusedState = remember { mutableStateOf(false) }
    val scaleState = remember { FocusScaleState() }
    val scope = rememberCoroutineScope()
    val restore = LocalFocusRestore.current
    val entry = focusEntryId()
    val homeRow = LocalHomeRowKey.current
    val isTv = layoutSpec().isTv
    val drawBorder = showFocusBorder && !LocalInFixedFocusRow.current
    val position by remember(restore, entry, restoreKey, homeRow) {
        derivedStateOf {
            restore.pending?.takeIf { it.entry == entry && it.cardKey == restoreKey && it.homeRow == homeRow }
        }
    }
    if (isTv && position != null) {
        LaunchedEffect(position) {
            val target = position ?: return@LaunchedEffect
            repeat(4) {
                withFrameNanos { }
                if (focusedState.value) {
                    restore.consume(target)
                    return@LaunchedEffect
                }
                runCatching { focusRequester.requestFocus() }
            }
        }
    }
    val rememberFocus = {
        if (restoreKey != null && entry != null && isTv) restore.remember(entry, restoreKey, homeRow)
    }
    val click: () -> Unit = {
        rememberFocus()
        onClick()
    }
    val cardModifier = modifier
        .focusCardLayer(scaleState, focusScale, shape)
        .focusRequester(focusRequester)
        .onFocusChanged { state ->
            val isFocused = state.isFocused
            if (focusedState.value != isFocused) {
                focusedState.value = isFocused
                scaleState.update(isFocused, focusScale, scope, instant = isTv)
            }
            if (isFocused) {
                position?.let(restore::consume)
                if (restore.pending?.entry != entry) rememberFocus()
                onFocused?.invoke()
            }
        }
    val borderModifier = if (!drawBorder) {
        Modifier
    } else {
        Modifier.drawWithCache {
            val stroke = FocusBorderWidth.toPx()
            val half = stroke / 2f
            val corner = if (shape is CornerBasedShape) (shape.topStart.toPx(size, this) - half).coerceAtLeast(0f) else 0f
            val cornerRadius = CornerRadius(corner, corner)
            val strokeStyle = Stroke(width = stroke)
            val outline = if (shape is CornerBasedShape) null else shape.createOutline(size, layoutDirection, this)
            onDrawWithContent {
                drawContent()
                if (focusedState.value) {
                    if (outline == null) {
                        drawRoundRect(
                            color = FocusBorder,
                            topLeft = Offset(half, half),
                            size = Size(size.width - stroke, size.height - stroke),
                            cornerRadius = cornerRadius,
                            style = strokeStyle,
                        )
                    } else {
                        drawOutline(
                            outline = outline,
                            color = FocusBorder,
                            style = strokeStyle,
                        )
                    }
                }
            }
        }
    }
    val currentClick by rememberUpdatedState(click)
    val currentPlay by rememberUpdatedState(
        onPlay?.let { play ->
            {
                rememberFocus()
                play()
            }
        },
    )
    if (onLongClick == null && onPlay == null) {
        Box(
            modifier = cardModifier
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = click,
                )
                .then(borderModifier),
            propagateMinConstraints = true,
        ) {
            content()
        }
        return
    }
    if (onLongClick == null) {
        Box(
            modifier = cardModifier
                .onPreviewKeyEvent { e ->
                    val (action, _) = resolveFocusCardPreviewKey(
                        key = e.key,
                        type = e.type,
                        repeatCount = e.nativeKeyEvent.repeatCount,
                        hasLongClick = false,
                        hasPlay = currentPlay != null,
                        longAlreadyFired = false,
                    )
                    if (action == FocusCardKeyAction.PLAY) {
                        currentPlay?.invoke()
                        true
                    } else {
                        false
                    }
                }
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = click,
                )
                .then(borderModifier),
            propagateMinConstraints = true,
        ) {
            content()
        }
        return
    }
    // Cu apăsare lungă: tap / ținut apăsat pe telefon, OK / OK ținut apăsat / Menu / Info / Play pe telecomandă.
    val currentLong by rememberUpdatedState {
        rememberFocus()
        onLongClick()
    }
    var longFired by remember { mutableStateOf(false) }
    Box(
        modifier = cardModifier
            .onPreviewKeyEvent { e ->
                val (action, nextLongFired) = resolveFocusCardPreviewKey(
                    key = e.key,
                    type = e.type,
                    repeatCount = e.nativeKeyEvent.repeatCount,
                    hasLongClick = true,
                    hasPlay = currentPlay != null,
                    longAlreadyFired = longFired,
                )
                longFired = nextLongFired
                when (action) {
                    FocusCardKeyAction.NONE -> false
                    FocusCardKeyAction.CONSUME_ONLY -> true
                    FocusCardKeyAction.CLICK -> {
                        currentClick()
                        true
                    }
                    FocusCardKeyAction.LONG_CLICK -> {
                        currentLong()
                        true
                    }
                    FocusCardKeyAction.PLAY -> {
                        currentPlay?.invoke()
                        true
                    }
                }
            }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = { currentClick() },
                onLongClick = { currentLong() },
            )
            .then(borderModifier),
        propagateMinConstraints = true,
    ) {
        content()
    }
}

internal enum class FocusCardKeyAction {
    NONE,
    CONSUME_ONLY,
    CLICK,
    LONG_CLICK,
    PLAY,
}

internal fun resolveFocusCardPreviewKey(
    key: Key,
    type: KeyEventType,
    repeatCount: Int,
    hasLongClick: Boolean,
    hasPlay: Boolean,
    longAlreadyFired: Boolean,
): Pair<FocusCardKeyAction, Boolean> {
    if (type == KeyEventType.KeyDown && repeatCount == 0) {
        if (hasLongClick && (key == Key.Menu || key == Key.Info)) {
            return FocusCardKeyAction.LONG_CLICK to longAlreadyFired
        }
        if (hasPlay && (key == Key.MediaPlay || key == Key.MediaPlayPause)) {
            return FocusCardKeyAction.PLAY to longAlreadyFired
        }
    }
    if (!hasLongClick) return FocusCardKeyAction.NONE to longAlreadyFired
    if (key != Key.DirectionCenter && key != Key.Enter && key != Key.NumPadEnter) {
        return FocusCardKeyAction.NONE to longAlreadyFired
    }
    return when (type) {
        KeyEventType.KeyDown -> {
            if (repeatCount > 0 && !longAlreadyFired) {
                FocusCardKeyAction.LONG_CLICK to true
            } else {
                FocusCardKeyAction.CONSUME_ONLY to longAlreadyFired
            }
        }
        KeyEventType.KeyUp -> {
            val action = if (!longAlreadyFired) FocusCardKeyAction.CLICK else FocusCardKeyAction.CONSUME_ONLY
            action to false
        }
        else -> FocusCardKeyAction.NONE to longAlreadyFired
    }
}

/** Starea animației de scalare la focus: un singur state observabil, fără corutine inactive sau desincronizări la citirea inițială. */
@Stable
internal class FocusScaleState {
    private val _scale = mutableFloatStateOf(1f)
    private var targetScaleValue: Float = 1f
    private var job: Job? = null

    val currentScale: Float
        get() = _scale.floatValue

    fun update(focused: Boolean, targetScale: Float, scope: CoroutineScope, instant: Boolean = false) {
        if (targetScale == 1f) return
        val target = if (focused) targetScale else 1f
        if (instant) {
            job?.cancel()
            job = null
            targetScaleValue = target
            if (_scale.floatValue != target) _scale.floatValue = target
            return
        }
        if (targetScaleValue == target && (job?.isActive == true || _scale.floatValue == target)) return
        targetScaleValue = target
        job?.cancel()
        job = scope.launch {
            animate(
                initialValue = _scale.floatValue,
                targetValue = target,
                animationSpec = tween(durationMillis = 80, easing = FastOutSlowInEasing),
            ) { value, _ ->
                _scale.floatValue = value
            }
        }
    }
}

/** Combină scalarea și decuparea într-un singur RenderNode (în locul a două straturi: Surface + graphicsLayer). */
internal fun Modifier.focusCardLayer(state: FocusScaleState, focusScale: Float, shape: Shape): Modifier =
    graphicsLayer {
        if (focusScale != 1f) {
            val s = state.currentScale
            scaleX = s
            scaleY = s
        }
        this.shape = shape
        clip = true
    }

/** Atașează constant transformarea de scalare (fără reallocare de modificatori și fără layer offscreen când scalarea e 1f). */
internal fun Modifier.focusScaleTransform(state: FocusScaleState, focusScale: Float): Modifier =
    if (focusScale == 1f) {
        this
    } else {
        graphicsLayer {
            val s = state.currentScale
            scaleX = s
            scaleY = s
        }
    }
