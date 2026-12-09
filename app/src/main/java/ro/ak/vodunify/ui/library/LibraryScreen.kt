package ro.ak.vodunify.ui.library

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ro.ak.vodunify.ui.components.CARD_FOCUS_SCALE
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.LocalTitleLogo
import ro.ak.vodunify.ui.components.TitleLogo
import ro.ak.vodunify.ui.components.tvGridColumns
import ro.ak.vodunify.ui.discover.animateToDiscoverWindow
import ro.ak.vodunify.ui.discover.discoverRowWindow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import ro.ak.vodunify.ui.components.PlatformBadge
import ro.ak.vodunify.ui.components.PosterRatings
import ro.ak.vodunify.ui.components.PosterViewingStatus
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.playback.PosterStage
import ro.ak.vodunify.ui.components.Dropdown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import ro.ak.vodunify.core.prefs.LibraryLayout
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.LocalHomeRows
import androidx.compose.foundation.layout.aspectRatio
import ro.ak.vodunify.ui.components.GridFocusScroll
import ro.ak.vodunify.ui.components.InfiniteGridEffect
import ro.ak.vodunify.ui.components.InfiniteRowEffect
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.gridVerticalSpacing
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.components.tvHomeRowHeight
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import ro.ak.vodunify.ui.components.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import ro.ak.vodunify.ui.components.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clipToBounds
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rememberRestoringRowState
import ro.ak.vodunify.ui.navigation.TabBackToStart
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.tracking.SyncStatus
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringGridState
import ro.ak.vodunify.ui.navigation.LocalCatalogActions

