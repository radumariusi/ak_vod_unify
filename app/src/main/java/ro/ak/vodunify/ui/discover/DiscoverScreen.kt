package ro.ak.vodunify.ui.discover

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverQuery
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.CatalogError
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.FixedFocusRowHandle
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.animateVerticalToWindow
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberFixedFocusRowHandle
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.navigation.MainTabBackHandler

internal val DISCOVER_TV_FILTER_GAP = 4.dp
internal val DISCOVER_TV_FILTER_PADDING = PaddingValues(start = 8.dp, end = 4.dp, top = 5.dp, bottom = 5.dp)
internal val DISCOVER_TV_RESET_PADDING = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
internal val DISCOVER_TV_FILTER_MAX_WIDTHS = listOf(
    92.dp,   // Ordine
    110.dp,  // Gen
    98.dp,   // Perioadă
    114.dp,  // Serviciu
    82.dp,   // Notă
    90.dp,   // Voturi
    88.dp,   // Țară
    94.dp,   // Limbă
)
internal val DISCOVER_TV_RESET_MAX_WIDTH = 72.dp
internal val DISCOVER_TV_ROW_TOP_PAD = 6.dp
internal val DISCOVER_TV_ROW_BOTTOM_PAD = 6.dp

internal fun discoverTvRowHeight(posterHeight: Dp): Dp =
    23.dp + DISCOVER_TV_ROW_TOP_PAD + posterHeight + DISCOVER_TV_ROW_BOTTOM_PAD

internal fun discoverSortCompactLabel(sort: DiscoverSort): String = when (sort) {
    DiscoverSort.POPULAR -> "Populare"
    DiscoverSort.TOP_RATED -> "Top note"
    DiscoverSort.NEWEST -> "Noi"
    DiscoverSort.MOST_VOTED -> "Votate"
}

internal fun discoverGenreCompactLabel(genre: Genre?): String =
    genre?.let { "Gen: ${it.name}" } ?: "Gen"

internal fun discoverPeriodCompactLabel(period: DiscoverPeriod): String = when {
    period == DiscoverPeriod.ANY || (period.from == null && period.to == null) -> "Perioadă"
    period.label == "Ultimele 3 luni" -> "Per: 3 luni"
    period.label == "Înainte de 1970" -> "Per: <1970"
    else -> "Per: ${period.label}"
}

internal fun discoverServiceCompactLabel(service: DiscoverService?): String =
    service?.let { "Pe: ${it.label}" } ?: "Serviciu"

internal fun discoverRatingCompactLabel(minRating: Int?): String =
    minRating?.let { "Notă ≥$it" } ?: "Notă"

internal fun discoverVotesCompactLabel(minVotes: Int?): String =
    minVotes?.let { "Vot ≥$it" } ?: "Voturi"

internal fun discoverCountryCompactLabel(country: Pair<String?, String>): String =
    country.first?.let { "Țară: $it" } ?: "Țară"

internal fun discoverLanguageCompactLabel(language: Pair<String?, String>): String =
    language.first?.let { "Limbă: ${it.uppercase()}" } ?: "Limbă"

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

internal suspend fun animateToDiscoverWindow(listState: LazyListState, start: Int, animate: Boolean) {
    animateVerticalToWindow(listState = listState, targetIndex = start, slotHeightPx = 0f, animate = animate)
}

