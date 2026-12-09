package ro.ak.vodunify.ui.discover

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverKind
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverQuery
import ro.ak.vodunify.core.catalog.DiscoverRuntime
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.GridFocusScroll
import ro.ak.vodunify.ui.components.InfiniteGridEffect
import ro.ak.vodunify.ui.components.InfiniteRowEffect
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PosterCard
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.gridVerticalSpacing
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringGridState
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.components.tvGridColumns
import ro.ak.vodunify.ui.navigation.TabBackToStart

internal data class DiscoverTvLayout(
    val cols: Int,
    val posterWidth: Dp,
    val rowHeight: Dp,
    val horizontalGap: Dp,
)

/** Calculează dimensiunile exacte pentru 2 rânduri complete de postere pe TV, fără tăieri sus sau jos. */
internal fun discoverTvRowMetrics(
    availableWidth: Dp,
    availableHeight: Dp,
    minGap: Dp = 18.dp,
    rowGap: Dp = 16.dp,
    verticalPad: Dp = 12.dp,
): DiscoverTvLayout {
    val maxRowHeight = ((availableHeight - verticalPad * 2 - rowGap) / 2).coerceAtLeast(110.dp)
    val maxPosterWidth = maxRowHeight * (2f / 3f)
    val cols = ((availableWidth + minGap) / (maxPosterWidth + minGap)).toInt().coerceAtLeast(2)
    val fittedWidth = ((availableWidth - minGap * (cols - 1)) / cols).coerceAtLeast(72.dp)
    val posterWidth = minOf(maxPosterWidth, fittedWidth)
    val rowHeight = posterWidth * 1.5f
    val horizontalGap = if (cols > 1) {
        ((availableWidth - posterWidth * cols) / (cols - 1)).coerceAtLeast(minGap)
    } else {
        0.dp
    }
    return DiscoverTvLayout(cols, posterWidth, rowHeight, horizontalGap)
}

/** Fereastra de rânduri vizibile (exact 2 rânduri): nu derulează dacă ținta e deja în fereastră. */
internal fun discoverRowWindow(currentFirst: Int, targetRow: Int, visibleRows: Int = 2, totalRows: Int): Int {
    if (totalRows <= visibleRows) return 0
    val start = when {
        targetRow < currentFirst -> targetRow
        targetRow >= currentFirst + visibleRows -> targetRow - visibleRows + 1
        else -> currentFirst
    }
    return start.coerceIn(0, (totalRows - visibleRows).coerceAtLeast(0))
}

private class TvGridFocusState {
    var row: Int = -1
    var col: Int = 0
}

/**
 * Descoperă: tot catalogul, filtrat cu liste de alegere (ca restul aplicației): filme sau seriale, ordinea,
 * genul, perioada, serviciul (în biblioteca ta RO / US), nota minimă, țara de origine și limba originală.
 */
@Composable
fun DiscoverScreen(viewModel: DiscoverViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val spec = layoutSpec()
    val periods = remember { DiscoverPeriod.options() }

    if (spec.isTv) {
        DiscoverTvScreen(state, periods, viewModel)
        return
    }

    val grid = rememberRestoringGridState { cardKey ->
        val idx = state.items.indexOfFirst { "discover|${it.mediaKey}" == cardKey }
        if (idx >= 0) 1 + idx else null
    }
    TabBackToStart { grid.scrollToItem(0) }
    InfiniteGridEffect(grid, hasMore = state.canLoadMore, loading = state.loading || state.refreshing, onLoadMore = viewModel::loadMore)

    GridFocusScroll(false) {
        TrackScrollState({ grid.isScrollInProgress }) {
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Adaptive(spec.gridPosterMinWidth),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = spec.screenPadding, end = spec.screenPadding, top = 4.dp, bottom = 18.dp),
                // Aceeași distanță între postere și fără coloană lipsă în dreapta pe nicio rezoluție.
                horizontalArrangement = Arrangement.spacedBy(rowSpacing()),
                verticalArrangement = Arrangement.spacedBy(gridVerticalSpacing()),
            ) {
                item(key = "filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") {
                    Filters(state.filters, state.genres, state.services, periods, viewModel)
                }
                if (state.refreshing) {
                    item(key = "refreshing", span = { GridItemSpan(maxLineSpan) }, contentType = "refreshing") {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
                    }
                }
                val error = state.error
                when {
                    error != null -> item(key = "error", span = { GridItemSpan(maxLineSpan) }, contentType = "error") {
                        ErrorPanel(error, onRetry = if (state.appendError) viewModel::loadMore else viewModel::reload)
                    }
                    state.items.isEmpty() && !state.loading && !state.refreshing -> item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                        Text("Nimic cu filtrele astea. Încearcă altă combinație.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(state.items, key = { it.mediaKey }, contentType = { "poster" }) { PosterCard(it, rowKey = "discover", fillCell = true) }
                if (state.loading) {
                    item(key = "loading", span = { GridItemSpan(maxLineSpan) }, contentType = "loading") { LoadingPanel() }
                }
                item(key = "attribution", span = { GridItemSpan(maxLineSpan) }, contentType = "attribution") { AttributionNote(includeJustWatch = state.filters.service != null) }
            }
        }
    }
}