/**
 * Lista mea: ce vrei să vezi, ce ai în curs (filme neterminate, seriale începute) și ce ai văzut,
 * amestecate („Toate”) sau pe file, cu filtru pe sursă. La seriale: progresul pe episoade.
 * Filele și filtrele sunt FilterChip-uri: merg cu D-pad (focus + OK) și cu touch.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(viewModel: LibraryViewModel = hiltViewModel()) {
    val spec = layoutSpec()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.syncStatus.collectAsStateWithLifecycle()
    val driveBusy by viewModel.driveSyncBusy.collectAsStateWithLifecycle()
    val localBusy by viewModel.localSyncBusy.collectAsStateWithLifecycle()
    val syncMessage by viewModel.syncMessage.collectAsStateWithLifecycle()
    val syncRunning = status is SyncStatus.Running || driveBusy || localBusy
    val actions = LocalCatalogActions.current

    if (state.layout == LibraryLayout.ROWS) {
        LibraryRows(state, status, syncRunning, syncMessage, viewModel)
        return
    }
    if (spec.isTv) {
        LibraryTvGrid(state, status, syncRunning, syncMessage, viewModel)
        return
    }
    val groupedItems = state.filter.tab == LibraryTab.ALL || state.filter.tab == LibraryTab.WATCHLIST
    val started = remember(state.items, groupedItems) {
        if (groupedItems) state.items.filter { it.posterStage == PosterStage.IN_PROGRESS } else emptyList()
    }
    val savedMovies = remember(state.items, groupedItems) {
        if (groupedItems) state.items.filter { it.posterStage == PosterStage.UNWATCHED && it.kind == TitleKind.MOVIE } else emptyList()
    }
    val savedShows = remember(state.items, groupedItems) {
        if (groupedItems) state.items.filter { it.posterStage == PosterStage.UNWATCHED && it.kind == TitleKind.TV } else emptyList()
    }
    val watched = remember(state.items, groupedItems) {
        if (groupedItems) state.items.filter { it.posterStage == PosterStage.WATCHED } else emptyList()
    }
    val grid = rememberRestoringGridState { cardKey ->
        if (!state.connected || state.loading) return@rememberRestoringGridState null
        var idx = 1 // header
        if (groupedItems) {
            if (started.isNotEmpty()) {
                idx++
                val pos = started.indexOfFirst { "library|${it.key}" == cardKey }
                if (pos >= 0) return@rememberRestoringGridState idx + pos
                idx += started.size
            }
            listOf(savedMovies, savedShows).forEach { part ->
                idx++
                val pos = part.indexOfFirst { "library|${it.key}" == cardKey }
                if (pos >= 0) return@rememberRestoringGridState idx + pos
                idx += part.size
            }
            if (watched.isNotEmpty()) {
                idx++
                val pos = watched.indexOfFirst { "library|${it.key}" == cardKey }
                if (pos >= 0) return@rememberRestoringGridState idx + pos
            }
            null
        } else {
            val pos = state.items.indexOfFirst { "library|${it.key}" == cardKey }
            if (pos >= 0) idx + pos else null
        }
    }
    TabBackToStart { grid.scrollToItem(0) }
    InfiniteGridEffect(grid, hasMore = state.hasMore, loading = state.loading, onLoadMore = viewModel::loadMoreGrid)

    GridFocusScroll(spec.isTv) {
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
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Fără titlul „Lista mea” (e deja fila curentă din meniu).
                    LibraryHeaderActions(
                        state = state,
                        syncRunning = syncRunning,
                        showFilters = true,
                        compact = false,
                        viewModel = viewModel,
                    )
                    (status as? SyncStatus.Failed)?.let {
                        Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    } ?: syncMessage?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        when {
                            state.total == 0 -> ""
                            state.total > state.items.size -> "${state.items.size} din ${state.total} titluri"
                            else -> "${state.total} titluri"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            when {
                state.loading -> item(span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                !state.connected -> item(span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Conectează Trakt sau SIMKL ca să-ți vezi aici istoricul, progresul și lista „De văzut”, din toate sursele la un loc.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = actions.openSettings) { Text("Deschide Setări") }
                    }
                }
                groupedItems -> {
                    if (started.isNotEmpty()) {
                        item(key = "în-curs", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                            Text("În curs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        items(started, key = { it.key }, contentType = { "library_card" }) { item -> LibraryCard(item, fillCell = true) }
                    }
                    listOf("Vreau să văd Filme" to savedMovies, "Vreau să văd Seriale" to savedShows).forEach { (title, part) ->
                        item(key = title, span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                if (part.isEmpty()) EmptyWatchlist()
                            }
                        }
                        items(part, key = { it.key }, contentType = { "library_card" }) { item -> LibraryCard(item, fillCell = true) }
                    }
                    if (watched.isNotEmpty()) {
                        item(key = "văzute", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                            Text("Văzute", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        items(watched, key = { it.key }, contentType = { "library_card" }) { item -> LibraryCard(item, fillCell = true) }
                    }
                }
                state.items.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                    Text(
                        if (status is SyncStatus.Running) "Se sincronizează…" else "Nimic aici pentru filtrul ales.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> items(state.items, key = { it.key }, contentType = { "library_card" }) { item -> LibraryCard(item, fillCell = true) }
            }
        }
        }
    }
}

private class TvLibraryGridRow(
    val key: String,
    val title: String?,
    val items: List<LibraryItem>,
    val emptyWatchlist: Boolean = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryHeaderActions(
    state: LibraryUiState,
    syncRunning: Boolean,
    showFilters: Boolean,
    compact: Boolean,
    viewModel: LibraryViewModel,
    modifier: Modifier = Modifier,
) {
    val gap = if (compact) 6.dp else 8.dp
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
    ) {
        OutlinedButton(
            onClick = viewModel::syncNow,
            enabled = !syncRunning,
            compact = compact,
        ) { Text("Sincronizează") }
        if (syncRunning) {
            CircularProgressIndicator(
                Modifier.size(if (compact) 18.dp else 20.dp).align(Alignment.CenterVertically),
                strokeWidth = 2.dp,
            )
        }
        OutlinedButton(
            onClick = viewModel::toggleLayout,
            compact = compact,
        ) {
            Text(if (state.layout == LibraryLayout.ROWS) "Aspect: Rânduri" else "Aspect: Grilă")
        }
        Dropdown(
            label = null,
            value = state.filter.sort,
            options = LibrarySort.entries,
            optionLabel = { "Ordine: ${it.label}" },
            onSelect = viewModel::selectSort,
            dialogTitle = "Ordonează după",
            compact = compact,
        )
        if (showFilters) {
            Dropdown(
                label = null,
                value = state.filter.kind,
                options = LibraryKindFilter.entries,
                optionLabel = { "Tip: ${it.label}" },
                onSelect = viewModel::selectKind,
                dialogTitle = "Tip titlu",
                compact = compact,
            )
            Dropdown(
                label = null,
                value = state.filter.tab,
                options = LibraryTab.visible,
                optionLabel = { "Arată: ${it.label}" },
                onSelect = viewModel::selectTab,
                dialogTitle = "Ce arăți",
                compact = compact,
            )
            if (state.sources.size > 1 || state.filter.source != null) {
                val options = listOf<String?>(null) + state.sources.map { it.id }
                val labels = state.sources.associate { it.id to it.label }
                Dropdown(
                    label = null,
                    value = state.filter.source,
                    options = options,
                    optionLabel = { id -> "Sursa: " + (if (id == null) "Toate" else labels[id] ?: id) + " (${state.counts[id] ?: 0})" },
                    onSelect = viewModel::selectSource,
                    dialogTitle = "Sursa",
                    compact = compact,
                )
            }
        }
        val hasActiveFilters = if (showFilters) {
            state.filter != LibraryFilter()
        } else {
            state.filter.sort != LibrarySort.RECENT
        }
        if (hasActiveFilters) {
            OutlinedButton(
                onClick = {
                    if (showFilters) viewModel.resetFilters() else viewModel.selectSort(LibrarySort.RECENT)
                },
                compact = compact,
            ) { Text("Șterge") }
        }
    }
}

@Composable
private fun LibraryTvHeader(
    state: LibraryUiState,
    status: SyncStatus,
    syncRunning: Boolean,
    syncMessage: String?,
    showFilters: Boolean,
    viewModel: LibraryViewModel,
) {
    val spec = layoutSpec()
    Column(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LibraryHeaderActions(
                state = state,
                syncRunning = syncRunning,
                showFilters = showFilters,
                compact = true,
                viewModel = viewModel,
                modifier = Modifier.weight(1f),
            )
            if (state.total > 0) {
                val countLabel = if (state.layout != LibraryLayout.ROWS && state.items.isNotEmpty() && state.total > state.items.size) {
                    "${state.items.size} din ${state.total} titluri"
                } else {
                    "${state.total} titluri"
                }
                Text(
                    countLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        (status as? SyncStatus.Failed)?.let {
            Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } ?: syncMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LibraryTvGrid(
    state: LibraryUiState,
    status: SyncStatus,
    syncRunning: Boolean,
    syncMessage: String?,
    viewModel: LibraryViewModel,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val groupedItems = state.filter.tab == LibraryTab.ALL || state.filter.tab == LibraryTab.WATCHLIST
    val listState = rememberLazyListState()
    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val requesters = remember { HashMap<Pair<Int, Int>, FocusRequester>() }
    val focusPos = remember { intArrayOf(-1, 0) }
    val targetRowState = remember { arrayOfNulls<Int>(1) }
    val scrollJobState = remember { arrayOfNulls<Job>(1) }
    TabBackToStart { listState.scrollToItem(0) }
    LaunchedEffect(state.filter) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.scrollToItem(0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        LibraryTvHeader(state, status, syncRunning, syncMessage, showFilters = true, viewModel)
        when {
            state.loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            !state.connected -> Column(Modifier.weight(1f).padding(horizontal = spec.screenPadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Conectează Trakt sau SIMKL ca să-ți vezi aici istoricul, progresul și lista „De văzut”, din toate sursele la un loc.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = actions.openSettings) { Text("Deschide Setări") }
            }
            state.items.isEmpty() && !groupedItems -> Box(Modifier.weight(1f).padding(horizontal = spec.screenPadding, vertical = 12.dp)) {
                Text(if (status is SyncStatus.Running) "Se sincronizează…" else "Nimic aici pentru filtrul ales.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val contentWidth = (maxWidth - spec.screenPadding * 2).coerceAtLeast(160.dp)
                val cols = remember(contentWidth, spec.posterWidth) { tvGridColumns(contentWidth, spec.posterWidth) }
                val rowHeight = (maxHeight / 2).coerceAtLeast(214.dp)
                val gridRows = remember(state.items, groupedItems, cols.cols) {
                    buildList {
                        fun appendSection(prefix: String, title: String?, list: List<LibraryItem>, emptyFallback: Boolean = false) {
                            if (list.isEmpty()) {
                                if (emptyFallback) add(TvLibraryGridRow("${prefix}_empty", title, emptyList(), emptyWatchlist = true))
                                return
                            }
                            list.chunked(cols.cols).forEachIndexed { idx, chunk ->
                                add(TvLibraryGridRow("${prefix}_$idx", if (idx == 0) title else null, chunk))
                            }
                        }
                        if (groupedItems) {
                            val started = state.items.filter { it.posterStage == PosterStage.IN_PROGRESS }
                            val savedMovies = state.items.filter { it.posterStage == PosterStage.UNWATCHED && it.kind == TitleKind.MOVIE }
                            val savedShows = state.items.filter { it.posterStage == PosterStage.UNWATCHED && it.kind == TitleKind.TV }
                            val watched = state.items.filter { it.posterStage == PosterStage.WATCHED }
                            appendSection("started", "În curs", started)
                            appendSection("saved_m", "Vreau să văd Filme", savedMovies, emptyFallback = true)
                            appendSection("saved_s", "Vreau să văd Seriale", savedShows, emptyFallback = true)
                            appendSection("watched", "Văzute", watched)
                        } else {
                            appendSection("flat", null, state.items)
                        }
                    }
                }
                val returning = returningFocus()
                val returningCoord = remember(returning, gridRows) {
                    val key = returning?.cardKey ?: return@remember null
                    for (rIdx in gridRows.indices) {
                        val cIdx = gridRows[rIdx].items.indexOfFirst { "library|${it.key}" == key }
                        if (cIdx >= 0) return@remember rIdx to cIdx
                    }
                    null
                }
                val returningRow = returningCoord?.first
                LaunchedEffect(returning, returningRow, gridRows.size) {
                    val r = returningRow ?: return@LaunchedEffect
                    val win = discoverRowWindow(listState.firstVisibleItemIndex, r, visibleRows = 2, totalRows = gridRows.size)
                    if (listState.firstVisibleItemIndex != win || listState.firstVisibleItemScrollOffset != 0) {
                        listState.scrollToItem(win)
                    }
                }
                InfiniteRowEffect(state = listState, hasMore = state.hasMore, loading = state.loading, onLoadMore = viewModel::loadMoreGrid, threshold = 2)
                FixedRowsScroll(true) {
                    TrackScrollState({ listState.isScrollInProgress }) {
                        LazyColumn(
                            state = listState,
                            userScrollEnabled = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight * 2)
                                .clipToBounds()
                                .onPreviewKeyEvent { event ->
                                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                    val step = when (event.key) {
                                        Key.DirectionUp -> -1
                                        Key.DirectionDown -> 1
                                        else -> return@onPreviewKeyEvent false
                                    }
                                    val baseRow = targetRowState[0] ?: focusPos[0]
                                    if (baseRow !in gridRows.indices) return@onPreviewKeyEvent false
                                    var nextRow = baseRow + step
                                    while (nextRow in gridRows.indices && gridRows[nextRow].items.isEmpty()) nextRow += step
                                    if (nextRow < 0) {
                                        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset != 0) {
                                            scope.launch { listState.scrollToItem(0) }
                                        }
                                        return@onPreviewKeyEvent false
                                    }
                                    val rowItems = gridRows.getOrNull(nextRow)?.items ?: return@onPreviewKeyEvent true
                                    val nextCol = focusPos[1].coerceAtMost(rowItems.lastIndex)
                                    val targetCoord = nextRow to nextCol
                                    val win = discoverRowWindow(listState.firstVisibleItemIndex, nextRow, visibleRows = 2, totalRows = gridRows.size)
                                    scrollJobState[0]?.cancel()
                                    if (win == listState.firstVisibleItemIndex && listState.firstVisibleItemScrollOffset == 0) {
                                        targetRowState[0] = null
                                        runCatching { requesters[targetCoord]?.requestFocus() }
                                    } else {
                                        targetRowState[0] = nextRow
                                        runCatching { requesters[targetCoord]?.requestFocus() }
                                        scrollJobState[0] = scope.launch {
                                            try {
                                                animateToDiscoverWindow(listState, win, animate)
                                                repeat(6) {
                                                    withFrameNanos { }
                                                    runCatching { requesters[targetCoord]?.requestFocus() }
                                                    if (focusPos[0] == nextRow && focusPos[1] == nextCol) return@launch
                                                }
                                            } finally {
                                                if (targetRowState[0] == nextRow) targetRowState[0] = null
                                            }
                                        }
                                    }
                                    true
                                },
                        ) {
                            itemsIndexed(gridRows, key = { _, r -> r.key }, contentType = { _, r -> if (r.emptyWatchlist) "empty" else "grid_row" }) { rowIdx, row ->
                                if (row.emptyWatchlist) {
                                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                        if (row.title != null) SectionTitle(row.title, compact = true) else if (groupedItems) Spacer(Modifier.height(23.dp))
                                        EmptyWatchlist(Modifier.padding(horizontal = spec.screenPadding, vertical = 6.dp))
                                    }
                                } else {
                                    Column(Modifier.fillMaxWidth().height(rowHeight)) {
                                        if (row.title != null) SectionTitle(row.title, compact = true) else if (groupedItems) Spacer(Modifier.height(23.dp))
                                        val rowState = rememberLazyListState()
                                        val isReturningRow = returningCoord?.first == rowIdx
                                        val returningCol = returningCoord?.second?.takeIf { isReturningRow }
                                        DisposableEffect(requesters, rowIdx, row.items.size) {
                                            onDispose {
                                                requesters.keys.removeAll { it.first == rowIdx && it.second >= row.items.size }
                                            }
                                        }
                                        FixedFocusRow(
                                            state = rowState,
                                            itemCount = row.items.size,
                                            focusedWidth = spec.cardWidth,
                                            focusedHeight = spec.cardHeight,
                                            horizontalSpacing = cols.horizontalGap,
                                            topPadding = 9.dp,
                                            bottomPadding = 0.dp,
                                            resetOnBlur = true,
                                            isReturningTarget = isReturningRow,
                                            returningIndex = returningCol,
                                            requesterAt = { colIdx -> requesters.getOrPut(rowIdx to colIdx) { FocusRequester() } },
                                            onFocusedIndexChanged = { colIdx ->
                                                focusPos[0] = rowIdx
                                                focusPos[1] = colIdx
                                            },
                                        ) { focusRow ->
                                            itemsIndexed(row.items, key = { _, it -> it.key }, contentType = { _, _ -> "library_card" }) { colIdx, item ->
                                                val coord = rowIdx to colIdx
                                                val req = focusRow.requester(colIdx)
                                                DisposableEffect(requesters, coord, req) {
                                                    requesters[coord] = req
                                                    onDispose { requesters.remove(coord, req) }
                                                }
                                                LibraryCard(
                                                    item = item,
                                                    rowKey = "library",
                                                    showFocusBorder = false,
                                                    focusRequester = req,
                                                    modifier = focusRow.itemModifier(colIdx),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Lista mea pe rânduri orizontale, câte unul pe categorie și tip (ca în Acasă). */
