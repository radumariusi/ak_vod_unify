package ro.ak.vodunify.ui.calendar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FixedFocusRowHandle
import ro.ak.vodunify.ui.components.LocalFocusRestore
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.LocalInFixedFocusRow
import ro.ak.vodunify.ui.components.PosterLabel
import ro.ak.vodunify.ui.components.PosterBottomRow
import ro.ak.vodunify.ui.components.PosterRatingChips
import ro.ak.vodunify.ui.components.ViewingStatusBadge
import ro.ak.vodunify.ui.components.FocusBorderWidth
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.PrefetchRowImages
import ro.ak.vodunify.ui.components.focusEntryId
import ro.ak.vodunify.ui.components.rememberRestoringRowState
import ro.ak.vodunify.ui.theme.FocusBorder
import ro.ak.vodunify.ui.components.AppIconBadge
import ro.ak.vodunify.ui.components.CinemaBadges
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import ro.ak.vodunify.ui.components.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import ro.ak.vodunify.core.calendar.format.dayLabel
import ro.ak.vodunify.core.calendar.time.RomaniaTime
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.animatedWidth
import ro.ak.vodunify.ui.components.DefaultScroll
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.CARD_FOCUS_SCALE
import ro.ak.vodunify.ui.components.FocusScaleState
import ro.ak.vodunify.ui.components.focusCardLayer
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.components.tvHomeRowHeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.prefs.UiPrefs
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Instant
import java.time.temporal.TemporalAdjusters

private val confirmKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)
private val PressableCardShape = RoundedCornerShape(10.dp)

internal enum class PressableCardKeyAction {
    NONE,
    CONSUME_ONLY,
    CLICK,
    LONG_CLICK,
    MENU,
    PLAY,
}

internal fun resolvePressableCardKey(
    key: Key,
    type: KeyEventType,
    repeatCount: Int,
    nativeFlags: Int,
    hasMenu: Boolean,
    hasPlay: Boolean,
    longAlreadyFired: Boolean,
): Pair<PressableCardKeyAction, Boolean> {
    if (type == KeyEventType.KeyDown && repeatCount == 0) {
        if (key == Key.Menu || key == Key.Info) {
            return (if (hasMenu) PressableCardKeyAction.MENU else PressableCardKeyAction.LONG_CLICK) to longAlreadyFired
        }
        if (hasPlay && (key == Key.MediaPlay || key == Key.MediaPlayPause)) {
            return PressableCardKeyAction.PLAY to longAlreadyFired
        }
    }
    if (key !in confirmKeys) return PressableCardKeyAction.NONE to longAlreadyFired
    return when (type) {
        KeyEventType.KeyDown -> {
            if (repeatCount > 0 && !longAlreadyFired) {
                PressableCardKeyAction.LONG_CLICK to true
            } else {
                PressableCardKeyAction.CONSUME_ONLY to longAlreadyFired
            }
        }
        KeyEventType.KeyUp -> {
            val wasLong = longAlreadyFired || (nativeFlags and AndroidKeyEvent.FLAG_CANCELED_LONG_PRESS) != 0
            val action = if (!wasLong) PressableCardKeyAction.CLICK else PressableCardKeyAction.CONSUME_ONLY
            action to false
        }
        else -> PressableCardKeyAction.NONE to longAlreadyFired
    }
}

internal fun selectCalendarPlayTarget(item: CalendarItem): CalendarItem =
    if (item.episodeMembers.isNotEmpty()) {
        item.episodeMembers.firstOrNull { !it.watched } ?: item.episodeMembers.first()
    } else {
        item
    }

/**
 * Card cu apăsare și apăsare lungă, atât pe telefon (tap / ținut apăsat) cât și pe TV
 * (OK / OK ținut apăsat pe telecomandă). Focus vizibil: scalare + contur alb.
 */
