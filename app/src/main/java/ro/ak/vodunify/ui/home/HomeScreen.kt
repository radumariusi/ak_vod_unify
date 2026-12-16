package ro.ak.vodunify.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.onFocusChanged
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.ui.components.PosterRatings
import ro.ak.vodunify.ui.components.LocalPosterLongPress
import ro.ak.vodunify.ui.components.TitleHero
import ro.ak.vodunify.ui.components.tvHomeRowHeight
import ro.ak.vodunify.ui.components.tvTitleHeroHeight
import ro.ak.vodunify.ui.components.TitleBadge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import ro.ak.vodunify.ui.components.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import ro.ak.vodunify.ui.components.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import ro.ak.vodunify.ui.components.tvBackdropUrl
import kotlinx.coroutines.delay
import ro.ak.vodunify.ui.components.prefetchImageUrls
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.ServiceCatalogStatus
import ro.ak.vodunify.ui.components.AppIconBadge
import ro.ak.vodunify.ui.components.BadgeSpec
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.peekRow
import ro.ak.vodunify.core.catalog.HomeCatalog
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.FocusedTitle
import ro.ak.vodunify.ui.components.LocalBackdrop
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.FixedFocusRowHandle
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.TrackScrollState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import ro.ak.vodunify.core.playback.PosterBadge
import ro.ak.vodunify.core.playback.ServiceBadge
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.HomeRowsConfig
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.prefs.groupForRuntimeRowId
import ro.ak.vodunify.core.prefs.resolvedOrder
import ro.ak.vodunify.ui.components.RatingChip
import ro.ak.vodunify.ui.components.TitleBackdrop
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import ro.ak.vodunify.ui.navigation.MainTabBackHandler

@Composable
fun HomeScreen(
    splashVisible: Boolean = false,
    onStartupReady: () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val startupSettled by viewModel.startupSettled.collectAsStateWithLifecycle()
    LaunchedEffect(startupSettled) {
        if (startupSettled) onStartupReady()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshApps(force = false) }
    val personal by viewModel.personal.collectAsStateWithLifecycle()
    val becauseRows by viewModel.becauseRows.collectAsStateWithLifecycle()
    val homeRowsConfig by UiPrefs.homeRows.collectAsStateWithLifecycle()
    val installedServices by viewModel.installedServices.collectAsStateWithLifecycle()
    val sync by viewModel.syncStatus.collectAsStateWithLifecycle()
    val paging by viewModel.rowPaging.collectAsStateWithLifecycle()
    val personalRows = remember(personal, sync, viewModel) { personalHomeRows(personal, sync, viewModel::syncNow) }
    val catalog = (state as? LoadState.Data)?.value ?: EmptyCatalog
    val firstHeroTarget = remember(personal, becauseRows, catalog, homeRowsConfig, installedServices) {
        firstVisibleHeroTarget(personal, becauseRows, catalog, homeRowsConfig, installedServices)
    }
    val statusRow = when (val current = state) {
        LoadState.Loading -> HomeRow("home-loading", false, data = current) { LoadingPanel() }
        is LoadState.Failed -> HomeRow("home-error", true, data = current) { ErrorPanel(current.error, onRetry = viewModel::retry) }
        is LoadState.Data -> null
    }
    HomeContent(
        catalog = catalog,
        personal = personal,
        personalRows = personalRows,
        becauseRows = becauseRows,
        homeRowsConfig = homeRowsConfig,
        installedServices = installedServices,
        statusRow = statusRow,
        paging = paging,
        viewModel = viewModel,
        personalReady = personal.state != PersonalState.LOADING,
        splashVisible = splashVisible,
        firstHeroTarget = firstHeroTarget,
    )
}

private val EmptyCatalog = HomeCatalog(emptyList(), emptyList())

private val TOP_STATUS_KEYS = setOf("personal", "p_empty")
private val BOTTOM_STATUS_KEYS = setOf("p_sync_failed", "home-loading", "home-error")