/**
 * Descoperă: 2 rânduri infinite („Filme” și „Seriale”) filtrate după ordine, gen, perioadă, serviciu,
 * notă minimă, voturi, țară și limbă.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DiscoverScreen(viewModel: DiscoverViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val spec = layoutSpec()
    val periods = remember { DiscoverPeriod.options() }
    val listState = if (spec.isTv) {
        val prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 4) }
        rememberLazyListState(prefetchStrategy = prefetchStrategy)
    } else {
        rememberLazyListState()
    }
    val moviesHandle = rememberFixedFocusRowHandle()
    val showsHandle = rememberFixedFocusRowHandle()

    LaunchedEffect(state.filters) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.scrollToItem(0)
        }
    }

    if (spec.isTv) {
        DiscoverTvScreen(state, periods, listState, moviesHandle, showsHandle, viewModel)
        return
    }

    MainTabBackHandler(
        step1CanMoveToRowStart = { moviesHandle.isHorizontallyScrolled || showsHandle.isHorizontallyScrolled },
        onStep1RowStart = {
            val target = when {
                moviesHandle.isHorizontallyScrolled -> moviesHandle
                showsHandle.isHorizontallyScrolled -> showsHandle
                else -> null
            }
            target?.scrollToStartAndFocus()
        },
        step2CanMoveToTop = {
            !moviesHandle.isHorizontallyScrolled &&
                !showsHandle.isHorizontallyScrolled &&
                (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
        },
        onStep2Top = { listState.scrollToItem(0) },
    )

    TrackScrollState({ listState.isScrollInProgress }) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "filters", contentType = "filters") {
                Box(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding)) {
                    Filters(state.filters, state.genres, state.services, periods, viewModel)
                }
            }
            if (state.refreshing) {
                item(key = "refreshing", contentType = "refreshing") {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spec.screenPadding)
                            .height(2.dp),
                    )
                }
            }
            item(key = "movies", contentType = "discover_row") {
                DiscoverTouchRowSlot(
                    title = "Filme",
                    row = state.movies,
                    rowHandle = moviesHandle,
                    onLoadMore = viewModel::loadMoreMovies,
                    onRetry = viewModel::retryMovies,
                )
            }
            item(key = "shows", contentType = "discover_row") {
                DiscoverTouchRowSlot(
                    title = "Seriale",
                    row = state.shows,
                    rowHandle = showsHandle,
                    onLoadMore = viewModel::loadMoreShows,
                    onRetry = viewModel::retryShows,
                )
            }
            item(key = "attribution", contentType = "attribution") {
                AttributionNote(includeJustWatch = state.filters.service != null)
            }
        }
    }
}

/** Pe TV: bara de filtre compactă pe un singur rând sus + exact 2 rânduri infinite („Filme” și „Seriale”) dedesubt. */
@Composable
private fun DiscoverTvScreen(
    state: DiscoverUiState,
    periods: List<DiscoverPeriod>,
    listState: LazyListState,
    moviesHandle: FixedFocusRowHandle,
    showsHandle: FixedFocusRowHandle,
    viewModel: DiscoverViewModel,
) {
    val spec = layoutSpec()
    val firstFilterFocus = remember { FocusRequester() }
    val moviesErrorFocused = remember { mutableStateOf(false) }
    val showsErrorFocused = remember { mutableStateOf(false) }

    MainTabBackHandler(
        step1CanMoveToRowStart = {
            val activeRowHandle = when {
                moviesHandle.hasFocus -> moviesHandle
                showsHandle.hasFocus -> showsHandle
                else -> null
            }
            activeRowHandle != null && !activeRowHandle.isAtStart
        },
        onStep1RowStart = {
            val activeRowHandle = when {
                moviesHandle.hasFocus -> moviesHandle
                showsHandle.hasFocus -> showsHandle
                else -> null
            }
            activeRowHandle?.scrollToStartAndFocus()
        },
        step2CanMoveToTop = {
            val activeRowHandle = when {
                moviesHandle.hasFocus -> moviesHandle
                showsHandle.hasFocus -> showsHandle
                else -> null
            }
            val step1 = activeRowHandle != null && !activeRowHandle.isAtStart
            !step1 && (
                activeRowHandle != null ||
                    moviesErrorFocused.value ||
                    showsErrorFocused.value ||
                    listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
                )
        },
        onStep2Top = {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.scrollToItem(0)
            }
            withFrameNanos { }
            runCatching { firstFilterFocus.requestFocus() }
        },
    )

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 2.dp)) {
            Filters(
                f = state.filters,
                genres = state.genres,
                services = state.services,
                periods = periods,
                viewModel = viewModel,
                firstFilterFocus = firstFilterFocus,
            )
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (state.refreshing) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                }
            }
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val rowHeight = discoverTvRowHeight(spec.posterHeight)
            val showAttribution = maxHeight >= rowHeight * 2 + 14.dp
            val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
            val scope = rememberCoroutineScope()
            val rows = remember(rowHeight, listState, scope) {
                HomeRows(rowHeight, listState, scope, visibleRows = 2)
            }
            val movieFocusable = state.movies.items.isNotEmpty() ||
                (state.movies.error != null && state.movies.error !is CatalogError.NotConfigured)
            val showFocusable = state.shows.items.isNotEmpty() ||
                (state.shows.error != null && state.shows.error !is CatalogError.NotConfigured)
            val rowKeys = remember(movieFocusable, showFocusable) {
                listOf(
                    "discover_movies".takeIf { movieFocusable },
                    "discover_shows".takeIf { showFocusable },
                )
            }
            val returning = returningFocus()
            val returningRow = remember(returning, rowKeys) {
                returning?.homeRow?.let { key -> rowKeys.indexOf(key).takeIf { it >= 0 } }
            }
            LaunchedEffect(returning, returningRow) {
                if (returningRow != null) {
                    val win = discoverRowWindow(listState.firstVisibleItemIndex, returningRow, visibleRows = 2, totalRows = 2)
                    if (listState.firstVisibleItemIndex != win || listState.firstVisibleItemScrollOffset != 0) {
                        listState.scrollToItem(win)
                    }
                }
            }

            Column(Modifier.fillMaxSize()) {
                FixedRowsScroll(true) {
                    CompositionLocalProvider(LocalHomeRows provides rows) {
                        TrackScrollState({ listState.isScrollInProgress }) {
                            LazyColumn(
                                state = listState,
                                userScrollEnabled = false,
                                contentPadding = PaddingValues(0.dp),
                                verticalArrangement = Arrangement.spacedBy(0.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(rowHeight * 2)
                                    .clipToBounds()
                                    .onPreviewKeyEvent { event -> rows.move(event, rowKeys, animate) },
                            ) {
                                item(key = "discover_movies", contentType = "discover_row") {
                                    DiscoverTvRowSlot(
                                        rowKey = "discover_movies",
                                        index = 0,
                                        title = "Filme",
                                        row = state.movies,
                                        rowHeight = rowHeight,
                                        focusable = movieFocusable,
                                        rowHandle = moviesHandle,
                                        onLoadMore = viewModel::loadMoreMovies,
                                        onRetry = viewModel::retryMovies,
                                        onErrorFocusChanged = { moviesErrorFocused.value = it },
                                    )
                                }
                                item(key = "discover_shows", contentType = "discover_row") {
                                    DiscoverTvRowSlot(
                                        rowKey = "discover_shows",
                                        index = 1,
                                        title = "Seriale",
                                        row = state.shows,
                                        rowHeight = rowHeight,
                                        focusable = showFocusable,
                                        rowHandle = showsHandle,
                                        onLoadMore = viewModel::loadMoreShows,
                                        onRetry = viewModel::retryShows,
                                        onErrorFocusChanged = { showsErrorFocused.value = it },
                                    )
                                }
                            }
                        }
                    }
                }
                if (showAttribution) {
                    DiscoverTvAttributionNote(includeJustWatch = state.filters.service != null)
                }
            }
        }
    }
}