@Composable
fun PressableCard(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusScale: Float = CARD_FOCUS_SCALE,
    restoreKey: String? = null,
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    onPlay: (() -> Unit)? = null,
    onMenu: (() -> Unit)? = null,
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
    val currentClick by rememberUpdatedState(onClick)
    val currentLongClick by rememberUpdatedState(onLongClick)
    val currentPlay by rememberUpdatedState(
        onPlay?.let { play ->
            {
                rememberFocus()
                play()
            }
        },
    )
    val currentMenu by rememberUpdatedState(
        onMenu?.let { menu ->
            {
                rememberFocus()
                menu()
            }
        },
    )
    val click: () -> Unit = {
        rememberFocus()
        currentClick()
    }
    val longClick: () -> Unit = {
        rememberFocus()
        currentLongClick()
    }
    var longFired by remember { mutableStateOf(false) }
    val corner = 10.dp
    Box(
        modifier = modifier
            .focusCardLayer(scaleState, focusScale, PressableCardShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .focusRequester(focusRequester)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick { click(); true }
                onLongClick { longClick(); true }
            }
            .onPreviewKeyEvent { e ->
                val (action, nextLongFired) = resolvePressableCardKey(
                    key = e.key,
                    type = e.type,
                    repeatCount = e.nativeKeyEvent.repeatCount,
                    nativeFlags = e.nativeKeyEvent.flags,
                    hasMenu = currentMenu != null,
                    hasPlay = currentPlay != null,
                    longAlreadyFired = longFired,
                )
                longFired = nextLongFired
                when (action) {
                    PressableCardKeyAction.NONE -> false
                    PressableCardKeyAction.CONSUME_ONLY -> true
                    PressableCardKeyAction.CLICK -> {
                        click()
                        true
                    }
                    PressableCardKeyAction.LONG_CLICK -> {
                        longClick()
                        true
                    }
                    PressableCardKeyAction.MENU -> {
                        currentMenu?.invoke()
                        true
                    }
                    PressableCardKeyAction.PLAY -> {
                        currentPlay?.invoke()
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { click() }, onLongPress = { longClick() })
            }
            .onFocusChanged {
                val isFocused = it.isFocused
                if (focusedState.value != isFocused) {
                    focusedState.value = isFocused
                    scaleState.update(isFocused, focusScale, scope, instant = isTv)
                }
                if (isFocused) {
                    position?.let(restore::consume)
                    if (restore.pending?.entry != entry) rememberFocus()
                }
            }
            .focusable(interactionSource = interaction),
        propagateMinConstraints = true,
    ) {
        val borderModifier = if (!drawBorder) {
            Modifier
        } else {
            Modifier.drawWithContent {
                drawContent()
                if (focusedState.value) {
                    val stroke = FocusBorderWidth.toPx()
                    val half = stroke / 2f
                    val radius = (corner.toPx() - half).coerceAtLeast(0f)
                    drawRoundRect(
                        color = FocusBorder,
                        topLeft = Offset(half, half),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius(radius, radius),
                        style = Stroke(width = stroke),
                    )
                }
            }
        }
        Box(
            borderModifier,
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}

/** Siglele de pe postere (pachetele aplicațiilor instalate), date de ecranul Calendar. */
val LocalCalendarIcons = staticCompositionLocalOf { CalendarIcons() }
internal val LocalCalendarRowHandles = staticCompositionLocalOf<SnapshotStateMap<String, FixedFocusRowHandle>?> { null }
private val DefaultCalendarNowState = mutableStateOf(Instant.now())
internal val LocalCalendarNow = staticCompositionLocalOf<State<Instant>> { DefaultCalendarNowState }

/**
 * Sus sunt notele și ora primei apariții sau starea vizionării. Jos sunt sigla și episodul sau tipul lansării.
 */
@Composable
internal fun Poster(
    item: CalendarItem,
    modifier: Modifier,
    dimmed: Boolean = false,
    expanded: Boolean = false,
    description: String? = null,
) {
    val spec = layoutSpec()
    val backdropImage = remember(item.backdropUrl, item.posterUrl) {
        item.backdropUrl?.replace("/w1280/", "/w780/") ?: item.posterUrl
    }
    val imageUrl = if (expanded) backdropImage else item.posterUrl
    val targetSize = if (expanded) {
        spec.cardWidth to spec.cardHeight
    } else {
        spec.posterWidth to spec.posterHeight
    }
    Box(
        modifier.then(
            if (description != null) Modifier.clearAndSetSemantics { contentDescription = description } else Modifier,
        ),
    ) {
        NetworkImage(
            imageUrl,
            null,
            Modifier.fillMaxSize(),
            fallbackText = item.title,
            targetSize = targetSize,
        )
        if (dimmed) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(alpha = 0.45f)))
        }
        CalendarPosterHeader(item, Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(4.dp))
        // Jos, ca pe toate posterele: sigla (aplicația ta sau cinema RO / SUA) lângă episod sau tip.
        PosterBottomRow(Modifier.align(Alignment.BottomStart).padding(4.dp), label = item.posterLabel) {
            CalendarPlatformBadge(item, includeDefaultPlayer = true)
        }
    }
}