@Composable
private fun LibraryRows(
    state: LibraryUiState,
    status: SyncStatus,
    syncRunning: Boolean,
    syncMessage: String?,
    viewModel: LibraryViewModel,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val list = rememberLazyListState()
    TabBackToStart { list.scrollToItem(0) }
    val scope = rememberCoroutineScope()
    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    val keys = remember(state.rows) { state.rows.map { row -> row.key.takeIf { row.items.isNotEmpty() } } }
    val returning = returningFocus()
    val returnRow = keys.indexOf(returning?.homeRow).takeIf { returning?.homeRow != null }
    LaunchedEffect(returning, returnRow) {
        if (returnRow != null && returnRow >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == returnRow }) {
            list.scrollToItem(returnRow)
        }
    }
    Column(Modifier.fillMaxSize()) {
        // Fără titlul „Lista mea” deasupra primului rând (e deja fila curentă din meniu).
        if (spec.isTv) {
            LibraryTvHeader(state, status, syncRunning, syncMessage, showFilters = false, viewModel = viewModel)
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LibraryHeaderActions(
                    state = state,
                    syncRunning = syncRunning,
                    showFilters = false,
                    compact = false,
                    viewModel = viewModel,
                )
                (status as? SyncStatus.Failed)?.let {
                    Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                } ?: syncMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val rowHeight = if (spec.isTv) (maxHeight / 2).coerceAtLeast(204.dp) else tvHomeRowHeight(spec)
            val rows = remember(rowHeight, list, scope, spec.isTv) {
                HomeRows(rowHeight, list, scope, visibleRows = if (spec.isTv) 2 else 1)
            }
            val listMod = if (spec.isTv) {
                Modifier.fillMaxWidth().height(rowHeight * 2).clipToBounds()
            } else {
                Modifier.fillMaxSize()
            }
            val bottom = if (spec.isTv) 0.dp else 24.dp
            FixedRowsScroll(spec.isTv) {
                CompositionLocalProvider(LocalHomeRows provides rows.takeIf { spec.isTv }) {
                    LazyColumn(
                        modifier = listMod.onPreviewKeyEvent { spec.isTv && rows.move(it, keys, animate) },
                        state = list,
                        contentPadding = PaddingValues(bottom = bottom),
                    ) {
                        when {
                            state.loading -> item(key = "loading", contentType = "status") {
                                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                            }
                            !state.connected -> item(key = "connect", contentType = "status") {
                                Column(Modifier.padding(horizontal = spec.screenPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("Conectează Trakt sau SIMKL ca să-ți vezi aici istoricul.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Button(onClick = actions.openSettings) { Text("Deschide Setări") }
                                }
                            }
                            state.rows.isEmpty() -> item(key = "empty", contentType = "status") {
                                Text(
                                    if (status is SyncStatus.Running) "Se sincronizează…" else "Nimic aici încă. Ce vezi, prin AK Scrobbler, apare aici.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = spec.screenPadding),
                                )
                            }
                            else -> itemsIndexed(
                                state.rows,
                                key = { _, row -> row.key },
                                contentType = { _, row -> if (row.items.isEmpty()) "empty_row" else "library_row" },
                            ) { index, row ->
                                if (row.items.isEmpty()) {
                                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                        SectionTitle(row.title, compact = spec.isTv)
                                        EmptyWatchlist(Modifier.padding(horizontal = spec.screenPadding, vertical = 6.dp))
                                    }
                                } else HomeRowFocus(row.key, index) {
                                    Column(if (spec.isTv) Modifier.height(rowHeight) else Modifier) {
                                        SectionTitle(row.title, compact = spec.isTv)
                                        val rowState = rememberRestoringRowState(row.key, row.items) { it.key }
                                        InfiniteRowEffect(
                                            rowState,
                                            hasMore = row.hasMore,
                                            loading = false,
                                            onLoadMore = { viewModel.loadMoreRow(row.key) },
                                        )
                                        val rowReturning = returningFocus()
                                        val homeRow = LocalHomeRowKey.current
                                        val returningIndex = remember(rowReturning, homeRow, row.key, row.items) {
                                            val target = rowReturning?.takeIf { it.homeRow == homeRow }?.cardKey
                                                ?.takeIf { it.startsWith("${row.key}|") }
                                                ?.removePrefix("${row.key}|")
                                                ?: return@remember null
                                            row.items.indexOfFirst { it.key == target }.takeIf { it >= 0 }
                                        }
                                        FixedFocusRow(
                                            state = rowState,
                                            itemCount = row.items.size,
                                            focusedWidth = spec.cardWidth,
                                            focusedHeight = spec.cardHeight,
                                            horizontalSpacing = rowSpacing(),
                                            topPadding = if (spec.isTv) 8.dp else 12.dp,
                                            bottomPadding = if (spec.isTv) 8.dp else 12.dp,
                                            isReturningTarget = returningIndex != null,
                                            returningIndex = returningIndex,
                                        ) { focusRow ->
                                            itemsIndexed(row.items, key = { _, it -> it.key }, contentType = { _, _ -> "library_card" }) { idx, item ->
                                                LibraryCard(
                                                    item = item,
                                                    rowKey = row.key,
                                                    showFocusBorder = false,
                                                    focusRequester = focusRow.requester(idx),
                                                    modifier = focusRow.itemModifier(idx),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyWatchlist(modifier: Modifier = Modifier) {
    Text("Niciun titlu salvat și neînceput.", modifier, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val LibraryCardFocusScrim = Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xCC000000))

@Composable
private fun LibraryCard(
    item: LibraryItem,
    rowKey: String = "library",
    fillCell: Boolean = false,
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    modifier: Modifier = Modifier,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val canExpand = spec.isTv && !fillCell
    var isFocused by remember { mutableStateOf(false) }
    val expanded = canExpand && isFocused
    val cardWidth by animateDpAsState(
        targetValue = if (expanded) spec.cardWidth else spec.posterWidth,
        animationSpec = tween(150),
        label = "libraryCardWidth",
    )
    val backdropImage = remember(item.backdropUrl, item.posterUrl) {
        item.backdropUrl?.replace("/w1280/", "/w780/") ?: item.posterUrl
    }
    val imageUrl = if (expanded) backdropImage else item.posterUrl
    val resolvedTargetSize = if (expanded) {
        spec.cardWidth to spec.cardHeight
    } else {
        spec.posterWidth to spec.posterHeight
    }
    val cardModifier = when {
        fillCell -> modifier.fillMaxWidth().aspectRatio(2f / 3)
        spec.isTv -> modifier
            .onFocusChanged { isFocused = it.hasFocus }
            .size(cardWidth, spec.posterHeight)
        else -> modifier.wrapContentSize().size(spec.posterWidth, spec.posterHeight)
    }
    // Fără text sub poster (ca peste tot): episodul / progresul stă pe poster.
    FocusCard(
        onClick = { item.tmdbId?.let { actions.openTitle(item.kind, it) } },
        modifier = cardModifier,
        restoreKey = "$rowKey|${item.key}",
        focusScale = if (spec.isTv) 1f else CARD_FOCUS_SCALE,
        showFocusBorder = showFocusBorder,
        focusRequester = focusRequester,
        // OK ținut apăsat: meniul titlului (scoate din Lista mea, văzut / nevăzut, Continuă vizionarea).
        onLongClick = {
            item.tmdbId?.let { id ->
                actions.titleMenu(
                    ro.ak.vodunify.core.catalog.CatalogItem(
                        id = id,
                        kind = item.kind,
                        title = item.title,
                        year = null,
                        overview = "",
                        posterUrl = item.posterUrl,
                        backdropUrl = item.backdropUrl,
                        rating = item.rating,
                    ),
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics { contentDescription = listOf(item.title, item.subtitle).filter { it.isNotBlank() }.joinToString(", ") }) {
            NetworkImage(
                imageUrl,
                null,
                Modifier.fillMaxSize(),
                fallbackText = item.title,
                targetSize = resolvedTargetSize,
            )
            if (expanded) {
                Box(Modifier.fillMaxSize().background(LibraryCardFocusScrim))
            }
            PosterRatings(item.kind, item.tmdbId, item.rating, Modifier.align(Alignment.TopStart).padding(4.dp))
            PosterViewingStatus(item.kind, item.tmdbId, Modifier.align(Alignment.TopEnd).padding(4.dp), stage = item.posterStage)
            val hasBar = item.showsProgress && item.progress != null
            if (expanded) {
                val logoLookup = LocalTitleLogo.current
                val cachedLogo = remember(logoLookup, item.kind, item.tmdbId) {
                    item.tmdbId?.let { logoLookup?.peek(item.kind, it) }
                }
                var fetchedLogo by remember(logoLookup, item.kind, item.tmdbId) { mutableStateOf<String?>(null) }
                if (cachedLogo == null && fetchedLogo == null && logoLookup != null && item.tmdbId != null) {
                    LaunchedEffect(logoLookup, item.kind, item.tmdbId) {
                        delay(120)
                        fetchedLogo = logoLookup.load(item.kind, item.tmdbId) ?: ""
                    }
                }
                val logo = cachedLogo ?: fetchedLogo
                TitleLogo(
                    title = item.title,
                    logoUrl = logo?.ifEmpty { null },
                    height = 40.dp,
                    maxWidth = 176.dp,
                    textStyle = MaterialTheme.typography.titleMedium,
                    pending = logoLookup != null && item.tmdbId != null && logo == null,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 10.dp, end = 10.dp, bottom = if (hasBar) 10.dp else 8.dp),
                )
            }
            // Jos, ca pe toate posterele: sigla aplicației și eticheta (episodul / progresul).
            PlatformBadge(
                item.kind,
                item.tmdbId,
                Modifier
                    .align(if (expanded) Alignment.BottomEnd else Alignment.BottomStart)
                    .then(if (expanded) Modifier.widthIn(max = 104.dp) else Modifier)
                    .padding(
                        start = 4.dp,
                        end = if (expanded) 8.dp else 4.dp,
                        bottom = if (expanded) (if (hasBar) 10.dp else 8.dp) else (if (hasBar) 8.dp else 4.dp),
                    ),
                stage = item.posterStage,
                label = item.subtitle,
            )
            if (hasBar) {
                val progress = (item.progress ?: 0f).coerceIn(0f, 1f)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .align(Alignment.BottomCenter)
                        .background(Color(0xAA000000)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress)
                            .height(4.dp)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}
