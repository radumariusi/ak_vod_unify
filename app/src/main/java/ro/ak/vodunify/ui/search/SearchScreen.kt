package ro.ak.vodunify.ui.search

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchFilters
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.SearchType
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.DefaultScroll
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.GridFocusScroll
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.IconButton
import ro.ak.vodunify.ui.components.InfiniteGridEffect
import ro.ak.vodunify.ui.components.InfiniteRowEffect
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PersonCard
import ro.ak.vodunify.ui.components.PosterCard
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.gridVerticalSpacing
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringGridState
import ro.ak.vodunify.ui.components.rememberRestoringRowState
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.discover.animateToDiscoverWindow
import ro.ak.vodunify.ui.discover.discoverRowWindow
import ro.ak.vodunify.ui.discover.discoverTvRowMetrics
import ro.ak.vodunify.ui.navigation.LocalTabTopFocus
import ro.ak.vodunify.ui.navigation.TabBackToStart
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.theme.PillShape
import java.time.Year

@Composable
fun SearchScreen(viewModel: SearchViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val spec = layoutSpec()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val years = remember { (Year.now().value downTo Year.now().value - 40).toList() }

    val groups = remember(state.results) {
        listOf(
            "Filme" to state.results.filter { it is SearchResult.Title && it.item.kind == TitleKind.MOVIE },
            "Seriale" to state.results.filter { it is SearchResult.Title && it.item.kind == TitleKind.TV },
            "Persoane" to state.results.filter { it is SearchResult.Person },
        ).filter { it.second.isNotEmpty() }
    }

    if (spec.isTv) {
        SearchTvScreen(state, groups, years, viewModel)
        return
    }

    val grid = rememberRestoringGridState { cardKey ->
        var idx = 2 // query + filters
        if (state.error != null || state.isIdle || (state.results.isEmpty() && !state.loading)) idx++
        for ((_, list) in groups) {
            if (groups.size > 1) idx++
            val pos = list.indexOfFirst { r ->
                r is SearchResult.Title && "search|${r.item.mediaKey}" == cardKey
            }
            if (pos >= 0) return@rememberRestoringGridState idx + pos
            idx += list.size
        }
        null
    }
    TabBackToStart { grid.scrollToItem(0) }
    InfiniteGridEffect(grid, hasMore = state.canLoadMore, loading = state.loading, onLoadMore = viewModel::loadMore)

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
                item(key = "query", span = { GridItemSpan(maxLineSpan) }, contentType = "query") {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = viewModel::onQueryChange,
                        modifier = Modifier.fillMaxWidth().widthIn(max = 900.dp),
                        singleLine = true,
                        placeholder = { Text("Caută un film, un serial sau o persoană") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (state.query.isNotEmpty()) {
                                IconButton(onClick = { viewModel.onQueryChange("") }) {
                                    Icon(Icons.Filled.Clear, contentDescription = "Șterge")
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            keyboard?.hide()
                            focusManager.clearFocus()
                            viewModel.submit()
                        }),
                    )
                }
                item(key = "filters", span = { GridItemSpan(maxLineSpan) }, contentType = "filters") {
                    Filters(state.filters, state.genres, years, viewModel)
                }

                val error = state.error
                when {
                    error != null -> item(key = "error", span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                        ErrorPanel(error, onRetry = if (state.results.isNotEmpty()) viewModel::loadMore else viewModel::submit)
                    }
                    state.isIdle -> item(key = "hint", span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                        Text(
                            "Scrie un titlu sau un nume, ori alege un gen/an ca să răsfoiești catalogul.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.results.isEmpty() && !state.loading -> item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "status") {
                        Text("Niciun rezultat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                // Rezultatele pe secțiuni: Filme, Seriale, Persoane (fiecare cu titlul ei, pe tot rândul).
                groups.forEach { (label, list) ->
                    if (groups.size > 1) {
                        item(key = "section_$label", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                            Text("$label (${list.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    items(
                        list,
                        key = { resultKey(it) },
                        contentType = { if (it is SearchResult.Title) "poster" else "person" },
                    ) { result ->
                        when (result) {
                            is SearchResult.Title -> PosterCard(result.item, rowKey = "search", fillCell = true)
                            is SearchResult.Person -> PersonCard(result.person.copy(role = result.knownFor), fillCell = true)
                        }
                    }
                }

                if (state.loading) {
                    item(key = "loading", span = { GridItemSpan(maxLineSpan) }, contentType = "loading") { LoadingPanel() }
                }
                item(key = "attribution", span = { GridItemSpan(maxLineSpan) }, contentType = "attribution") { AttributionNote(includeJustWatch = false) }
            }
        }
    }
}

private class SearchGridFocusState {
    var row: Int = -1
    var col: Int = 0
}

/**
 * Căutare pe TV: caseta de căutare + butonul de ștergere + filtrele stau pe un singur rând fix sus (mereu activ),
 * iar dedesubt încap exact 2 rânduri întregi de rezultate, cu înlocuire instantanee.
 */
@Composable
private fun SearchTvScreen(
    state: SearchUiState,
    groups: List<Pair<String, List<SearchResult>>>,
    years: List<Int>,
    viewModel: SearchViewModel,
) {
    val spec = layoutSpec()
    val searchFocus = remember { FocusRequester() }
    val searchFocusedState = remember { arrayOf(false) }
    val listState = rememberLazyListState()
    val gridListState = rememberLazyListState()
    val returning = returningFocus()
    val focusTab = LocalTabTopFocus.current
    val genreOptions = remember(state.genres) { listOf<Genre?>(null) + state.genres }
    val yearOptions = remember(years) { listOf<Int?>(null) + years }

    LaunchedEffect(Unit) {
        if (returning == null && state.results.isEmpty()) {
            withFrameNanos { }
            runCatching { searchFocus.requestFocus() }
        }
    }
    LaunchedEffect(state.query, state.filters) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.scrollToItem(0)
        }
        if (gridListState.firstVisibleItemIndex != 0 || gridListState.firstVisibleItemScrollOffset != 0) {
            gridListState.scrollToItem(0)
        }
    }
    TabBackToStart {
        listState.scrollToItem(0)
        gridListState.scrollToItem(0)
        if (searchFocusedState[0]) {
            focusTab()
        } else {
            runCatching { searchFocus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = spec.screenPadding, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchBoxPill(
                query = state.query,
                onQueryChange = viewModel::onQueryChange,
                onSubmit = viewModel::submit,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(searchFocus)
                    .onFocusChanged { searchFocusedState[0] = it.hasFocus },
            )
            IconButton(
                onClick = {
                    if (state.query.isNotEmpty()) {
                        viewModel.onQueryChange("")
                    } else if (!state.filters.isEmpty) {
                        viewModel.onTypeChange(SearchType.ALL)
                        viewModel.onGenreChange(null)
                        viewModel.onYearChange(null)
                    }
                    runCatching { searchFocus.requestFocus() }
                },
                enabled = state.query.isNotEmpty() || !state.filters.isEmpty,
            ) {
                Icon(Icons.Filled.Clear, contentDescription = "Șterge")
            }
            Dropdown(
                label = null,
                value = state.filters.type,
                options = SearchType.entries,
                optionLabel = { "Tip: ${it.label}" },
                onSelect = viewModel::onTypeChange,
                dialogTitle = "Ce cauți",
            )
            if (state.filters.type != SearchType.PERSON) {
                Dropdown(
                    label = null,
                    value = genreOptions.firstOrNull { it?.id == state.filters.genreId },
                    options = genreOptions,
                    optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
                    onSelect = { viewModel.onGenreChange(it?.id) },
                    dialogTitle = "Genul",
                )
                Dropdown(
                    label = null,
                    value = state.filters.year,
                    options = yearOptions,
                    optionLabel = { "An: " + (it?.toString() ?: "Oricare") },
                    onSelect = viewModel::onYearChange,
                    dialogTitle = "Anul",
                )
            }
        }

        val error = state.error
        when {
            error != null && state.results.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().padding(spec.screenPadding)) {
                ErrorPanel(error, onRetry = if (state.results.isNotEmpty()) viewModel::loadMore else viewModel::submit)
            }
            state.loading && state.results.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth()) {
                LoadingPanel()
            }
            state.isIdle -> Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 16.dp)) {
                Text(
                    "Scrie un titlu sau un nume, ori alege un gen/an ca să răsfoiești catalogul.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.results.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 16.dp)) {
                Text("Niciun rezultat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            groups.size > 1 -> SearchTvMultiGroupRows(
                groups = groups,
                listState = listState,
                canLoadMore = state.canLoadMore,
                loading = state.loading,
                onLoadMore = viewModel::loadMore,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            else -> {
                val (label, singleList) = groups.first()
                SearchTvSingleGrid(
                    sectionLabel = label,
                    results = singleList,
                    listState = gridListState,
                    canLoadMore = state.canLoadMore,
                    loading = state.loading,
                    onLoadMore = viewModel::loadMore,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SearchBoxPill(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = { editing = true },
        shape = PillShape,
        color = if (focused) c.secondary else GlassIdle,
        contentColor = if (focused) c.onSecondary else c.onSurface,
        interactionSource = interaction,
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                text = query.ifEmpty { "Caută film, serial sau persoană" },
                fontWeight = if (query.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    focused -> c.onSecondary
                    query.isEmpty() -> c.onSurfaceVariant
                    else -> c.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    if (editing) {
        val focus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        val close = {
            keyboard?.hide()
            editing = false
        }
        Dialog(onDismissRequest = close) {
            LaunchedEffect(Unit) {
                runCatching { focus.requestFocus() }
                keyboard?.show()
            }
            Surface(shape = MaterialTheme.shapes.large, color = c.surface, modifier = Modifier.widthIn(max = 620.dp).fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Caută", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        placeholder = { Text("Un film, un serial sau o persoană") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onAny = {
                            close()
                            onSubmit()
                        }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            close()
                            onSubmit()
                        }) { Text("Caută") }
                        OutlinedButton(onClick = { onQueryChange("") }) { Text("Șterge") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchTvMultiGroupRows(
    groups: List<Pair<String, List<SearchResult>>>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    canLoadMore: Boolean,
    loading: Boolean,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = layoutSpec()
    val scope = rememberCoroutineScope()
    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    val keys = remember(groups) { groups.map { "search_group_${it.first}" } }
    val returning = returningFocus()
    val returningIdx = remember(returning, groups) {
        val key = returning?.cardKey ?: return@remember null
        groups.indexOfFirst { (label, list) ->
            val rk = "search_group_$label"
            list.any { r ->
                (r is SearchResult.Title && "$rk|${r.item.mediaKey}" == key) ||
                    (r is SearchResult.Person && "search|${r.person.id}|${r.knownFor}" == key)
            }
        }.takeIf { it >= 0 }
    }
    LaunchedEffect(returningIdx) {
        val r = returningIdx ?: return@LaunchedEffect
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == r }) {
            listState.scrollToItem(r)
        }
    }

    BoxWithConstraints(modifier) {
        val rowHeight = (maxHeight / 2).coerceAtLeast(180.dp)
        val hasPerson = remember(groups) { groups.any { (_, list) -> list.firstOrNull() is SearchResult.Person } }
        val reserveForText = if (hasPerson) 96.dp else 64.dp
        val posterH = minOf(spec.posterHeight, (rowHeight - reserveForText).coerceAtLeast(100.dp))
        val posterW = posterH * (2f / 3f)
        val rows = remember(rowHeight, listState, scope) { HomeRows(rowHeight, listState, scope) }
        FixedRowsScroll(true) {
            CompositionLocalProvider(LocalHomeRows provides rows) {
                TrackScrollState({ listState.isScrollInProgress }) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(rowHeight * 2)
                            .clipToBounds()
                            .onPreviewKeyEvent { rows.move(it, keys, animate) },
                        contentPadding = PaddingValues(bottom = rowHeight),
                    ) {
                        itemsIndexed(
                            groups,
                            key = { _, (label, _) -> "search_group_$label" },
                            contentType = { _, _ -> "search_row" },
                        ) { index, (label, list) ->
                            val rowKey = "search_group_$label"
                            HomeRowFocus(rowKey, index) {
                                Column(Modifier.height(rowHeight)) {
                                    SectionTitle("$label (${list.size})")
                                    DefaultScroll {
                                        val rowState = rememberRestoringRowState(rowKey, list) { resultKey(it) }
                                        InfiniteRowEffect(rowState, hasMore = canLoadMore, loading = loading, onLoadMore = onLoadMore)
                                        TrackScrollState({ rowState.isScrollInProgress }) {
                                            LazyRow(
                                                state = rowState,
                                                contentPadding = PaddingValues(horizontal = spec.screenPadding, vertical = 12.dp),
                                                horizontalArrangement = Arrangement.spacedBy(rowSpacing()),
                                            ) {
                                                items(
                                                    list,
                                                    key = { resultKey(it) },
                                                    contentType = { if (it is SearchResult.Title) "poster" else "person" },
                                                ) { result ->
                                                    when (result) {
                                                        is SearchResult.Title -> Box(Modifier.size(posterW, posterH)) {
                                                            PosterCard(result.item, rowKey = rowKey, fillCell = true)
                                                        }
                                                        is SearchResult.Person -> Box(Modifier.width(posterW)) {
                                                            PersonCard(
                                                                result.person.copy(role = result.knownFor),
                                                                rowKey = "search",
                                                                fillCell = true,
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
        }
    }
}

@Composable
private fun SearchTvSingleGrid(
    sectionLabel: String,
    results: List<SearchResult>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    canLoadMore: Boolean,
    loading: Boolean,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = layoutSpec()
    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focusState = remember { SearchGridFocusState() }
    val requesters = remember { HashMap<Pair<Int, Int>, FocusRequester>() }
    val scrollJobState = remember { arrayOfNulls<Job>(1) }
    val targetRowState = remember { arrayOfNulls<Int>(1) }

    BoxWithConstraints(modifier) {
        val headerReserve = 28.dp
        val gridAreaHeight = (maxHeight - headerReserve).coerceAtLeast(150.dp)
        val vPad = 12.dp
        val rowGap = 16.dp
        val contentWidth = (maxWidth - spec.screenPadding * 2).coerceAtLeast(160.dp)
        val metrics = remember(contentWidth, gridAreaHeight) {
            discoverTvRowMetrics(contentWidth, gridAreaHeight, minGap = 18.dp, rowGap = rowGap, verticalPad = vPad)
        }
        val isPersonOnly = results.firstOrNull() is SearchResult.Person
        val cardWidth = if (isPersonOnly) ((metrics.rowHeight - 36.dp).coerceAtLeast(90.dp)) * (2f / 3f) else metrics.posterWidth
        val rows = remember(results, metrics.cols) { results.chunked(metrics.cols) }
        val density = LocalDensity.current
        val gridHeight = with(density) { (metrics.rowHeight.roundToPx() * 2 + rowGap.roundToPx() + vPad.roundToPx() * 2).toDp() }
        val returning = returningFocus()
        val returningRow = remember(returning, results, metrics.cols) {
            val key = returning?.cardKey ?: return@remember null
            val idx = results.indexOfFirst { r ->
                (r is SearchResult.Title && "search|${r.item.mediaKey}" == key) ||
                    (r is SearchResult.Person && "search|${r.person.id}|${r.knownFor}" == key)
            }
            if (idx >= 0) idx / metrics.cols else null
        }
        LaunchedEffect(returning, returningRow, rows.size) {
            val r = returningRow ?: return@LaunchedEffect
            val win = discoverRowWindow(listState.firstVisibleItemIndex, r, visibleRows = 2, totalRows = rows.size)
            if (listState.firstVisibleItemIndex != win || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(win)
            }
        }
        InfiniteRowEffect(state = listState, hasMore = canLoadMore, loading = loading, onLoadMore = onLoadMore, threshold = 2)

        Column(Modifier.fillMaxSize()) {
            Text(
                "$sectionLabel (${results.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = spec.screenPadding, vertical = 2.dp),
            )
            FixedRowsScroll(true) {
                TrackScrollState({ listState.isScrollInProgress }) {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = false,
                        contentPadding = PaddingValues(horizontal = spec.screenPadding, vertical = vPad),
                        verticalArrangement = Arrangement.spacedBy(rowGap),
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
                            key = { rowIdx, rowItems -> "$rowIdx:${resultKey(rowItems.first())}" },
                            contentType = { _, _ -> "search_grid_row" },
                        ) { rowIdx, rowItems ->
                            Row(
                                Modifier.fillMaxWidth().height(metrics.rowHeight),
                                horizontalArrangement = Arrangement.spacedBy(metrics.horizontalGap),
                            ) {
                                rowItems.forEachIndexed { colIdx, result ->
                                    val coord = rowIdx to colIdx
                                    val req = remember(coord) { FocusRequester() }
                                    DisposableEffect(requesters, coord, req) {
                                        requesters[coord] = req
                                        onDispose { requesters.remove(coord, req) }
                                    }
                                    val navMod = Modifier
                                        .focusRequester(req)
                                        .onFocusChanged { fs ->
                                            if (fs.hasFocus) {
                                                focusState.row = rowIdx
                                                focusState.col = colIdx
                                            }
                                        }
                                    Box(Modifier.size(cardWidth, metrics.rowHeight)) {
                                        when (result) {
                                            is SearchResult.Title -> PosterCard(
                                                result.item,
                                                rowKey = "search",
                                                fillCell = true,
                                                modifier = navMod,
                                            )
                                            is SearchResult.Person -> PersonCard(
                                                result.person.copy(role = result.knownFor),
                                                rowKey = "search",
                                                fillCell = true,
                                                modifier = navMod,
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

private fun resultKey(r: SearchResult) = when (r) {
    is SearchResult.Title -> r.item.mediaKey
    is SearchResult.Person -> "person:${r.person.id}"
}

/** Filtrele ca liste de alegere (tip, gen, an), pe un rând: nu mai sunt zeci de butoane. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(filters: SearchFilters, genres: List<Genre>, years: List<Int>, viewModel: SearchViewModel) {
    val genreOptions = remember(genres) { listOf<Genre?>(null) + genres }
    val yearOptions = remember(years) { listOf<Int?>(null) + years }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Dropdown(
            label = null,
            value = filters.type,
            options = SearchType.entries,
            optionLabel = { "Tip: ${it.label}" },
            onSelect = viewModel::onTypeChange,
            dialogTitle = "Ce cauți",
        )
        if (filters.type != SearchType.PERSON) {
            Dropdown(
                label = null,
                value = genreOptions.firstOrNull { it?.id == filters.genreId },
                options = genreOptions,
                optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
                onSelect = { viewModel.onGenreChange(it?.id) },
                dialogTitle = "Genul",
            )
            Dropdown(
                label = null,
                value = filters.year,
                options = yearOptions,
                optionLabel = { "An: " + (it?.toString() ?: "Oricare") },
                onSelect = viewModel::onYearChange,
                dialogTitle = "Anul",
            )
        }
    }
}