private fun orderAndFilterHomeRows(
    rows: List<HomeRow>,
    config: HomeRowsConfig,
    installedServices: List<StreamingService>,
): List<HomeRow> {
    val orderIndex = config.resolvedOrder(installedServices)
        .withIndex()
        .associate { (idx, id) -> id to idx }
    val top = mutableListOf<HomeRow>()
    val content = mutableListOf<Pair<Int, HomeRow>>()
    val bottom = mutableListOf<HomeRow>()
    for (row in rows) {
        when (row.key) {
            in TOP_STATUS_KEYS -> top += row
            in BOTTOM_STATUS_KEYS -> bottom += row
            else -> {
                val groupId = config.groupForRuntimeRowId(row.key)
                if (groupId != null && groupId in config.hidden) continue
                val rank = groupId?.let { orderIndex[it] } ?: Int.MAX_VALUE
                content += rank to row
            }
        }
    }
    return top + content.sortedBy { it.first }.map { it.second } + bottom
}

private fun firstVisibleHeroTarget(
    personal: PersonalRows,
    becauseRows: List<CatalogRow>,
    catalog: HomeCatalog,
    config: HomeRowsConfig,
    installedServices: List<StreamingService>,
): FocusedTitle? {
    val candidates = buildList<Pair<String, () -> FocusedTitle?>> {
        add("p_continue_movies" to { personal.continueMovies.firstOrNull()?.let { focusedTitle(it, wideBadge(it)) } })
        add("p_continue_shows" to { personal.continueShows.firstOrNull()?.let { focusedTitle(it, wideBadge(it)) } })
        add("p_up_next" to { personal.upNextShows.firstOrNull()?.let { focusedTitle(it, wideBadge(it)) } })
        becauseRows.forEach { row ->
            add(row.id to { row.items.firstOrNull()?.let { FocusedTitle.of(it) } })
        }
        add("p_new_movies" to { personal.newMovies.firstOrNull()?.let { focusedTitle(it, releaseBadge(it)) } })
        add("p_new_episodes" to { personal.newEpisodes.firstOrNull()?.let { focusedTitle(it, releaseBadge(it)) } })
        add("p_soon_movies" to { personal.soonMovies.firstOrNull()?.let { focusedTitle(it, releaseBadge(it)) } })
        add("p_soon_episodes" to { personal.soonEpisodes.firstOrNull()?.let { focusedTitle(it, releaseBadge(it)) } })
        catalog.rows.forEach { row ->
            add(row.id to { row.items.firstOrNull()?.let { FocusedTitle.of(it) } })
        }
    }
    val orderIndex = config.resolvedOrder(installedServices)
        .withIndex()
        .associate { (idx, id) -> id to idx }
    val ordered = candidates.mapNotNull { (key, provider) ->
        val groupId = config.groupForRuntimeRowId(key)
        if (groupId != null && groupId in config.hidden) return@mapNotNull null
        val rank = groupId?.let { orderIndex[it] } ?: Int.MAX_VALUE
        rank to provider
    }.sortedBy { it.first }
    for ((_, provider) in ordered) {
        provider()?.let { return it }
    }
    return null
}

