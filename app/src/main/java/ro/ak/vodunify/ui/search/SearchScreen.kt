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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FixedFocusRowHandle
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.IconButton
import ro.ak.vodunify.ui.components.InfiniteRowEffect
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PersonCard
import ro.ak.vodunify.ui.components.PrefetchRowImages
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.peekRow
import ro.ak.vodunify.ui.components.rememberFixedFocusRowHandle
import ro.ak.vodunify.ui.components.rememberRestoringRowState
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.discover.DISCOVER_TV_FILTER_GAP
import ro.ak.vodunify.ui.discover.DISCOVER_TV_FILTER_PADDING
import ro.ak.vodunify.ui.discover.DISCOVER_TV_RESET_MAX_WIDTH
import ro.ak.vodunify.ui.discover.DISCOVER_TV_RESET_PADDING
import ro.ak.vodunify.ui.discover.DISCOVER_TV_ROW_BOTTOM_PAD
import ro.ak.vodunify.ui.discover.DISCOVER_TV_ROW_TOP_PAD
import ro.ak.vodunify.ui.discover.discoverRowWindow
import ro.ak.vodunify.ui.discover.discoverTvRowHeight
import ro.ak.vodunify.ui.navigation.MainTabBackHandler
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.theme.PillShape
import java.time.Year

private val SEARCH_RATINGS = listOf<Int?>(null, 5, 6, 7, 8)

@Composable
fun SearchScreen(viewModel: SearchViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val spec = layoutSpec()
    val years = remember { (Year.now().value downTo Year.now().value - 40).toList() }
    val moviesHandle = rememberFixedFocusRowHandle()
    val showsHandle = rememberFixedFocusRowHandle()
    val peopleHandle = rememberFixedFocusRowHandle()

    if (spec.isTv) {
        SearchTvScreen(
            state = state,
            years = years,
            moviesHandle = moviesHandle,
            showsHandle = showsHandle,
            peopleHandle = peopleHandle,
            viewModel = viewModel,
        )
    } else {
        SearchTouchScreen(
            state = state,
            years = years,
            moviesHandle = moviesHandle,
            showsHandle = showsHandle,
            peopleHandle = peopleHandle,
            viewModel = viewModel,
        )
    }
}

/**
 * Căutare pe TV: caseta de căutare + filtrele (Gen, An, Notă) stau pe un singur rând compact sus,
 * cu aceeași înălțime și identitate vizuală ca la Descoperă.
 * Dedesubt sunt rânduri orizontale independente (Filme, Seriale, Persoane) cu derulare infinită.
 * Rândurile cu 0 rezultate sunt ascunse complet pentru a preveni blocarea navigării verticale D-pad.
 */