@Composable
internal fun CalendarPlatformBadge(item: CalendarItem, includeDefaultPlayer: Boolean = false) {
    val icons = LocalCalendarIcons.current
    if (item.cinemaRegions.isNotEmpty()) {
        CinemaBadges(item.cinemaRegions)
    } else {
        val pkg = item.watchAppId?.let { icons.apps[it] } ?: icons.player.takeIf { includeDefaultPlayer }
        pkg?.let { AppIconBadge(it) }
    }
}

@Composable
internal fun CalendarRatings(item: CalendarItem) {
    val episode = item.episode
    val movie = item.movie
    val tmdb = episode?.tmdbRating?.takeIf { episode.tmdbVotes > 0 }
        ?: movie?.tmdbRating?.takeIf { movie.tmdbVotes > 0 }
    PosterRatingChips(tmdb, episode?.imdb?.rating ?: movie?.imdb?.rating)
}

@Composable
private fun CalendarPosterHeader(item: CalendarItem, modifier: Modifier = Modifier) {
    val now = LocalCalendarNow.current.value
    val time = item.upcomingPosterTime(now)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            CalendarRatings(item)
        }
        if (time.isNotEmpty()) PosterLabel(time)
        if (item.watched || item.inProgress) ViewingStatusBadge(watched = item.watched)
    }
}

/** Aceeași interacțiune cu posterele pe Zi, Săptămână și Următoare. */
@Composable
internal fun CalendarPosterCard(
    item: CalendarItem,
    restoreKey: String,
    onFocus: (CalendarItem) -> Unit,
    onOpen: (CalendarItem) -> Unit,
    onLongClick: (CalendarItem) -> Unit,
    modifier: Modifier = Modifier,
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    isTargetSlot: Boolean = false,
    rowHasFocus: Boolean? = null,
    isEnteringRow: Boolean = false,
    onPlay: ((CalendarItem) -> Unit)? = null,
    onMenu: ((CalendarItem) -> Unit)? = null,
) {
    val spec = layoutSpec()
    val canExpand = spec.isTv
    var isFocused by remember { mutableStateOf(false) }
    val effectiveRowHasFocus = (rowHasFocus ?: isFocused) || isEnteringRow
    val expanded = canExpand && effectiveRowHasFocus && (isFocused || isTargetSlot)
    val widthState = animateDpAsState(
        targetValue = if (expanded) spec.cardWidth else spec.posterWidth,
        animationSpec = if (isEnteringRow) snap() else tween(150),
        label = "calendarPosterWidth",
    )
    val cardModifier = if (spec.isTv) {
        modifier
            .height(spec.posterHeight)
            .animatedWidth(widthState)
            .onFocusChanged {
                isFocused = it.hasFocus
                if (it.isFocused) onFocus(item)
            }
    } else {
        modifier
            .size(spec.posterWidth, spec.posterHeight)
            .onFocusChanged {
                isFocused = it.hasFocus
                if (it.isFocused) onFocus(item)
            }
    }
    PressableCard(
        onClick = {
            onFocus(item)
            onOpen(item)
        },
        onLongClick = {
            onFocus(item)
            onLongClick(item)
        },
        onPlay = onPlay?.let { play ->
            {
                onFocus(item)
                play(selectCalendarPlayTarget(item))
            }
        },
        onMenu = onMenu?.let { menu ->
            {
                onFocus(item)
                menu(item)
            }
        },
        focusScale = if (spec.isTv) 1f else CARD_FOCUS_SCALE,
        restoreKey = restoreKey,
        showFocusBorder = showFocusBorder,
        focusRequester = focusRequester,
        modifier = cardModifier,
    ) {
        Poster(
            item,
            Modifier.fillMaxSize(),
            dimmed = !item.passed,
            expanded = expanded,
            description = "${item.title}, ${item.subtitle}, ${item.time}, ${item.where}",
        )
    }
}