/** Pe TV: filtrele rămân fixe sus, iar zona de jos afișează mereu exact 2 rânduri întregi de postere. */
@Composable
private fun DiscoverTvScreen(
    state: DiscoverUiState,
    periods: List<DiscoverPeriod>,
    viewModel: DiscoverViewModel,
) {
    val spec = layoutSpec()
    val listState = rememberLazyListState()
    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focusState = remember { TvGridFocusState() }
    val requesters = remember { HashMap<Pair<Int, Int>, FocusRequester>() }
    val scrollJobState = remember { arrayOfNulls<Job>(1) }
    val targetRowState = remember { arrayOfNulls<Int>(1) }

    TabBackToStart { listState.scrollToItem(0) }
    LaunchedEffect(state.filters) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 2.dp)) {
            Filters(state.filters, state.genres, state.services, periods, viewModel)
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (state.refreshing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                }
            }
        }

        val error = state.error
        when {
            error != null && state.items.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding)) {
                ErrorPanel(error, onRetry = if (state.appendError) viewModel::loadMore else viewModel::reload)
            }
            state.items.isEmpty() && (state.loading || state.refreshing) -> Box(Modifier.weight(1f).fillMaxWidth()) {
                LoadingPanel()
            }
            state.items.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 12.dp)) {
                Text("Nimic cu filtrele astea. Încearcă altă combinație.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val showAttribution = maxHeight >= 280.dp
                val attributionReserve = if (showAttribution) 16.dp else 0.dp
                val gridAreaHeight = (maxHeight - attributionReserve).coerceAtLeast(160.dp)
                val contentWidth = (maxWidth - spec.screenPadding * 2).coerceAtLeast(160.dp)
                val cols = remember(contentWidth, spec.posterWidth) { tvGridColumns(contentWidth, spec.posterWidth) }
                val rowHeight = (gridAreaHeight / 2).coerceAtLeast(180.dp)
                val rows = remember(state.items, cols.cols) { state.items.chunked(cols.cols) }
                val gridHeight = rowHeight * 2
                val returning = returningFocus()
                val returningRow = remember(returning, state.items, cols.cols) {
                    val key = returning?.cardKey ?: return@remember null
                    val idx = state.items.indexOfFirst { "discover|${it.mediaKey}" == key }
                    if (idx >= 0) idx / cols.cols else null
                }
                LaunchedEffect(returning, returningRow, rows.size) {
                    val r = returningRow ?: return@LaunchedEffect
                    val win = discoverRowWindow(listState.firstVisibleItemIndex, r, visibleRows = 2, totalRows = rows.size)
                    if (listState.firstVisibleItemIndex != win || listState.firstVisibleItemScrollOffset != 0) {
                        listState.scrollToItem(win)
                    }
                }

                InfiniteRowEffect(
                    state = listState,
                    hasMore = state.canLoadMore,
                    loading = state.loading || state.refreshing,
                    onLoadMore = viewModel::loadMore,
                    threshold = 2,
                )

                Column(Modifier.fillMaxSize()) {
                    FixedRowsScroll(true) {
                        TrackScrollState({ listState.isScrollInProgress }) {
                            LazyColumn(
                                state = listState,
                                userScrollEnabled = false,
                                contentPadding = PaddingValues(horizontal = spec.screenPadding),
                                verticalArrangement = Arrangement.spacedBy(0.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(gridHeight)
                                    .clipToBounds()
                                    .onPreviewKeyEvent { event ->
                                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        val step = when (event.key) {
                                            Key.DirectionUp -> -1
                                            Key.DirectionDown -> 1
                                            else -> return@onPreviewKeyEvent false
                                        }
                                        val baseRow = targetRowState[0] ?: focusState.row
                                        if (baseRow < 0) return@onPreviewKeyEvent false
                                        val nextRow = baseRow + step
                                        if (nextRow < 0) return@onPreviewKeyEvent false
                                        val rowItems = rows.getOrNull(nextRow) ?: return@onPreviewKeyEvent true
                                        val nextCol = focusState.col.coerceAtMost(rowItems.lastIndex)
                                        val targetCoord = nextRow to nextCol
                                        val windowStart = discoverRowWindow(listState.firstVisibleItemIndex, nextRow, visibleRows = 2, totalRows = rows.size)
                                        scrollJobState[0]?.cancel()
                                        if (windowStart == listState.firstVisibleItemIndex && listState.firstVisibleItemScrollOffset == 0) {
                                            targetRowState[0] = null
                                            runCatching { requesters[targetCoord]?.requestFocus() }
                                        } else {
                                            targetRowState[0] = nextRow
                                            runCatching { requesters[targetCoord]?.requestFocus() }
                                            scrollJobState[0] = scope.launch {
                                                try {
                                                    animateToDiscoverWindow(listState, windowStart, animate)
                                                    repeat(6) {
                                                        withFrameNanos { }
                                                        runCatching { requesters[targetCoord]?.requestFocus() }
                                                        if (focusState.row == nextRow && focusState.col == nextCol) return@launch
                                                    }
                                                } finally {
                                                    if (targetRowState[0] == nextRow) targetRowState[0] = null
                                                }
                                            }
                                        }
                                        true
                                    },
                            ) {
                                itemsIndexed(
                                    rows,
                                    key = { rowIdx, rowItems -> "$rowIdx:${rowItems.first().mediaKey}" },
                                    contentType = { _, _ -> "discover_row" },
                                ) { rowIdx, rowItems ->
                                    Row(
                                        Modifier.fillMaxWidth().height(rowHeight).padding(top = 9.dp),
                                        horizontalArrangement = Arrangement.spacedBy(cols.horizontalGap),
                                    ) {
                                        rowItems.forEachIndexed { colIdx, item ->
                                            val coord = rowIdx to colIdx
                                            val req = remember(coord) { FocusRequester() }
                                            DisposableEffect(requesters, coord, req) {
                                                requesters[coord] = req
                                                onDispose { requesters.remove(coord, req) }
                                            }
                                            Box(Modifier.size(spec.posterWidth, spec.posterHeight)) {
                                                PosterCard(
                                                    item = item,
                                                    rowKey = "discover",
                                                    fillCell = true,
                                                    modifier = Modifier
                                                        .focusRequester(req)
                                                        .onFocusChanged { fs ->
                                                            if (fs.isFocused) {
                                                                focusState.row = rowIdx
                                                                focusState.col = colIdx
                                                            }
                                                        },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (showAttribution) {
                        val baseNote = "Date despre titluri: TMDb. Acest produs folosește API-ul TMDb, dar nu este aprobat sau certificat de TMDb."
                        val note = if (state.filters.service != null) "$baseNote Disponibilitatea pe servicii este furnizată de JustWatch." else baseNote
                        Text(
                            note,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = spec.screenPadding),
                        )
                    }
                }
            }
        }
    }
}

internal suspend fun animateToDiscoverWindow(listState: LazyListState, start: Int, animate: Boolean) {
    if (animate) {
        val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == start }
        if (visible != null) {
            if (visible.offset != 0) {
                listState.animateScrollBy(
                    visible.offset.toFloat(),
                    tween(durationMillis = 120, easing = FastOutSlowInEasing),
                )
            }
            if (listState.firstVisibleItemIndex != start || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(start)
            }
            return
        }
    }
    listState.scrollToItem(start)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(
    f: DiscoverFilters,
    genres: List<Genre>,
    services: List<DiscoverService>,
    periods: List<DiscoverPeriod>,
    viewModel: DiscoverViewModel,
) {
    val compact = layoutSpec().isTv
    val genreOptions = remember(genres) { listOf<Genre?>(null) + genres }
    val serviceOptions = remember(services) { listOf<DiscoverService?>(null) + services }
    val ratings = remember { listOf<Int?>(null, 5, 6, 7, 8) }
    val primaryFilters: @Composable () -> Unit = {
        Dropdown(
            label = null,
            value = f.kind,
            options = DiscoverKind.entries,
            optionLabel = { it.label },
            onSelect = viewModel::setKind,
            dialogTitle = "Ce descoperi",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = f.sort,
            options = DiscoverSort.entries,
            optionLabel = { it.label },
            onSelect = { s -> viewModel.setFilters { it.copy(sort = s) } },
            dialogTitle = "Ordinea",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = genreOptions.firstOrNull { it?.id == f.genreId },
            options = genreOptions,
            optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
            onSelect = { g -> viewModel.setFilters { it.copy(genreId = g?.id) } },
            dialogTitle = "Genul",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = genreOptions.firstOrNull { it?.id == f.excludeGenreId },
            options = genreOptions,
            optionLabel = { "Fără: " + (it?.name ?: "Nimic") },
            onSelect = { g -> viewModel.setFilters { it.copy(excludeGenreId = g?.id) } },
            dialogTitle = "Exclude genul",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = periods.firstOrNull { it == f.period } ?: DiscoverPeriod.ANY,
            options = periods,
            optionLabel = { "Perioada: ${it.label}" },
            onSelect = { p -> viewModel.setFilters { it.copy(period = p) } },
            dialogTitle = "Lansat în",
            compact = compact,
        )
    }
    val secondaryFilters: @Composable () -> Unit = {
        Dropdown(
            label = null,
            value = serviceOptions.firstOrNull { it == f.service },
            options = serviceOptions,
            optionLabel = { "Pe: " + (it?.label ?: "Oricare") },
            optionDetail = { s -> s?.let { if (it.owned) "Serviciul tău" else "Neinstalat" } },
            onSelect = { s -> viewModel.setFilters { it.copy(service = s) } },
            dialogTitle = "Disponibil pe (în biblioteca ta)",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = f.minRating,
            options = ratings,
            optionLabel = { "Nota: " + (it?.let { r -> "≥ $r" } ?: "Oricare") },
            onSelect = { r -> viewModel.setFilters { it.copy(minRating = r) } },
            dialogTitle = "Nota minimă TMDb",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = f.minVotes,
            options = DiscoverQuery.minVotesOptions,
            optionLabel = { "Voturi: " + (it?.let { v -> "≥ $v" } ?: "Oricare") },
            onSelect = { v -> viewModel.setFilters { it.copy(minVotes = v) } },
            dialogTitle = "Număr minim de voturi",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = f.runtime,
            options = DiscoverRuntime.entries,
            optionLabel = { "Durată: ${it.label}" },
            onSelect = { rt -> viewModel.setFilters { it.copy(runtime = rt) } },
            dialogTitle = "Durată (film / episod)",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = DiscoverQuery.countries.firstOrNull { it.first == f.country } ?: DiscoverQuery.countries.first(),
            options = DiscoverQuery.countries,
            optionLabel = { "Țara: ${it.second}" },
            onSelect = { c -> viewModel.setFilters { it.copy(country = c.first) } },
            dialogTitle = "Țara de origine",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = DiscoverQuery.languages.firstOrNull { it.first == f.language } ?: DiscoverQuery.languages.first(),
            options = DiscoverQuery.languages,
            optionLabel = { "Limba: ${it.second}" },
            onSelect = { l -> viewModel.setFilters { it.copy(language = l.first) } },
            dialogTitle = "Limba originală",
            compact = compact,
        )
        if (f != DiscoverFilters(kind = f.kind)) {
            if (compact) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
                ) {
                    OutlinedButton(
                        onClick = viewModel::reset,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text("Șterge", style = MaterialTheme.typography.labelLarge)
                    }
                }
            } else {
                OutlinedButton(onClick = viewModel::reset) { Text("Șterge") }
            }
        }
    }
    if (compact) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { primaryFilters() }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { secondaryFilters() }
        }
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            primaryFilters()
            secondaryFilters()
        }
    }
}