@Composable
private fun SearchTvScreen(
    state: SearchUiState,
    years: List<Int>,
    moviesHandle: FixedFocusRowHandle,
    showsHandle: FixedFocusRowHandle,
    peopleHandle: FixedFocusRowHandle,
    viewModel: SearchViewModel,
) {
    val spec = layoutSpec()
    val searchFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val returning = returningFocus()
    val genreOptions = remember(state.genres) { listOf<Genre?>(null) + state.genres }
    val yearOptions = remember(years) { listOf<Int?>(null) + years }

    val movieItems: List<CatalogItem> = remember(state.movies.items) {
        state.movies.items.filterIsInstance<SearchResult.Title>().map { it.item }
    }
    val showItems: List<CatalogItem> = remember(state.shows.items) {
        state.shows.items.filterIsInstance<SearchResult.Title>().map { it.item }
    }
    val peopleItems: List<SearchResult.Person> = remember(state.people.items) {
        state.people.items.filterIsInstance<SearchResult.Person>()
    }

    val activeRowKeys = remember(movieItems.size, showItems.size, peopleItems.size) {
        buildList {
            if (movieItems.isNotEmpty()) add("search_movies")
            if (showItems.isNotEmpty()) add("search_shows")
            if (peopleItems.isNotEmpty()) add("search_people")
        }
    }

    LaunchedEffect(Unit) {
        if (returning == null && activeRowKeys.isEmpty()) {
            withFrameNanos { }
            runCatching { searchFocus.requestFocus() }
        }
    }

    LaunchedEffect(state.query, state.filters, state.minRating) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.scrollToItem(0)
        }
    }

    val activeRowHandle = when {
        moviesHandle.hasFocus -> moviesHandle
        showsHandle.hasFocus -> showsHandle
        peopleHandle.hasFocus -> peopleHandle
        else -> null
    }
    val step1 = activeRowHandle != null && !activeRowHandle.isAtStart
    val step2 = !step1 && (
        activeRowHandle != null ||
            listState.firstVisibleItemIndex > 0 ||
            listState.firstVisibleItemScrollOffset > 0
    )
    MainTabBackHandler(
        step1CanMoveToRowStart = step1,
        onStep1RowStart = { activeRowHandle?.scrollToStartAndFocus() },
        step2CanMoveToTop = step2,
        onStep2Top = {
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(0)
            }
            withFrameNanos { }
            runCatching { searchFocus.requestFocus() }
        },
    )

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 2.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DISCOVER_TV_FILTER_GAP),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SearchBoxPill(
                    query = state.query,
                    onQueryChange = viewModel::onQueryChange,
                    onSubmit = viewModel::submit,
                    compact = true,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .widthIn(min = 160.dp, max = 280.dp)
                        .focusRequester(searchFocus),
                )
                Dropdown(
                    label = null,
                    value = genreOptions.firstOrNull { it?.id == state.filters.genreId },
                    options = genreOptions,
                    optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
                    buttonLabel = { it?.let { "Gen: ${it.name}" } ?: "Gen" },
                    maxWidth = 110.dp,
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { g -> viewModel.onGenreChange(g?.id) },
                    dialogTitle = "Genul",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = state.filters.year,
                    options = yearOptions,
                    optionLabel = { "An: " + (it?.toString() ?: "Oricare") },
                    buttonLabel = { it?.let { "An: $it" } ?: "An" },
                    maxWidth = 98.dp,
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { y -> viewModel.onYearChange(y) },
                    dialogTitle = "Anul",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = state.minRating,
                    options = SEARCH_RATINGS,
                    optionLabel = { "Nota: " + (it?.let { r -> "≥ $r" } ?: "Oricare") },
                    buttonLabel = { it?.let { "Notă ≥$it" } ?: "Notă" },
                    maxWidth = 82.dp,
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { r -> viewModel.onRatingChange(r) },
                    dialogTitle = "Nota minimă TMDb",
                    compact = true,
                )
                if (!state.isIdle) {
                    OutlinedButton(
                        onClick = {
                            viewModel.reset()
                            runCatching { searchFocus.requestFocus() }
                        },
                        compact = true,
                        contentPadding = DISCOVER_TV_RESET_PADDING,
                        modifier = Modifier.widthIn(max = DISCOVER_TV_RESET_MAX_WIDTH),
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
            Box(Modifier.fillMaxWidth().height(3.dp)) {
                if (state.loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                }
            }
        }

        val error = state.error
        when {
            error != null && activeRowKeys.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth().padding(spec.screenPadding)) {
                    ErrorPanel(error, onRetry = viewModel::submit)
                }
            }
            state.loading && activeRowKeys.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LoadingPanel()
                }
            }
            state.isIdle -> {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 16.dp)) {
                    Text(
                        "Scrie un titlu sau un nume, ori alege un gen/an ca să răsfoiești catalogul.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            activeRowKeys.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 16.dp)) {
                    Text("Niciun rezultat.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            else -> {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val rowHeight = discoverTvRowHeight(spec.posterHeight)
                    val showAttribution = maxHeight >= rowHeight * 2 + 14.dp
                    val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
                    val scope = rememberCoroutineScope()
                    val rows = remember(rowHeight, listState, scope, activeRowKeys.size) {
                        HomeRows(rowHeight, listState, scope, visibleRows = 2)
                    }

                    val returningRow = remember(returning, activeRowKeys) {
                        returning?.homeRow?.let { key -> activeRowKeys.indexOf(key).takeIf { it >= 0 } }
                    }
                    LaunchedEffect(returning, returningRow) {
                        if (returningRow != null) {
                            val win = discoverRowWindow(listState.firstVisibleItemIndex, returningRow, visibleRows = 2, totalRows = activeRowKeys.size)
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
                                            .height(rowHeight * activeRowKeys.size.coerceIn(1, 2))
                                            .clipToBounds()
                                            .onPreviewKeyEvent { event -> rows.move(event, activeRowKeys, animate) },
                                    ) {
                                        if (movieItems.isNotEmpty()) {
                                            item(key = "search_movies", contentType = "search_row") {
                                                HomeRowFocus("search_movies", activeRowKeys.indexOf("search_movies")) {
                                                    TitleRow(
                                                        title = "Filme",
                                                        items = movieItems,
                                                        modifier = Modifier.height(rowHeight),
                                                        hasMore = state.movies.canLoadMore,
                                                        loadingMore = state.movies.loading,
                                                        onLoadMore = viewModel::loadMoreMovies,
                                                        compactTitle = true,
                                                        showTitleLogoOnFocus = true,
                                                        topPadding = DISCOVER_TV_ROW_TOP_PAD,
                                                        bottomPadding = DISCOVER_TV_ROW_BOTTOM_PAD,
                                                        rowHandle = moviesHandle,
                                                    )
                                                }
                                            }
                                        }
                                        if (showItems.isNotEmpty()) {
                                            item(key = "search_shows", contentType = "search_row") {
                                                HomeRowFocus("search_shows", activeRowKeys.indexOf("search_shows")) {
                                                    TitleRow(
                                                        title = "Seriale",
                                                        items = showItems,
                                                        modifier = Modifier.height(rowHeight),
                                                        hasMore = state.shows.canLoadMore,
                                                        loadingMore = state.shows.loading,
                                                        onLoadMore = viewModel::loadMoreShows,
                                                        compactTitle = true,
                                                        showTitleLogoOnFocus = true,
                                                        topPadding = DISCOVER_TV_ROW_TOP_PAD,
                                                        bottomPadding = DISCOVER_TV_ROW_BOTTOM_PAD,
                                                        rowHandle = showsHandle,
                                                    )
                                                }
                                            }
                                        }
                                        if (peopleItems.isNotEmpty()) {
                                            item(key = "search_people", contentType = "search_row") {
                                                HomeRowFocus("search_people", activeRowKeys.indexOf("search_people")) {
                                                    SearchPersonRow(
                                                        title = "Persoane",
                                                        items = peopleItems,
                                                        modifier = Modifier.height(rowHeight),
                                                        hasMore = state.people.canLoadMore,
                                                        loadingMore = state.people.loading,
                                                        onLoadMore = viewModel::loadMorePeople,
                                                        rowHandle = peopleHandle,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (showAttribution) {
                            Text(
                                "Date despre titluri: TMDb. Acest produs folosește API-ul TMDb, dar nu este aprobat sau certificat de TMDb.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = spec.screenPadding, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Căutare pe telefoane și tablete, cu rânduri orizontale pentru fiecare categorie. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchTouchScreen(
    state: SearchUiState,
    years: List<Int>,
    moviesHandle: FixedFocusRowHandle,
    showsHandle: FixedFocusRowHandle,
    peopleHandle: FixedFocusRowHandle,
    viewModel: SearchViewModel,
) {
    val spec = layoutSpec()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    val genreOptions = remember(state.genres) { listOf<Genre?>(null) + state.genres }
    val yearOptions = remember(years) { listOf<Int?>(null) + years }

    val movieItems: List<CatalogItem> = remember(state.movies.items) {
        state.movies.items.filterIsInstance<SearchResult.Title>().map { it.item }
    }
    val showItems: List<CatalogItem> = remember(state.shows.items) {
        state.shows.items.filterIsInstance<SearchResult.Title>().map { it.item }
    }
    val peopleItems: List<SearchResult.Person> = remember(state.people.items) {
        state.people.items.filterIsInstance<SearchResult.Person>()
    }

    val scrolledHandle = listOf(moviesHandle, showsHandle, peopleHandle).firstOrNull { it.isHorizontallyScrolled }
    val step1 = scrolledHandle != null
    val step2 = !step1 && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
    MainTabBackHandler(
        step1CanMoveToRowStart = step1,
        onStep1RowStart = { scrolledHandle?.scrollToStartAndFocus() },
        step2CanMoveToTop = step2,
        onStep2Top = { listState.scrollToItem(0) },
    )

    TrackScrollState({ listState.isScrollInProgress }) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "query", contentType = "query") {
                Box(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding)) {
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
            }

            item(key = "filters", contentType = "filters") {
                Box(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Dropdown(
                            label = null,
                            value = genreOptions.firstOrNull { it?.id == state.filters.genreId },
                            options = genreOptions,
                            optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
                            onSelect = { g -> viewModel.onGenreChange(g?.id) },
                            dialogTitle = "Genul",
                        )
                        Dropdown(
                            label = null,
                            value = state.filters.year,
                            options = yearOptions,
                            optionLabel = { "An: " + (it?.toString() ?: "Oricare") },
                            onSelect = { y -> viewModel.onYearChange(y) },
                            dialogTitle = "Anul",
                        )
                        Dropdown(
                            label = null,
                            value = state.minRating,
                            options = SEARCH_RATINGS,
                            optionLabel = { "Nota: " + (it?.let { r -> "≥ $r" } ?: "Oricare") },
                            onSelect = { r -> viewModel.onRatingChange(r) },
                            dialogTitle = "Nota minimă TMDb",
                        )
                        if (!state.isIdle) {
                            OutlinedButton(onClick = viewModel::reset) {
                                Text("Șterge")
                            }
                        }
                    }
                }
            }

            if (state.loading) {
                item(key = "loading_bar", contentType = "loading_bar") {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = spec.screenPadding)
                            .height(2.dp),
                    )
                }
            }

            val error = state.error
            when {
                error != null && movieItems.isEmpty() && showItems.isEmpty() && peopleItems.isEmpty() -> {
                    item(key = "error", contentType = "status") {
                        Box(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding)) {
                            ErrorPanel(error, onRetry = viewModel::submit)
                        }
                    }
                }
                state.isIdle -> {
                    item(key = "hint", contentType = "status") {
                        Text(
                            "Scrie un titlu sau un nume, ori alege un gen/an ca să răsfoiești catalogul.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = spec.screenPadding, vertical = 8.dp),
                        )
                    }
                }
                movieItems.isEmpty() && showItems.isEmpty() && peopleItems.isEmpty() && !state.loading -> {
                    item(key = "empty", contentType = "status") {
                        Text(
                            "Niciun rezultat.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = spec.screenPadding, vertical = 8.dp),
                        )
                    }
                }
            }

            if (movieItems.isNotEmpty()) {
                item(key = "touch_movies", contentType = "search_row") {
                    TitleRow(
                        title = "Filme",
                        items = movieItems,
                        hasMore = state.movies.canLoadMore,
                        loadingMore = state.movies.loading,
                        onLoadMore = viewModel::loadMoreMovies,
                        rowHandle = moviesHandle,
                    )
                }
            }
            if (showItems.isNotEmpty()) {
                item(key = "touch_shows", contentType = "search_row") {
                    TitleRow(
                        title = "Seriale",
                        items = showItems,
                        hasMore = state.shows.canLoadMore,
                        loadingMore = state.shows.loading,
                        onLoadMore = viewModel::loadMoreShows,
                        rowHandle = showsHandle,
                    )
                }
            }
            if (peopleItems.isNotEmpty()) {
                item(key = "touch_people", contentType = "search_row") {
                    SearchPersonRow(
                        title = "Persoane",
                        items = peopleItems,
                        hasMore = state.people.canLoadMore,
                        loadingMore = state.people.loading,
                        onLoadMore = viewModel::loadMorePeople,
                        rowHandle = peopleHandle,
                    )
                }
            }

            item(key = "attribution", contentType = "attribution") {
                AttributionNote(includeJustWatch = false)
            }
        }
    }
}

/** Rând orizontal cu derulare infinită pentru Persoane pe Android TV și touch. */
@Composable
private fun SearchPersonRow(
    title: String,
    items: List<SearchResult.Person>,
    hasMore: Boolean,
    loadingMore: Boolean,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    rowHandle: FixedFocusRowHandle? = null,
) {
    if (items.isEmpty()) return
    val spec = layoutSpec()
    val w = if (spec.isTv) spec.posterWidth else 84.dp
    val h = if (spec.isTv) spec.posterHeight else 84.dp * 1.5f
    val state = rememberRestoringRowState(title, items) { "${it.person.id}|${it.knownFor}" }
    val returning = returningFocus()
    val homeRow = LocalHomeRowKey.current
    val returningIndex = remember(returning, homeRow, title, items) {
        val target = returning?.takeIf { it.homeRow == homeRow }?.cardKey
            ?.takeIf { it.startsWith("$title|") }
            ?.removePrefix("$title|")
            ?: return@remember null
        items.indexOfFirst { "${it.person.id}|${it.knownFor}" == target }.takeIf { it >= 0 }
    }
    PrefetchRowImages(state, items.size, w, h) { items.getOrNull(it)?.person?.profileUrl }
    Column(modifier.peekRow()) {
        SectionTitle(title, compact = spec.isTv)
        InfiniteRowEffect(state, hasMore = hasMore, loading = loadingMore, onLoadMore = onLoadMore)
        FixedFocusRow(
            state = state,
            itemCount = items.size,
            focusedWidth = w,
            focusedHeight = h,
            unfocusedWidth = w,
            horizontalSpacing = rowSpacing(),
            topPadding = if (spec.isTv) DISCOVER_TV_ROW_TOP_PAD else 12.dp,
            bottomPadding = if (spec.isTv) DISCOVER_TV_ROW_BOTTOM_PAD else 12.dp,
            isReturningTarget = returningIndex != null,
            returningIndex = returningIndex,
            handle = rowHandle,
        ) { row ->
            itemsIndexed(items, key = { _, r -> "person:${r.person.id}" }, contentType = { _, _ -> "person" }) { index, result ->
                PersonCard(
                    person = result.person.copy(role = result.knownFor),
                    rowKey = title,
                    compactText = spec.isTv,
                    showFocusBorder = false,
                    focusRequester = row.requester(index),
                    modifier = row.itemModifier(index),
                )
            }
        }
    }
}

/** Caseta de căutare compactă în stil pastilă (pill), identică ca înălțime cu cipurile de filtrare. */
@Composable
private fun SearchBoxPill(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val c = MaterialTheme.colorScheme
    val contentPad = if (compact) {
        PaddingValues(start = 12.dp, end = 10.dp, top = 5.dp, bottom = 5.dp)
    } else {
        PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    }

    val renderSurface: @Composable () -> Unit = {
        Surface(
            onClick = { editing = true },
            shape = PillShape,
            color = if (focused) c.secondary else GlassIdle,
            contentColor = if (focused) c.onSecondary else c.onSurface,
            interactionSource = interaction,
            modifier = modifier,
        ) {
            Row(
                modifier = Modifier.padding(contentPad),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = null,
                    modifier = Modifier.size(if (compact) 16.dp else 18.dp),
                )
                Text(
                    text = query.ifEmpty { "Caută film, serial sau persoană" },
                    style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium,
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
    }

    if (compact) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            renderSurface()
        }
    } else {
        renderSurface()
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