/** Vederea pe săptămână: o zi pe rând, postere în rând orizontal. */
@Composable
internal fun CalendarPosterRow(
    entries: List<CalendarItem>,
    rowKey: String,
    actions: CalendarItemActions,
    onFocus: (CalendarItem) -> Unit,
    onLongClick: (CalendarItem) -> Unit,
    onMenu: ((CalendarItem) -> Unit)? = null,
    state: LazyListState = rememberRestoringRowState(rowKey, entries) { it.key },
    handle: FixedFocusRowHandle? = null,
) {
    val spec = layoutSpec()
    val returning = returningFocus()
    val homeRow = LocalHomeRowKey.current
    val returningIndex = remember(returning, homeRow, rowKey, entries) {
        val target = returning?.takeIf { it.homeRow == homeRow }?.cardKey
            ?.takeIf { it.startsWith("$rowKey|") }
            ?.removePrefix("$rowKey|")
            ?: return@remember null
        entries.indexOfFirst { it.key == target }.takeIf { it >= 0 }
    }
    val registry = LocalCalendarRowHandles.current
    val resolvedHandle = handle ?: remember(rowKey) { FixedFocusRowHandle() }
    if (registry != null) {
        DisposableEffect(registry, rowKey, resolvedHandle) {
            registry[rowKey] = resolvedHandle
            onDispose { registry.remove(rowKey, resolvedHandle) }
        }
    }
    PrefetchRowImages(state, entries.size, spec.posterWidth, spec.posterHeight) { entries.getOrNull(it)?.posterUrl }
    FixedFocusRow(
        state = state,
        itemCount = entries.size,
        focusedWidth = spec.cardWidth,
        focusedHeight = spec.cardHeight,
        unfocusedWidth = spec.posterWidth,
        horizontalSpacing = rowSpacing(),
        topPadding = 12.dp,
        bottomPadding = 12.dp,
        isReturningTarget = returningIndex != null,
        returningIndex = returningIndex,
        handle = resolvedHandle,
    ) { row ->
        itemsIndexed(entries, key = { _, it -> it.key }, contentType = { _, _ -> "calendar_poster" }) { index, item ->
            CalendarPosterCard(
                item = item,
                restoreKey = "$rowKey|${item.key}",
                onFocus = onFocus,
                onOpen = actions.open,
                onLongClick = onLongClick,
                onPlay = actions.play,
                onMenu = onMenu,
                showFocusBorder = false,
                focusRequester = row.requester(index),
                modifier = row.itemModifier(index),
                isTargetSlot = row.rememberIsSlotActive(index),
                rowHasFocus = row.rowHasFocus,
                isEnteringRow = row.isEntering,
            )
        }
    }
}