@Composable
private fun DiscoverTvRowSlot(
    rowKey: String,
    index: Int,
    title: String,
    row: DiscoverRowState,
    rowHeight: Dp,
    focusable: Boolean,
    rowHandle: FixedFocusRowHandle,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onErrorFocusChanged: (Boolean) -> Unit,
) {
    val spec = layoutSpec()
    val hasRetryableError = row.items.isEmpty() && row.error != null && row.error !is CatalogError.NotConfigured
    LaunchedEffect(hasRetryableError) {
        if (!hasRetryableError) onErrorFocusChanged(false)
    }
    val content: @Composable () -> Unit = {
        when {
            row.items.isNotEmpty() -> {
                TitleRow(
                    title = title,
                    items = row.items,
                    modifier = Modifier.height(rowHeight),
                    hasMore = row.canLoadMore,
                    loadingMore = row.loading,
                    onLoadMore = onLoadMore,
                    compactTitle = true,
                    showTitleLogoOnFocus = true,
                    topPadding = DISCOVER_TV_ROW_TOP_PAD,
                    bottomPadding = DISCOVER_TV_ROW_BOTTOM_PAD,
                    rowHandle = rowHandle,
                )
            }
            row.error != null -> {
                Column(Modifier.fillMaxWidth().height(rowHeight)) {
                    SectionTitle(title, compact = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = spec.screenPadding, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            compactErrorText(row.error),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (row.error !is CatalogError.NotConfigured) {
                            OutlinedButton(
                                onClick = onRetry,
                                compact = true,
                                modifier = Modifier.onFocusChanged { onErrorFocusChanged(it.hasFocus) },
                            ) {
                                Text("Reîncearcă")
                            }
                        }
                    }
                }
            }
            row.loading || row.refreshing -> {
                Column(Modifier.fillMaxWidth().height(rowHeight)) {
                    SectionTitle(title, compact = true)
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }
            }
            else -> {
                Column(Modifier.fillMaxWidth().height(rowHeight)) {
                    SectionTitle(title, compact = true)
                    Box(
                        Modifier.fillMaxWidth().weight(1f).padding(horizontal = spec.screenPadding, vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            "Nimic cu filtrele astea. Încearcă altă combinație.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    if (focusable) {
        HomeRowFocus(rowKey, index, content)
    } else {
        content()
    }
}

@Composable
private fun DiscoverTouchRowSlot(
    title: String,
    row: DiscoverRowState,
    rowHandle: FixedFocusRowHandle,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    val spec = layoutSpec()
    when {
        row.items.isNotEmpty() -> TitleRow(
            title = title,
            items = row.items,
            hasMore = row.canLoadMore,
            loadingMore = row.loading,
            onLoadMore = onLoadMore,
            rowHandle = rowHandle,
        )
        row.error != null -> Column(Modifier.fillMaxWidth()) {
            SectionTitle(title)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    compactErrorText(row.error),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (row.error !is CatalogError.NotConfigured) {
                    OutlinedButton(onClick = onRetry) { Text("Reîncearcă") }
                }
            }
        }
        row.loading || row.refreshing -> Column(Modifier.fillMaxWidth()) {
            SectionTitle(title)
            Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
            }
        }
        else -> Column(Modifier.fillMaxWidth()) {
            SectionTitle(title)
            Text(
                "Nimic cu filtrele astea. Încearcă altă combinație.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = spec.screenPadding, vertical = 8.dp),
            )
        }
    }
}

private fun compactErrorText(error: CatalogError): String = when (error) {
    CatalogError.NotConfigured -> "Catalogul TMDb nu e configurat. Verifică Setări."
    CatalogError.Unauthorized -> "TMDb a respins cheia API. Verifică Setări."
    is CatalogError.Other -> error.message
}

@Composable
private fun DiscoverTvAttributionNote(includeJustWatch: Boolean) {
    val spec = layoutSpec()
    val baseNote = "Date despre titluri: TMDb. Acest produs folosește API-ul TMDb, dar nu este aprobat sau certificat de TMDb."
    val note = if (includeJustWatch) "$baseNote Disponibilitatea pe servicii este furnizată de JustWatch." else baseNote
    Text(
        note,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = spec.screenPadding),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(
    f: DiscoverFilters,
    genres: List<Genre>,
    services: List<DiscoverService>,
    periods: List<DiscoverPeriod>,
    viewModel: DiscoverViewModel,
    firstFilterFocus: FocusRequester? = null,
) {
    val compact = layoutSpec().isTv
    val genreOptions = remember(genres) { listOf<Genre?>(null) + genres }
    val serviceOptions = remember(services) { listOf<DiscoverService?>(null) + services }
    val ratings = remember { listOf<Int?>(null, 5, 6, 7, 8) }
    val dropdownPadding = if (compact) DISCOVER_TV_FILTER_PADDING else null

    val filterControls: @Composable () -> Unit = {
        Dropdown(
            label = null,
            value = f.sort,
            options = DiscoverSort.entries,
            optionLabel = { it.label },
            buttonLabel = if (compact) ::discoverSortCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[0] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { s -> viewModel.setFilters { it.copy(sort = s) } },
            dialogTitle = "Ordinea",
            compact = compact,
            modifier = if (firstFilterFocus != null) Modifier.focusRequester(firstFilterFocus) else Modifier,
        )
        Dropdown(
            label = null,
            value = genreOptions.firstOrNull { it?.id == f.genreId },
            options = genreOptions,
            optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
            buttonLabel = if (compact) ::discoverGenreCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[1] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { g -> viewModel.setFilters { it.copy(genreId = g?.id) } },
            dialogTitle = "Genul",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = periods.firstOrNull { it == f.period } ?: DiscoverPeriod.ANY,
            options = periods,
            optionLabel = { "Perioada: ${it.label}" },
            buttonLabel = if (compact) ::discoverPeriodCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[2] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { p -> viewModel.setFilters { it.copy(period = p) } },
            dialogTitle = "Lansat în",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = serviceOptions.firstOrNull { it == f.service },
            options = serviceOptions,
            optionLabel = { "Pe: " + (it?.label ?: "Oricare") },
            buttonLabel = if (compact) ::discoverServiceCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[3] else Dp.Unspecified,
            contentPadding = dropdownPadding,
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
            buttonLabel = if (compact) ::discoverRatingCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[4] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { r -> viewModel.setFilters { it.copy(minRating = r) } },
            dialogTitle = "Nota minimă TMDb",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = f.minVotes,
            options = DiscoverQuery.minVotesOptions,
            optionLabel = { "Voturi: " + (it?.let { v -> "≥ $v" } ?: "Oricare") },
            buttonLabel = if (compact) ::discoverVotesCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[5] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { v -> viewModel.setFilters { it.copy(minVotes = v) } },
            dialogTitle = "Număr minim de voturi",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = DiscoverQuery.countries.firstOrNull { it.first == f.country } ?: DiscoverQuery.countries.first(),
            options = DiscoverQuery.countries,
            optionLabel = { "Țara: ${it.second}" },
            buttonLabel = if (compact) ::discoverCountryCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[6] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { c -> viewModel.setFilters { it.copy(country = c.first) } },
            dialogTitle = "Țara de origine",
            compact = compact,
        )
        Dropdown(
            label = null,
            value = DiscoverQuery.languages.firstOrNull { it.first == f.language } ?: DiscoverQuery.languages.first(),
            options = DiscoverQuery.languages,
            optionLabel = { "Limba: ${it.second}" },
            buttonLabel = if (compact) ::discoverLanguageCompactLabel else null,
            maxWidth = if (compact) DISCOVER_TV_FILTER_MAX_WIDTHS[7] else Dp.Unspecified,
            contentPadding = dropdownPadding,
            onSelect = { l -> viewModel.setFilters { it.copy(language = l.first) } },
            dialogTitle = "Limba originală",
            compact = compact,
        )
        if (f != DiscoverFilters()) {
            OutlinedButton(
                onClick = viewModel::reset,
                compact = compact,
                contentPadding = if (compact) DISCOVER_TV_RESET_PADDING else ButtonDefaults.ContentPadding,
                modifier = if (compact) Modifier.widthIn(max = DISCOVER_TV_RESET_MAX_WIDTH) else Modifier,
            ) {
                Text(
                    "Șterge",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (compact) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(DISCOVER_TV_FILTER_GAP),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            filterControls()
        }
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            filterControls()
        }
    }
}
