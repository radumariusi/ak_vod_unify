package ro.ak.vodunify.ui.library

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import ro.ak.vodunify.core.library.LibraryStats
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.tracking.SyncStatus
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.CARD_FOCUS_SCALE
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FixedFocusRowHandle
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.InfiniteRowEffect
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.LocalTitleLogo
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PlatformBadge
import ro.ak.vodunify.ui.components.PosterRatings
import ro.ak.vodunify.ui.components.PosterViewingStatus
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.TitleLogo
import ro.ak.vodunify.ui.components.animatedWidth
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringRowState
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.components.tvHomeRowHeight
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import ro.ak.vodunify.ui.navigation.MainTabBackHandler

/**
 * Lista mea: ce vrei să vezi, ce ai în curs (filme neterminate, seriale începute) și ce ai văzut,
 * pe rânduri orizontale pe categorii și tip (ca în Acasă). La seriale: progresul pe episoade.
 */
@Composable
fun LibraryScreen(viewModel: LibraryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.syncStatus.collectAsStateWithLifecycle()
    val driveBusy by viewModel.driveSyncBusy.collectAsStateWithLifecycle()
    val localBusy by viewModel.localSyncBusy.collectAsStateWithLifecycle()
    val syncMessage by viewModel.syncMessage.collectAsStateWithLifecycle()
    val uiMessage by viewModel.uiMessage.collectAsStateWithLifecycle()
    val surprise by viewModel.surprise.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val syncRunning = status is SyncStatus.Running || driveBusy || localBusy
    val context = LocalContext.current
    val actions = LocalCatalogActions.current
    var showSearchDialog by remember { mutableStateOf(false) }

    LaunchedEffect(uiMessage) {
        uiMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeUiMessage()
        }
    }

    LibraryRows(
        state = state,
        status = status,
        syncRunning = syncRunning,
        syncMessage = syncMessage,
        onOpenSearch = { showSearchDialog = true },
        viewModel = viewModel,
    )

    if (showSearchDialog) {
        LibrarySearchDialog(
            query = state.filter.query,
            onQueryChange = viewModel::setQuery,
            onDismiss = { showSearchDialog = false },
        )
    }

    surprise?.let { s ->
        SurpriseDialog(
            surprise = s,
            onOpen = {
                viewModel.dismissSurprise()
                s.item.tmdbId?.let { id -> actions.openTitle(s.item.kind, id) }
            },
            onAnother = viewModel::pickSurprise,
            onDismiss = viewModel::dismissSurprise,
        )
    }

    stats?.let { st ->
        StatsDialog(
            stats = st,
            onDismiss = viewModel::dismissStats,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LibraryHeaderActions(
    state: LibraryUiState,
    syncRunning: Boolean,
    compact: Boolean,
    onOpenSearch: () -> Unit,
    viewModel: LibraryViewModel,
    syncFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val gap = if (compact) 6.dp else 8.dp
    val actionsContent: @Composable () -> Unit = {
        OutlinedButton(
            onClick = viewModel::syncNow,
            enabled = !syncRunning,
            compact = compact,
            modifier = if (syncFocusRequester != null) Modifier.focusRequester(syncFocusRequester) else Modifier,
        ) { Text("Sincronizează") }
        if (syncRunning) {
            CircularProgressIndicator(
                Modifier.size(if (compact) 18.dp else 20.dp),
                strokeWidth = 2.dp,
            )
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
        OutlinedButton(
            onClick = viewModel::toggleOnlyOnMyServices,
            active = state.filter.onlyOnMyServices,
            compact = compact,
        ) { Text("Pe serviciile mele", maxLines = 1, softWrap = false) }
        OutlinedButton(
            onClick = onOpenSearch,
            active = state.filter.query.isNotBlank(),
            compact = compact,
            modifier = Modifier.widthIn(max = 180.dp),
        ) {
            Text(
                text = if (state.filter.query.isBlank()) "Caută" else "Caută: ${state.filter.query}",
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(
            onClick = viewModel::pickSurprise,
            compact = compact,
        ) { Text("Surprinde-mă", maxLines = 1, softWrap = false) }
        OutlinedButton(
            onClick = viewModel::loadStats,
            compact = compact,
        ) { Text("Statistici", maxLines = 1, softWrap = false) }
        if (state.filter != LibraryFilter()) {
            OutlinedButton(
                onClick = viewModel::resetFilters,
                compact = compact,
            ) { Text("Șterge") }
        }
    }

    if (compact) {
        Row(
            modifier = modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actionsContent()
        }
    } else {
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            actionsContent()
        }
    }
}

@Composable
private fun LibraryTvHeader(
    state: LibraryUiState,
    status: SyncStatus,
    syncRunning: Boolean,
    syncMessage: String?,
    syncFocusRequester: FocusRequester,
    onOpenSearch: () -> Unit,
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
                compact = true,
                onOpenSearch = onOpenSearch,
                viewModel = viewModel,
                syncFocusRequester = syncFocusRequester,
                modifier = Modifier.weight(1f),
            )
            if (state.total > 0) {
                Text(
                    "${state.total} titluri",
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

/** Lista mea pe rânduri orizontale, câte unul pe categorie și tip (ca în Acasă). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryRows(
    state: LibraryUiState,
    status: SyncStatus,
    syncRunning: Boolean,
    syncMessage: String?,
    onOpenSearch: () -> Unit,
    viewModel: LibraryViewModel,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val list = if (spec.isTv) {
        val prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 4) }
        rememberLazyListState(prefetchStrategy = prefetchStrategy)
    } else {
        rememberLazyListState()
    }
    val headerFocus = remember { FocusRequester() }
    val rowHandles = remember { mutableStateMapOf<String, FixedFocusRowHandle>() }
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
                val activeRow = rowHandles.values.firstOrNull { it.hasFocus }
                (activeRow != null && activeRow.isAtStart) ||
                    list.firstVisibleItemIndex > 0 ||
                    list.firstVisibleItemScrollOffset > 0
            } else {
                list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0
            }
        },
        onStep2Top = {
            if (list.firstVisibleItemIndex != 0 || list.firstVisibleItemScrollOffset != 0) {
                list.scrollToItem(0)
            }
            if (spec.isTv) {
                withFrameNanos { }
                runCatching { headerFocus.requestFocus() }
            }
        },
    )

    Column(Modifier.fillMaxSize()) {
        // Fără titlul „Lista mea” deasupra primului rând (e deja fila curentă din meniu).
        if (spec.isTv) {
            LibraryTvHeader(state, status, syncRunning, syncMessage, headerFocus, onOpenSearch, viewModel)
        } else {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LibraryHeaderActions(
                    state = state,
                    syncRunning = syncRunning,
                    compact = false,
                    onOpenSearch = onOpenSearch,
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
            val emptyRowHeight = 56.dp
            val currentRows by rememberUpdatedState(state.rows)
            val rows = remember(rowHeight, emptyRowHeight, list, scope, spec.isTv) {
                HomeRows(
                    slotHeight = rowHeight,
                    state = list,
                    scope = scope,
                    visibleRows = if (spec.isTv) 2 else 1,
                    rowHeightAt = { idx ->
                        if (currentRows.getOrNull(idx)?.items?.isNotEmpty() == true) rowHeight else emptyRowHeight
                    },
                )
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
                                    Column(
                                        if (spec.isTv) Modifier.fillMaxWidth().height(emptyRowHeight)
                                        else Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                    ) {
                                        SectionTitle(row.title, compact = spec.isTv)
                                        EmptyWatchlist(Modifier.padding(horizontal = spec.screenPadding, vertical = 6.dp))
                                    }
                                } else HomeRowFocus(row.key, index) {
                                    val rowHandle = remember(row.key) { FixedFocusRowHandle() }
                                    DisposableEffect(rowHandles, row.key, rowHandle) {
                                        rowHandles[row.key] = rowHandle
                                        onDispose { rowHandles.remove(row.key, rowHandle) }
                                    }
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
                                            unfocusedWidth = spec.posterWidth,
                                            horizontalSpacing = rowSpacing(),
                                            topPadding = if (spec.isTv) 8.dp else 12.dp,
                                            bottomPadding = if (spec.isTv) 8.dp else 12.dp,
                                            isReturningTarget = returningIndex != null,
                                            returningIndex = returningIndex,
                                            handle = rowHandle,
                                        ) { focusRow ->
                                            itemsIndexed(row.items, key = { _, it -> it.key }, contentType = { _, _ -> "library_card" }) { idx, item ->
                                                LibraryCard(
                                                    item = item,
                                                    rowKey = row.key,
                                                    showFocusBorder = false,
                                                    focusRequester = focusRow.requester(idx),
                                                    modifier = focusRow.itemModifier(idx),
                                                    isTargetSlot = focusRow.rememberIsSlotActive(idx),
                                                    rowHasFocus = focusRow.rowHasFocus,
                                                    isEnteringRow = focusRow.isEntering,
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
    showFocusBorder: Boolean = true,
    focusRequester: FocusRequester = remember { FocusRequester() },
    modifier: Modifier = Modifier,
    isTargetSlot: Boolean = false,
    rowHasFocus: Boolean? = null,
    isEnteringRow: Boolean = false,
) {
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    val canExpand = spec.isTv
    var isFocused by remember { mutableStateOf(false) }
    val effectiveRowHasFocus = (rowHasFocus ?: isFocused) || isEnteringRow
    val expanded = canExpand && effectiveRowHasFocus && (isFocused || isTargetSlot)
    val widthState = androidx.compose.animation.core.animateDpAsState(
        targetValue = if (expanded) spec.cardWidth else spec.posterWidth,
        animationSpec = if (isEnteringRow) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(150),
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
    val cardModifier = if (spec.isTv) {
        modifier
            .onFocusChanged { isFocused = it.hasFocus }
            .height(spec.posterHeight)
            .animatedWidth(widthState)
    } else {
        modifier.size(spec.posterWidth, spec.posterHeight)
    }
    val asCatalogItem = remember(item) {
        item.tmdbId?.let { id ->
            ro.ak.vodunify.core.catalog.CatalogItem(
                id = id,
                kind = item.kind,
                title = item.title,
                year = null,
                overview = "",
                posterUrl = item.posterUrl,
                backdropUrl = item.backdropUrl,
                rating = item.rating,
            )
        }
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
        onLongClick = { asCatalogItem?.let(actions.titleMenu) },
        onPlay = { asCatalogItem?.let(actions.playTitle) },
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

@Composable
private fun LibrarySearchDialog(
    query: String,
    onQueryChange: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val close = {
        keyboard?.hide()
        onDismiss()
    }
    Dialog(onDismissRequest = close) {
        LaunchedEffect(Unit) {
            runCatching { focus.requestFocus() }
            keyboard?.show()
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.widthIn(max = 540.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Caută în Lista mea", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    placeholder = { Text("Titlu film sau serial") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onAny = { close() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = close) { Text("Gata") }
                    OutlinedButton(onClick = { onQueryChange("") }) { Text("Șterge") }
                }
            }
        }
    }
}

@Composable
private fun SurpriseDialog(
    surprise: SurpriseState,
    onOpen: () -> Unit,
    onAnother: () -> Unit,
    onDismiss: () -> Unit,
) {
    val openFocus = remember { FocusRequester() }
    val item = surprise.item
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(item.key) {
            runCatching { openFocus.requestFocus() }
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Surprinde-mă", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                    NetworkImage(
                        url = item.posterUrl,
                        contentDescription = item.title,
                        fallbackText = item.title,
                        targetSize = 112.dp to 168.dp,
                        modifier = Modifier.size(112.dp, 168.dp).clip(RoundedCornerShape(10.dp)),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val titleLine = listOfNotNull(item.title, surprise.year?.toString()).joinToString(" · ")
                        Text(
                            titleLine,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val meta = listOfNotNull(
                            item.kind.label,
                            item.rating?.let { "★ %.1f".format(it) },
                        ).joinToString(" · ")
                        if (meta.isNotBlank()) {
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        when {
                            surprise.loadingOverview -> Text(
                                "Se încarcă descrierea…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            surprise.overview.isNotBlank() -> Text(
                                surprise.overview,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onOpen, modifier = Modifier.focusRequester(openFocus)) { Text("Deschide") }
                    OutlinedButton(onClick = onAnother) { Text("Altul") }
                    OutlinedButton(onClick = onDismiss) { Text("Închide") }
                }
            }
        }
    }
}

@Composable
private fun StatsDialog(
    stats: LibraryStats,
    onDismiss: () -> Unit,
) {
    val closeFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) {
            runCatching { closeFocus.requestFocus() }
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Statistici vizionare", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                StatLine("Luna aceasta", "${stats.moviesThisMonth} filme · ${stats.episodesThisMonth} episoade")
                StatLine("Anul acesta", "${stats.moviesThisYear} filme · ${stats.episodesThisYear} episoade")
                StatLine("Total în istoric", "${stats.totalMovies} filme · ${stats.totalEpisodes} episoade")
                HorizontalDivider()
                Text("Top aplicații", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (stats.topApps.isEmpty()) {
                    Text(
                        "Nicio aplicație înregistrată încă.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    stats.topApps.forEachIndexed { idx, app ->
                        val unit = if (app.count == 1) "vizionare" else "vizionări"
                        StatLine("${idx + 1}. ${app.label}", "${app.count} $unit")
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(onClick = onDismiss, modifier = Modifier.focusRequester(closeFocus)) { Text("Închide") }
                }
            }
        }
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}