@Composable
internal fun WeekList(
    days: List<LocalDate>,
    items: List<CalendarItem>,
    listState: LazyListState,
    noun: String,
    actions: CalendarItemActions,
    onFocus: (CalendarItem) -> Unit,
    skipEmpty: Boolean = false,
) {
    val spec = layoutSpec()
    val byDay = remember(items) { items.groupBy { it.date } }
    val shownDays = remember(days, byDay, skipEmpty) { if (skipEmpty) days.filter { it in byDay } else days }
    val keys = remember(shownDays, byDay) { shownDays.map { day -> "calendar-week|$day".takeIf { day in byDay } } }
    val slot = tvHomeRowHeight(spec)
    val scope = rememberCoroutineScope()
    val currentShownDays by rememberUpdatedState(shownDays)
    val currentByDay by rememberUpdatedState(byDay)
    val rows = remember(slot, listState, scope) {
        HomeRows(
            slotHeight = slot,
            state = listState,
            scope = scope,
            rowHeightAt = { idx ->
                if (currentShownDays.getOrNull(idx) in currentByDay) slot else 40.dp
            },
        )
    }
    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf<CalendarItem?>(null) }

    val returning = returningFocus()
    val returnRow = returning?.homeRow ?: returning?.cardKey?.substringBeforeLast('|')
    val returnIndex = keys.indexOf(returnRow).takeIf { returnRow != null }
    LaunchedEffect(returning, returnIndex) {
        if (returnIndex != null && returnIndex >= 0) {
            val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == returnIndex }
            if (!visible || (spec.isTv && (listState.firstVisibleItemIndex != returnIndex ||
                        listState.firstVisibleItemScrollOffset != 0))) listState.scrollToItem(returnIndex)
        }
    }

    FixedRowsScroll(spec.isTv) {
        CompositionLocalProvider(LocalHomeRows provides rows.takeIf { spec.isTv }) {
            TrackScrollState({ listState.isScrollInProgress }) {
                LazyColumn(
                    state = listState,
                verticalArrangement = Arrangement.spacedBy(if (spec.isTv) 0.dp else 8.dp),
                contentPadding = if (spec.isTv) PaddingValues(bottom = slot) else PaddingValues(vertical = 8.dp),
                modifier = (if (spec.isTv) Modifier.fillMaxWidth().height(slot) else Modifier.fillMaxSize()).clipToBounds()
                    .onPreviewKeyEvent { spec.isTv && rows.move(it, keys, animate) },
            ) {
                itemsIndexed(
                    shownDays,
                    key = { _, day -> "calendar-week|$day" },
                    contentType = { _, day -> if (day in byDay) "day_row" else "empty_day" },
                ) { index, day ->
                    val entries = byDay[day].orEmpty()
                    val rowKey = "calendar-week|$day"
                    val content: @Composable () -> Unit = {
                        val fixedHeight = if (entries.isEmpty()) 40.dp else slot
                        Column(if (spec.isTv) Modifier.height(fixedHeight) else Modifier) {
                            val count = entries.sumOf { it.episodeMembers.size.coerceAtLeast(1) }
                            Box(
                                Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding)
                                    .then(if (spec.isTv) Modifier.height(40.dp) else Modifier.padding(top = 8.dp)),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    dayLabel(day) + if (entries.isEmpty()) " · nimic" else " · $count $noun",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (entries.isNotEmpty()) {
                                CalendarPosterRow(
                                    entries = entries,
                                    rowKey = rowKey,
                                    actions = actions,
                                    onFocus = onFocus,
                                    onLongClick = {
                                        if (it.episodeMembers.isEmpty()) actions.watch(it) else menu = it
                                    },
                                    onMenu = { menu = it },
                                )
                            }
                        }
                    }
                    if (entries.isEmpty()) content() else HomeRowFocus(rowKey, index, content)
                }
            }
            }
        }
    }
    menu?.let { item -> CalendarItemMenu(item, actions) { menu = null } }
}