private fun homeRowPreviewMedia(
    rowKey: String,
    personal: PersonalRows,
    becauseRows: List<CatalogRow>,
    catalog: HomeCatalog,
): Pair<Boolean, Sequence<String?>> {
    fun wideUrls(list: List<PersonalItem>) = true to list.asSequence().map { it.backdropUrl?.replace("/w1280/", "/w780/") ?: it.posterUrl }
    return when {
        rowKey == "p_continue_movies" -> wideUrls(personal.continueMovies)
        rowKey == "p_continue_shows" -> wideUrls(personal.continueShows)
        rowKey == "p_up_next" -> wideUrls(personal.upNextShows)
        rowKey == "p_new_movies" -> false to personal.newMovies.asSequence().map { it.posterUrl }
        rowKey == "p_new_episodes" -> false to personal.newEpisodes.asSequence().map { it.posterUrl }
        rowKey == "p_soon_movies" -> false to personal.soonMovies.asSequence().map { it.posterUrl }
        rowKey == "p_soon_episodes" -> false to personal.soonEpisodes.asSequence().map { it.posterUrl }
        rowKey.startsWith("because_") -> false to becauseRows.firstOrNull { it.id == rowKey }?.items.orEmpty().asSequence().map { it.posterUrl }
        else -> false to catalog.rows.firstOrNull { it.id == rowKey }?.items.orEmpty().asSequence().map { it.posterUrl }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeContent(
    catalog: HomeCatalog,
    personal: PersonalRows,
    personalRows: List<HomeRow>,
    becauseRows: List<CatalogRow>,
    homeRowsConfig: HomeRowsConfig,
    installedServices: List<StreamingService>,
    statusRow: HomeRow?,
    paging: Map<String, HomeRowPaging>,
    viewModel: HomeViewModel,
    personalReady: Boolean,
    splashVisible: Boolean,
    firstHeroTarget: FocusedTitle?,
) {
    val spec = layoutSpec()
    val listFocus = remember { FocusRequester() }
    val returning = returningFocus()
    val listState = if (spec.isTv) {
        val prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 4) }
        rememberLazyListState(prefetchStrategy = prefetchStrategy)
    } else {
        rememberLazyListState()
    }
    val scope = rememberCoroutineScope()
    val backdrop = LocalBackdrop.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val posterWPx = with(density) { spec.posterWidth.roundToPx() }
    val posterHPx = with(density) { spec.posterHeight.roundToPx() }
    val wideWPx = with(density) { spec.cardWidth.roundToPx() }
    val wideHPx = with(density) { spec.cardHeight.roundToPx() }
    val pagingState = rememberUpdatedState(paging)
    val allRows = remember(personalRows, becauseRows, catalog.rows, statusRow, homeRowsConfig, installedServices, viewModel) {
        val raw = personalRows +
            becauseRows.map { row ->
                HomeRow(row.id, row.items.isNotEmpty(), data = row) {
                    CatalogHomeRow(row, null, viewModel::openService) {}
                }
            } +
            catalog.rows.map { row ->
                HomeRow(row.id, row.items.isNotEmpty() || row.serviceFallback != null, data = row) {
                    CatalogHomeRow(row, pagingState.value[row.id], viewModel::openService) { viewModel.loadMoreRow(row.id) }
                }
            } +
            listOfNotNull(statusRow)
        orderAndFilterHomeRows(raw, homeRowsConfig, installedServices)
    }
    val keys = remember(allRows) { allRows.map { row -> row.key.takeIf { row.focusable } } }
    if (spec.isTv) {
        // Pre-focalizăm primul titlu și pre-decodăm o singură dată fundalul, sigla și primele carduri cât rulează Splash-ul.
        var splashWarmed by remember { mutableStateOf(false) }
        LaunchedEffect(splashVisible, splashWarmed, firstHeroTarget, backdrop, keys) {
            if (splashWarmed || !splashVisible) return@LaunchedEffect
            if (firstHeroTarget != null && backdrop != null && backdrop.focused == null) {
                backdrop.focus(firstHeroTarget)
            }
            val warmKey = keys.firstOrNull { it != null } ?: return@LaunchedEffect
            val hero = firstHeroTarget ?: return@LaunchedEffect
            splashWarmed = true
            tvBackdropUrl(hero.backdropUrl)?.let { url ->
                context.imageLoader.enqueue(
                    ImageRequest.Builder(context)
                        .data(url)
                        .size(1280, 720)
                        .precision(Precision.INEXACT)
                        .scale(Scale.FILL)
                        .build(),
                )
            }
            launch { runCatching { viewModel.logo(hero.kind, hero.id) } }
            val (isWide, urls) = homeRowPreviewMedia(warmKey, personal, becauseRows, catalog)
            if (!isWide && hero.backdropUrl != null) {
                val wideCardUrl = hero.backdropUrl.replace("/w1280/", "/w780/")
                context.imageLoader.enqueue(
                    ImageRequest.Builder(context)
                        .data(wideCardUrl)
                        .size(wideWPx, wideHPx)
                        .precision(Precision.INEXACT)
                        .scale(Scale.FILL)
                        .build(),
                )
            }
            prefetchImageUrls(
                context,
                urls,
                if (isWide) wideWPx else posterWPx,
                if (isWide) wideHPx else posterHPx,
                maxCount = 4,
            )
        }
    }
    val firstFocusableIndex = keys.indexOfFirst { it != null }.takeIf { it >= 0 }
    val firstFocusableKey = firstFocusableIndex?.let { keys[it] }
    val hasRows = firstFocusableIndex != null
    var started by rememberSaveable { mutableStateOf(false) }
    var userMoved by rememberSaveable { mutableStateOf(false) }

    // Pe TV focusul pornește mereu pe primul rând focusabil de sus (Continuă vizionarea), nu pe Filme populare:
    // dacă catalogul apare înaintea rândurilor personale sau acestea poposesc ulterior, readucem lista la 0
    // cât timp utilizatorul nu a navigat deja în jos.
    if (spec.isTv) {
        LaunchedEffect(personalReady, hasRows, returning, splashVisible) {
            if (splashVisible || started) return@LaunchedEffect
            if (returning != null) {
                started = true
                return@LaunchedEffect
            }
            if (!hasRows) return@LaunchedEffect
            if (!personalReady) delay(PERSONAL_WAIT_MS)
            started = true
            if (!userMoved) {
                listState.scrollToItem(0)
                withFrameNanos { }
                runCatching { listFocus.requestFocus() }
            }
        }
        LaunchedEffect(firstFocusableKey, started, userMoved, returning, splashVisible) {
            if (splashVisible || !started || userMoved || returning != null || firstFocusableKey == null) return@LaunchedEffect
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(0)
            }
            withFrameNanos { }
            runCatching { listFocus.requestFocus() }
        }
    } else {
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress && listState.firstVisibleItemIndex > 0 }
                .distinctUntilChanged()
                .collect { if (it) userMoved = true }
        }
        LaunchedEffect(personalRows.firstOrNull()?.key, userMoved) {
            if (!userMoved && (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0)) {
                listState.scrollToItem(0)
            }
        }
    }
    // Lanț Back în 3 pași: element din rând -> începutul rândului -> începutul primului rând -> dialog ieșire.
    val rowHandles = remember { mutableStateMapOf<String, FixedFocusRowHandle>() }
    val currentKeys by rememberUpdatedState(keys)
    val currentFirstFocusableIndex by rememberUpdatedState(firstFocusableIndex)
    val currentFirstFocusableKey by rememberUpdatedState(firstFocusableKey)
    MainTabBackHandler(
        step1CanMoveToRowStart = {
            if (spec.isTv) {
                rowHandles.values.firstOrNull { it.hasFocus }?.let { !it.isAtStart } == true
            } else {
                rowHandles.values.any { it.isHorizontallyScrolled }
            }
        },
        onStep1RowStart = {
            val target = rowHandles.values.firstOrNull { it.hasFocus }
                ?: rowHandles.values.firstOrNull { it.isHorizontallyScrolled }
            target?.scrollToStartAndFocus()
        },
        step2CanMoveToTop = {
            if (spec.isTv) {
                val activeEntry = rowHandles.entries.firstOrNull { it.value.hasFocus }
                val activeRowIndex = activeEntry?.key?.let { currentKeys.indexOf(it) } ?: -1
                val firstIdx = currentFirstFocusableIndex
                listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0 ||
                    (activeRowIndex >= 0 && firstIdx != null && activeRowIndex > firstIdx)
            } else {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
            }
        },
        onStep2Top = {
            userMoved = false
            if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
                listState.scrollToItem(0)
                if (spec.isTv) withFrameNanos { }
            }
            if (spec.isTv) {
                val firstKey = currentFirstFocusableKey
                var firstHandle = firstKey?.let { rowHandles[it] }
                if (firstHandle == null && firstKey != null &&
                    firstKey != "personal" &&
                    !firstKey.startsWith("home-") &&
                    firstKey != "p_empty" &&
                    firstKey != "p_sync_failed"
                ) {
                    repeat(3) {
                        if (firstHandle == null) {
                            withFrameNanos { }
                            firstHandle = rowHandles[firstKey]
                        }
                    }
                }
                if (firstHandle != null) {
                    firstHandle.scrollToStartAndFocus()
                } else {
                    withFrameNanos { }
                    runCatching { listFocus.requestFocus() }
                }
            }
        },
    )

    CompositionLocalProvider(LocalHomeRowHandles provides rowHandles) {
    if (spec.isTv) {
        // Ca în AK VOD Hub: hero-ul stă fix sus și arată titlul cu focus; doar rândurile se derulează,
        // fiecare rând cu focus urcă întreg sub hero (derulare cu pivot). Hero-ul se micșorează cât să încapă
        // un rând întreg de postere dedesubt.
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Poziții fixe: fiecare rând are aceeași înălțime (titlu + cel mai înalt card + spațiu), deci titlul
            // rândului cu focus și titlul rândului următor stau mereu în același loc, oricare ar fi cardurile.
            val slot = tvHomeRowHeight(spec)
            val heroHeight = tvTitleHeroHeight(maxHeight, spec)
            val listHeight = maxHeight - heroHeight
            val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
            val canScrollOnEnter by rememberUpdatedState { index: Int ->
                started && (userMoved || firstFocusableIndex == null || index != firstFocusableIndex || listState.firstVisibleItemIndex != 0)
            }
            val nonStandardHeight = 168.dp
            val rows = remember(slot, listState, scope) {
                HomeRows(
                    slotHeight = slot,
                    state = listState,
                    scope = scope,
                    canScrollOnEnter = { canScrollOnEnter(it) },
                    rowHeightAt = { idx ->
                        val k = currentKeys.getOrNull(idx)
                        if (k == null || k == "personal" || k.startsWith("home-") || k == "p_empty" || k == "p_sync_failed") {
                            nonStandardHeight
                        } else {
                            slot
                        }
                    },
                )
            }
            val returningRow = keys.indexOf(returning?.homeRow).takeIf { returning?.homeRow != null }
            LaunchedEffect(returning, returningRow) {
                if (returningRow != null && returningRow >= 0 &&
                    (listState.firstVisibleItemIndex != returningRow || listState.firstVisibleItemScrollOffset != 0)
                ) {
                    listState.scrollToItem(returningRow)
                }
            }
            Column(Modifier.fillMaxSize()) {
                Hero(
                    catalog.hero,
                    viewModel,
                    heroHeight,
                    Modifier.fillMaxWidth().height(heroHeight),
                )
                // Se vede doar rândul cu focus și, dedesubt, titlul rândului următor (lista e exact atât de înaltă).
                FixedRowsScroll {
                    CompositionLocalProvider(LocalHomeRows provides rows) {
                        TrackScrollState({ listState.isScrollInProgress }) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(listHeight)
                                    .clipToBounds()
                                    .onPreviewKeyEvent { event ->
                                        if (rows.move(event, keys, animate)) {
                                            userMoved = true
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    .focusRequester(listFocus),
                                // Și ultimul rând poate urca sus.
                                contentPadding = PaddingValues(bottom = slot),
                            ) {
                                itemsIndexed(
                                    allRows,
                                    key = { _, row -> row.key },
                                    contentType = { _, row -> homeRowContentType(row) },
                                ) { index, row ->
                                    if (row.focusable) HomeRowFocus(row.key, index, row.content) else row.content()
                                }
                                item(key = "attribution", contentType = "attribution") { HomeAttribution(catalog) }
                            }
                        }
                    }
                }
            }
        }
    } else {
        TrackScrollState({ listState.isScrollInProgress }) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (catalog.hero.isNotEmpty()) {
                    item(key = "hero", contentType = "hero") { Hero(catalog.hero, viewModel, spec.heroHeight, Modifier.fillMaxWidth().height(spec.heroHeight)) }
                }
                items(allRows, key = { it.key }, contentType = { homeRowContentType(it) }) { it.content() }
                item(key = "attribution", contentType = "attribution") { HomeAttribution(catalog) }
            }
        }
    }
    }
}

