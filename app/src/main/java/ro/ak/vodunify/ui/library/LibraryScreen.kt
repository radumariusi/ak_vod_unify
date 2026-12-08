package ro.ak.vodunify.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import ro.ak.vodunify.core.prefs.LibraryLayout
import ro.ak.vodunify.ui.components.DefaultScroll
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
import ro.ak.vodunify.ui.components.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import ro.ak.vodunify.ui.components.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import ro.ak.vodunify.ui.components.prefetchImageUrls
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
    val driveConnected by viewModel.driveConnected.collectAsStateWithLifecycle()
    val driveBusy by viewModel.driveSyncBusy.collectAsStateWithLifecycle()
    val showSync = ro.ak.vodunify.core.connector.ExternalTrackers.ENABLED || driveConnected
    val syncRunning = status is SyncStatus.Running || driveBusy
    val actions = LocalCatalogActions.current

    if (state.layout == LibraryLayout.ROWS) {
        LibraryRows(state, status, showSync, syncRunning, viewModel)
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
                    if (showSync) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (syncRunning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            if (state.connected || driveConnected) {
                                OutlinedButton(onClick = viewModel::syncNow, enabled = !syncRunning) { Text("Sincronizează") }
                            }
                        }
                    }
                    (status as? SyncStatus.Failed)?.let {
                        Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Dropdown(
                            label = null,
                            value = state.filter.tab,
                            options = LibraryTab.visible,
                            optionLabel = { "Arată: ${it.label}" },
                            onSelect = viewModel::selectTab,
                            dialogTitle = "Ce arăți",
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
                            )
                        }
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

/** Lista mea pe rânduri orizontale, câte unul pe categorie și tip (ca în Acasă), fără filtre. */
@Composable
private fun LibraryRows(
    state: LibraryUiState,
    status: SyncStatus,
    header: Boolean,
    syncRunning: Boolean,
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
    val context = LocalContext.current
    val density = LocalDensity.current
    val posterWPx = with(density) { spec.posterWidth.roundToPx() }
    val posterHPx = with(density) { spec.posterHeight.roundToPx() }
    if (spec.isTv) {
        LaunchedEffect(list, state.rows) {
            snapshotFlow { list.firstVisibleItemIndex to list.isScrollInProgress }
                .collectLatest { (firstIdx, scrolling) ->
                    if (scrolling) return@collectLatest
                    delay(400L)
                    val nextRow = state.rows.getOrNull(firstIdx + 1) ?: return@collectLatest
                    prefetchImageUrls(context, nextRow.items.asSequence().map { it.posterUrl }, posterWPx, posterHPx, maxCount = 6)
                }
        }
    }
    Column(Modifier.fillMaxSize()) {
        // Fără titlul „Lista mea” deasupra primului rând (e deja fila curentă din meniu).
        if (header) {
            Row(
                Modifier.padding(horizontal = spec.screenPadding, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (syncRunning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                if (state.connected) {
                    OutlinedButton(onClick = viewModel::syncNow, enabled = !syncRunning) { Text("Sincronizează") }
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val tvSlotHeight = (maxHeight / 2).coerceAtLeast(180.dp)
            val rowHeight = if (spec.isTv) tvSlotHeight else tvHomeRowHeight(spec)
            val tvPosterH = if (spec.isTv) minOf(spec.posterHeight, (tvSlotHeight - 64.dp).coerceAtLeast(110.dp)) else spec.posterHeight
            val tvPosterW = tvPosterH * (2f / 3f)
            val rows = remember(rowHeight, list, scope) { HomeRows(rowHeight, list, scope) }
            val listMod = if (spec.isTv) {
                Modifier.fillMaxWidth().height(rowHeight * 2).clipToBounds()
            } else {
                Modifier.fillMaxSize()
            }
            val bottom = if (spec.isTv) rowHeight else 24.dp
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
                                    Column {
                                        SectionTitle(row.title)
                                        EmptyWatchlist(Modifier.padding(horizontal = spec.screenPadding, vertical = 8.dp))
                                    }
                                } else HomeRowFocus(row.key, index) {
                                    Column(if (spec.isTv) Modifier.height(rowHeight) else Modifier) {
                                        SectionTitle(row.title)
                                        DefaultScroll {
                                            val rowState = rememberRestoringRowState(row.key, row.items) { it.key }
                                            InfiniteRowEffect(
                                                rowState,
                                                hasMore = row.hasMore,
                                                loading = false,
                                                onLoadMore = { viewModel.loadMoreRow(row.key) },
                                            )
                                            TrackScrollState({ rowState.isScrollInProgress }) {
                                                LazyRow(
                                                    state = rowState,
                                                    contentPadding = PaddingValues(horizontal = spec.screenPadding, vertical = 12.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(rowSpacing()),
                                                ) {
                                                    items(row.items, key = { it.key }, contentType = { "library_card" }) { item ->
                                                        if (spec.isTv) {
                                                            Box(Modifier.size(tvPosterW, tvPosterH)) {
                                                                LibraryCard(item, rowKey = row.key, fillCell = true)
                                                            }
                                                        } else {
                                                            LibraryCard(item, rowKey = row.key)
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
        }
    }
}

@Composable
private fun EmptyWatchlist(modifier: Modifier = Modifier) {
    Text("Niciun titlu salvat și neînceput.", modifier, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LibraryCard(item: LibraryItem, rowKey: String = "library", fillCell: Boolean = false) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    // Fără text sub poster (ca peste tot): episodul / progresul stă pe poster.
    FocusCard(
        onClick = { item.tmdbId?.let { actions.openTitle(item.kind, it) } },
        modifier = if (fillCell) Modifier.fillMaxWidth().aspectRatio(2f / 3) else
            Modifier.wrapContentSize().size(spec.posterWidth, spec.posterHeight),
        restoreKey = "$rowKey|${item.key}",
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
                        backdropUrl = null,
                        rating = item.rating,
                    ),
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize().semantics { contentDescription = listOf(item.title, item.subtitle).filter { it.isNotBlank() }.joinToString(", ") }) {
            NetworkImage(
                item.posterUrl,
                item.title,
                Modifier.fillMaxSize(),
                fallbackText = item.title,
                targetSize = if (fillCell) (spec.posterWidth * 1.15f) to (spec.posterHeight * 1.15f) else spec.posterWidth to spec.posterHeight,
            )
            PosterRatings(item.kind, item.tmdbId, item.rating, Modifier.align(Alignment.TopStart).padding(4.dp))
            PosterViewingStatus(item.kind, item.tmdbId, Modifier.align(Alignment.TopEnd).padding(4.dp), stage = item.posterStage)
            // Jos, ca pe toate posterele: sigla aplicației și eticheta (episodul / progresul).
            val hasBar = item.showsProgress && item.progress != null
            PlatformBadge(
                item.kind,
                item.tmdbId,
                Modifier.align(Alignment.BottomStart).padding(start = 4.dp, end = 4.dp, bottom = if (hasBar) 8.dp else 4.dp),
                stage = item.posterStage,
                label = item.subtitle,
            )
            if (item.showsProgress && item.progress != null) {
                LinearProgressIndicator(
                    progress = { item.progress ?: 0f },
                    modifier = Modifier.fillMaxWidth().height(4.dp).align(Alignment.BottomCenter),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = Color(0xAA000000),
                    drawStopIndicator = {},
                    gapSize = 0.dp,
                )
            }
        }
    }
}