private fun homeRowContentType(row: HomeRow): String = when {
    row.key == "p_continue_movies" || row.key == "p_continue_shows" || row.key == "p_up_next" -> "wide_row"
    row.key.startsWith("home-") || row.key == "personal" || row.key == "p_empty" || row.key == "p_sync_failed" -> "status"
    row.key.startsWith("p_") -> "personal_row"
    else -> "catalog_row"
}

@Composable
private fun HomeAttribution(catalog: HomeCatalog) {
    AttributionNote(
        includeWhatToWatch = catalog.rows.any { it.id == "service_voyo_RO" && it.items.isNotEmpty() },
        includeHomeCharts = true,
    )
}

@Composable
private fun CatalogHomeRow(
    row: CatalogRow,
    paging: HomeRowPaging?,
    openService: (String) -> Boolean,
    onLoadMore: () -> Unit,
) {
    val fallback = row.serviceFallback
    if (fallback == null) {
        val badge = row.service?.let {
            BadgeSpec.ConfirmedService(ServiceBadge(PosterBadge(it.packageName, it.label, it.id), it.market))
        }
        val rowHandle = rememberHomeRowHandle(LocalHomeRowKey.current ?: row.id)
        TitleRow(
            row.title,
            row.items,
            badge = badge,
            hasMore = paging?.hasMore == true,
            loadingMore = paging?.loading == true,
            onLoadMore = onLoadMore,
            rowHandle = rowHandle,
        )
        return
    }
    val context = LocalContext.current
    val padding = layoutSpec().screenPadding
    Column(Modifier.peekRow()) {
        SectionTitle(row.title)
        Column(
            Modifier.padding(horizontal = padding, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = {
                if (!openService(fallback.packageName)) {
                    android.widget.Toast.makeText(context, "Aplicația nu a putut fi deschisă.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }) {
                AppIconBadge(fallback.packageName, fallbackLabel = row.title)
                Spacer(Modifier.width(8.dp))
                Text("Deschide aplicația")
            }
            val status = when (fallback.reason) {
                ServiceCatalogStatus.CHECKING -> "Se verifică disponibilitatea titlurilor…"
                ServiceCatalogStatus.NO_PROVIDER -> "Sursa de catalog nu acoperă această bibliotecă."
                ServiceCatalogStatus.NO_TITLES -> "Nu sunt listate momentan titluri pentru această bibliotecă."
                ServiceCatalogStatus.UNAVAILABLE -> "Catalogul nu s-a putut încărca acum."
            }
            Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Hero-ul din Acasă, ca în AK VOD Hub: fără cadru propriu, peste fundalul panoramic al ecranului.
 * Arată titlul cu focus (poster sau „Continuă”), cu sigla lui; până atunci, titlurile promovate, pe rând.
 */
@Composable
private fun Hero(
    items: List<CatalogItem>,
    viewModel: HomeViewModel,
    heroHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val backdrop = LocalBackdrop.current
    var index by rememberSaveable { mutableIntStateOf(0) }
    val promoted = items.getOrNull(index.coerceIn(0, (items.size - 1).coerceAtLeast(0)))?.let { FocusedTitle.of(it) }
    var settledFocus by remember { mutableStateOf(backdrop?.focused) }
    var hasFocus by remember { mutableStateOf(backdrop?.focused != null) }
    // Evităm citirea directă a focusului în compoziție și așteptăm stabilizarea înainte să decodăm fundalul.
    LaunchedEffect(backdrop) {
        snapshotFlow { backdrop?.focused }.collectLatest { raw ->
            hasFocus = raw != null
            if (settledFocus != null && raw != null && settledFocus != raw) delay(85)
            settledFocus = raw
        }
    }
    val shown = settledFocus ?: promoted ?: return

    // Rotește titlurile promovate cât timp nu ai ales încă nimic cu focusul.
    LaunchedEffect(items.size, !hasFocus) {
        while (items.size > 1 && !hasFocus) {
            delay(12_000)
            index = (index + 1) % items.size
        }
    }
    LaunchedEffect(promoted?.id, !hasFocus) {
        if (backdrop != null && !hasFocus) backdrop.url = promoted?.backdropUrl
    }
    // Sigla: pe loc dacă e deja în cache; altfel se cere după
    // un focus scurt stabil (nu la fiecare poster peste care treci). Numele apare doar dacă titlul n-are siglă.
    val cached = remember(shown.kind, shown.id) { viewModel.cachedLogo(shown.kind, shown.id) }
    var fetched by remember(shown.kind, shown.id) { mutableStateOf<String?>(null) }
    if (cached == null) {
        LaunchedEffect(shown.kind, shown.id) {
            delay(120)
            fetched = viewModel.logo(shown.kind, shown.id).orEmpty()
        }
    }
    val logo = cached ?: fetched

    // Pe telefon, atingerea hero-ului deschide fișa (pe TV hero-ul doar arată titlul cu focus).
    Box(if (spec.isTv) modifier else modifier.clickable { actions.openTitle(shown.kind, shown.id) }) {
        if (backdrop == null) TitleBackdrop(shown.backdropUrl, Modifier.matchParentSize())
        TitleHero(
            title = shown.title,
            logoUrl = logo?.ifEmpty { null },
            pendingLogo = logo == null,
            heroHeight = heroHeight,
        ) { lines ->
            // Ca pe poster: notele, sigla aplicației / serviciului / cinema, apoi data sau episodul.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PosterRatings(shown.kind, shown.id, shown.rating)
                TitleBadge(shown.badge, shown.kind, shown.id)
                Text(
                    shown.meta,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (shown.overview.isNotBlank() || spec.isTv) {
                Text(
                    shown.overview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    minLines = if (spec.isTv) lines else 1,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Fără butoane: OK pe orice poster deschide fișa. Punctele arată titlurile promovate, pe rând.
            if (items.size > 1 && !hasFocus) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    items.indices.forEach { i ->
                        Box(
                            Modifier
                                .size(if (i == index) 10.dp else 6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (i == index) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                ),
                        )
                    }
                }
            }
        }
    }
}

/** Cât așteptăm rândurile personale înainte să punem focusul oricum (prima pornire, fără nimic salvat). */
private const val PERSONAL_WAIT_MS = 4_000L
