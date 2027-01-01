package ro.ak.vodunify.ui.details

import ro.ak.vodunify.ui.components.PosterRatings
import ro.ak.vodunify.ui.components.PillRow
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import ro.ak.vodunify.core.calendar.omdb.OmdbExtras
import ro.ak.vodunify.core.catalog.Episode
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.Season
import ro.ak.vodunify.core.catalog.SeasonSummary
import ro.ak.vodunify.core.catalog.StudioRef
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleVideo
import ro.ak.vodunify.core.connector.EpisodeNumber
import ro.ak.vodunify.core.connector.ShowProgress
import ro.ak.vodunify.core.db.ResumePointEntity
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.playback.WatchOptions
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tracking.TitleTrackState
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.BadgeBackground
import ro.ak.vodunify.ui.components.BadgeHeight
import ro.ak.vodunify.ui.components.BadgeShape
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.CARD_FOCUS_SCALE
import ro.ak.vodunify.ui.components.ChoiceDialog
import ro.ak.vodunify.ui.components.ChoiceOption
import ro.ak.vodunify.ui.components.DetailsSectionScroll
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PersonRow
import ro.ak.vodunify.ui.components.PosterLabel
import ro.ak.vodunify.ui.components.RatingChip
import ro.ak.vodunify.ui.components.ImdbChip
import ro.ak.vodunify.ui.components.ExpandableText
import ro.ak.vodunify.ui.components.SectionTitle
import ro.ak.vodunify.ui.components.TextButton
import ro.ak.vodunify.ui.components.TitleBackdrop
import ro.ak.vodunify.ui.components.TitleLogo
import ro.ak.vodunify.ui.components.TitleHero
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.animateVerticalToWindow
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringRowState
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import ro.ak.vodunify.ui.theme.FocusFill
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.theme.OnFocusFill
import ro.ak.vodunify.ui.theme.PillShape
import ro.ak.vodunify.ui.watch.WatchChooserHost
import ro.ak.vodunify.ui.watch.WatchChooserViewModel
import ro.ak.vodunify.ui.watch.playbackRequest

@Composable
fun DetailsScreen(
    viewModel: DetailsViewModel = hiltViewModel(),
    chooser: WatchChooserViewModel = hiltViewModel(),
    onBackdropChange: ((String?) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Revenit din altă aplicație (ex. ai instalat un serviciu): recitim ce e instalat.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshInstalled() }
    val backdropUrl = (state as? LoadState.Data)?.value?.item?.backdropUrl
    if (onBackdropChange != null) {
        SideEffect { onBackdropChange(backdropUrl) }
        DisposableEffect(onBackdropChange) {
            onDispose { onBackdropChange(null) }
        }
    }
    when (val s = state) {
        LoadState.Loading -> LoadingPanel(Modifier.fillMaxSize())
        is LoadState.Failed -> ErrorPanel(s.error, onRetry = viewModel::retry)
        is LoadState.Data -> DetailsContent(s.value, viewModel, chooser, drawLocalBackdrop = onBackdropChange == null)
    }
    WatchChooserHost(chooser)
}

/**
 * Fișa titlului, ca în AK VOD Hub: fundalul titlului pe tot ecranul, sigla titlului sus, apoi descrierea,
 * unde îl vezi și acțiunile pe un singur rând, informații, distribuție și recomandări. Episoadele unui
 * serial au ecranul lor, grupate pe sezoane (butonul „Episoade”).
 */
@Composable
private fun DetailsContent(
    details: TitleDetails,
    viewModel: DetailsViewModel,
    chooser: WatchChooserViewModel,
    drawLocalBackdrop: Boolean,
) {
    val selectedSeason by viewModel.season.collectAsStateWithLifecycle()
    val episodes by viewModel.episodes.collectAsStateWithLifecycle()
    val connected by viewModel.trackerConnected.collectAsStateWithLifecycle()
    val progress by viewModel.showProgress.collectAsStateWithLifecycle()
    val watch by viewModel.watchOptions.collectAsStateWithLifecycle()
    val track by viewModel.trackState.collectAsStateWithLifecycle()
    val episodeDetailsState by viewModel.episodeDetails.collectAsStateWithLifecycle()
    val actions = LocalCatalogActions.current
    val watchedEpisodes = if (connected) progress?.watched.orEmpty() else emptySet()
    var showingEpisodes by rememberSaveable(details.item.mediaKey) { mutableStateOf(false) }
    var backFromEpisodes by rememberSaveable(details.item.mediaKey) { mutableStateOf(false) }

    LaunchedEffect(details.item.mediaKey) {
        if (details.item.kind == TitleKind.TV && selectedSeason == null) {
            val next = progress?.next?.season
            (details.seasons.firstOrNull { it.number == next } ?: details.seasons.firstOrNull())?.let { viewModel.selectSeason(it.number) }
        }
    }
    BackHandler(enabled = showingEpisodes) {
        showingEpisodes = false
        backFromEpisodes = true
    }

    Box(Modifier.fillMaxSize()) {
        if (drawLocalBackdrop) {
            TitleBackdrop(details.item.backdropUrl, Modifier.fillMaxSize(), opacity = 0.9f, settleMillis = 0)
        }
        if (showingEpisodes) {
            EpisodesPane(
                details = details,
                selected = selectedSeason,
                episodes = episodes,
                watched = watchedEpisodes,
                next = progress?.next?.let { n -> if (n.season != null && n.episode != null) EpisodeNumber(n.season, n.episode) else null },
                resume = track?.resume,
                canMark = connected,
                onSelectSeason = viewModel::selectSeason,
                onToggle = { ep -> viewModel.toggleEpisode(details, ep) },
                onMarkUpTo = { ep -> viewModel.markUpToEpisode(details, ep) },
                onToggleSeason = { n, seen -> viewModel.toggleSeason(details, n, seen) },
                onPlay = { ep ->
                    chooser.play(
                        details.playbackRequest(ep),
                        details.availability,
                        preferredApp = watch?.recommendedService?.app ?: watch?.recommendedPlayer,
                    )
                },
                onEpisodeDetails = { ep -> viewModel.openEpisodeDetails(details, ep) },
                message = viewModel.message.collectAsStateWithLifecycle().value,
                onBack = {
                    showingEpisodes = false
                    backFromEpisodes = true
                },
            )
        } else {
            Overview(
                details = details,
                viewModel = viewModel,
                watch = watch,
                track = track,
                connected = connected,
                progress = progress,
                focusEpisodes = backFromEpisodes,
                onFocused = { backFromEpisodes = false },
                onPlay = {
                    chooser.play(
                        details.playbackRequest(),
                        details.availability,
                        preferredApp = watch?.recommendedService?.app ?: watch?.recommendedPlayer,
                    )
                },
                onChoose = { chooser.open(details.playbackRequest(), details.availability) },
                onEpisodes = { showingEpisodes = true },
            )
        }
    }
    episodeDetailsState?.let { (ep, loadState) ->
        EpisodeDetailsDialog(
            showTitle = details.item.title,
            episode = ep,
            loadState = loadState,
            watched = EpisodeNumber(ep.season, ep.number) in watchedEpisodes,
            canMark = connected,
            onPlay = {
                viewModel.closeEpisodeDetails()
                chooser.play(
                    details.playbackRequest(ep),
                    details.availability,
                    preferredApp = watch?.recommendedService?.app ?: watch?.recommendedPlayer,
                )
            },
            onToggleWatched = { viewModel.toggleEpisode(details, ep) },
            onOpenPerson = { personId ->
                viewModel.closeEpisodeDetails()
                actions.openPerson(personId)
            },
            onDismiss = viewModel::closeEpisodeDetails,
        )
    }
}

@Composable
private fun Overview(
    details: TitleDetails,
    viewModel: DetailsViewModel,
    watch: WatchOptions?,
    track: TitleTrackState?,
    connected: Boolean,
    progress: ShowProgress?,
    focusEpisodes: Boolean,
    onFocused: () -> Unit,
    onPlay: () -> Unit,
    onChoose: () -> Unit,
    onEpisodes: () -> Unit,
) {
    val spec = layoutSpec()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val recs by viewModel.recsPaging.collectAsStateWithLifecycle()
    val omdbExtras by viewModel.omdbExtras.collectAsStateWithLifecycle()
    val liveOmdbExtras by viewModel.liveOmdbExtras.collectAsStateWithLifecycle()
    val playbackSettings by viewModel.playbackSettings.collectAsStateWithLifecycle()
    var showingMoreDetails by rememberSaveable(details.item.mediaKey) { mutableStateOf(false) }
    val compact = spec.isTv
    val btnPad = if (spec.isTv) PaddingValues(horizontal = 14.dp, vertical = 7.dp) else ButtonDefaults.ContentPadding
    val primaryFocus = remember { FocusRequester() }
    val episodesFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val isTvShow = details.item.kind == TitleKind.TV && details.seasons.isNotEmpty()
    val currentWatch by rememberUpdatedState(watch)
    val returning = returningFocus()
    if (spec.isTv) {
        LaunchedEffect(details.item.mediaKey, focusEpisodes) {
            if (!focusEpisodes && returning != null) return@LaunchedEffect
            if (!focusEpisodes) {
                withTimeoutOrNull(250L) { snapshotFlow { currentWatch != null }.first { it } }
            }
            withFrameNanos { }
            runCatching { if (focusEpisodes && isTvShow) episodesFocus.requestFocus() else primaryFocus.requestFocus() }
            if (focusEpisodes) onFocused()
        }
    }

    val recItems = recs.items.ifEmpty { details.recommendations }
    val collection = details.collection?.takeIf { it.parts.isNotEmpty() }
    val hasCast = details.cast.isNotEmpty()
    val hasCrew = details.crew.isNotEmpty()
    val hasCollection = collection != null
    val hasRecs = recItems.isNotEmpty()
    val hasStudios = details.studios.isNotEmpty()
    val lowerOrder = remember(hasCollection, hasCast, hasCrew, hasRecs, hasStudios) {
        listOfNotNull(
            "collection".takeIf { hasCollection },
            "cast".takeIf { hasCast },
            "crew".takeIf { hasCrew },
            "recs".takeIf { hasRecs },
            "studios".takeIf { hasStudios },
        )
    }
    var firstLowerIndex by remember(details.item.mediaKey) { mutableIntStateOf(0) }
    var focusedSection by rememberSaveable(details.item.mediaKey) { mutableStateOf("top") }
    val activeSection = remember(details.item.mediaKey) { mutableStateOf("top") }
    val enterSection: (String) -> Unit = remember(details.item.mediaKey) {
        { section ->
            activeSection.value = section
            focusedSection = section
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val topMinHeight = if (spec.isTv) maxHeight else 0.dp
        val heroHeight = if (spec.isTv) 176.dp else 0.dp
        val sectionHeight = if (spec.isTv) (maxHeight / 2).coerceAtLeast(224.dp) else Dp.Unspecified
        val lowerBoxMod = if (spec.isTv) Modifier.fillMaxWidth().height(sectionHeight).clipToBounds() else Modifier.fillMaxWidth()
        if (spec.isTv) {
            val density = LocalDensity.current
            val topHeightPx = with(density) { maxHeight.toPx() }
            val sectionHeightPx = with(density) { sectionHeight.toPx() }
            val animate by ro.ak.vodunify.core.prefs.UiPrefs.rowAnimation.collectAsStateWithLifecycle()
            LaunchedEffect(focusedSection, lowerOrder) {
                val target = if (focusedSection == "top") {
                    firstLowerIndex = 0
                    0
                } else {
                    val pos = lowerOrder.indexOf(focusedSection)
                    if (pos < 0) return@LaunchedEffect
                    val win = ro.ak.vodunify.ui.discover.discoverRowWindow(firstLowerIndex, pos, visibleRows = 2, totalRows = lowerOrder.size)
                    firstLowerIndex = win
                    1 + win
                }
                if (listState.firstVisibleItemIndex != target || listState.firstVisibleItemScrollOffset != 0) {
                    animateVerticalToWindow(
                        listState = listState,
                        targetIndex = target,
                        slotHeightPx = if (target == 0) topHeightPx else sectionHeightPx,
                        animate = animate,
                    )
                }
            }
        }
        DetailsSectionScroll(spec.isTv, inTopSection = { activeSection.value == "top" }) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().clipToBounds(),
                contentPadding = PaddingValues(top = if (spec.isTv) 0.dp else 4.dp, bottom = if (spec.isTv) 0.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(if (spec.isTv) 0.dp else 12.dp),
            ) {
                item(key = "top", contentType = "top") {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = topMinHeight)
                            .tvSectionFocus(spec.isTv, "top", enterSection),
                        verticalArrangement = Arrangement.spacedBy(if (spec.isTv) 6.dp else 12.dp),
                    ) {
                        DetailsHero(details, heroHeight, omdbExtras)
                        Header(details, watch, playbackSettings, Modifier.padding(horizontal = spec.screenPadding)) {
                            PrimaryActions(watch, primaryFocus, compact, btnPad, onPlay, onChoose)
                            if (isTvShow) {
                                OutlinedButton(
                                    onClick = onEpisodes,
                                    modifier = Modifier.focusRequester(episodesFocus),
                                    compact = compact,
                                    contentPadding = btnPad,
                                ) {
                                    Text("Episoade", maxLines = 1, softWrap = false)
                                }
                            }
                            if (connected) {
                                val inList = track?.inMyList == true
                                OutlinedButton(
                                    onClick = { viewModel.toggleWatchlist(details) },
                                    active = inList,
                                    compact = compact,
                                    contentPadding = btnPad,
                                ) {
                                    Text(
                                        if (inList) (if (compact) "✓ Lista mea" else "✓ În Lista mea") else "+ Lista mea",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                                // Starea, ca la Lista mea: „✓ Văzut” când e văzut, „Văzut” când nu; apăsarea o schimbă.
                                if (details.item.kind == TitleKind.MOVIE) {
                                    WatchedToggle(
                                        watched = track?.watched == true,
                                        watchedLabel = "✓ Văzut",
                                        unwatchedLabel = if (compact) "Văzut" else "Marchează văzut",
                                        compact = compact,
                                        contentPadding = btnPad,
                                    ) { viewModel.toggleWatched(details) }
                                } else if (isTvShow) {
                                    val seriesWatched = track?.resume == null && progress?.let { it.aired > 0 && it.completed >= it.aired } == true
                                    WatchedToggle(
                                        watched = seriesWatched,
                                        watchedLabel = "✓ Serial văzut",
                                        unwatchedLabel = if (compact) "Serial văzut" else "Marchează serialul văzut",
                                        compact = compact,
                                        contentPadding = btnPad,
                                    ) {
                                        viewModel.toggleSeries(details, seriesWatched)
                                    }
                                }
                            }
                            TrailerButton(details, compact = compact, contentPadding = btnPad)
                            OutlinedButton(
                                onClick = { showingMoreDetails = true },
                                compact = compact,
                                contentPadding = btnPad,
                            ) {
                                Text(if (compact) "Mai multe" else "Mai multe detalii", maxLines = 1, softWrap = false)
                            }
                        }
                        if (track != null || progress != null || message != null || busy) {
                            Column(Modifier.padding(horizontal = spec.screenPadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                trackSummary(details.item.kind == TitleKind.MOVIE, track, progress)?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                                }
                                message?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            }
                        }
                        InfoLines(details, omdbExtras, liveOmdbExtras, Modifier.padding(horizontal = spec.screenPadding))
                        if (spec.isTv) AttributionNote()
                    }
                }
                if (collection != null) {
                    item(key = "collection", contentType = "collection") {
                        Box(lowerBoxMod.tvSectionFocus(spec.isTv, "collection", enterSection)) {
                            TitleRow(
                                "Din colecția ${collection.name}",
                                collection.parts,
                                compactTitle = spec.isTv,
                                showTitleLogoOnFocus = true,
                            )
                        }
                    }
                }
                if (hasCast) {
                    item(key = "cast", contentType = "cast") {
                        Box(lowerBoxMod.tvSectionFocus(spec.isTv, "cast", enterSection)) {
                            PersonRow("Distribuție", details.cast, rowKey = "cast", compactTitle = spec.isTv)
                        }
                    }
                }
                if (hasCrew) {
                    item(key = "crew", contentType = "crew") {
                        Box(lowerBoxMod.tvSectionFocus(spec.isTv, "crew", enterSection)) {
                            PersonRow("Echipă", details.crew, rowKey = "crew", compactTitle = spec.isTv)
                        }
                    }
                }
                if (hasRecs) {
                    item(key = "recs", contentType = "recs") {
                        Box(lowerBoxMod.tvSectionFocus(spec.isTv, "recs", enterSection)) {
                            TitleRow(
                                "Recomandări",
                                recItems,
                                hasMore = recs.hasMore,
                                loadingMore = recs.loading,
                                onLoadMore = viewModel::loadMoreRecommendations,
                                compactTitle = spec.isTv,
                                showTitleLogoOnFocus = true,
                            )
                        }
                    }
                }
                if (hasStudios) {
                    item(key = "studios", contentType = "studios") {
                        Box(lowerBoxMod.tvSectionFocus(spec.isTv, "studios", enterSection)) {
                            StudioRow(details.studios)
                        }
                    }
                }
                if (!spec.isTv) item(key = "attribution", contentType = "attribution") { AttributionNote() }
            }
        }
    }
    if (showingMoreDetails) {
        TitleMoreDetailsDialog(
            details = details,
            omdbExtras = omdbExtras,
            liveOmdbExtras = liveOmdbExtras,
            onDismiss = { showingMoreDetails = false },
        )
    }
}

/** Văzut / nevăzut: plin cu „✓” când e văzut, contur când nu. */
@Composable
private fun WatchedToggle(
    watched: Boolean,
    watchedLabel: String = "✓ Văzut",
    unwatchedLabel: String = "Marchează văzut",
    compact: Boolean = false,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        active = watched,
        compact = compact,
        contentPadding = contentPadding,
        modifier = Modifier.semantics { stateDescription = if (watched) "Văzut" else "Nevăzut" },
    ) { Text(if (watched) watchedLabel else unwatchedLabel, maxLines = 1, softWrap = false) }
}

@Composable
private fun TrailerButton(
    details: TitleDetails,
    compact: Boolean = false,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
) {
    val videos = remember(details.videos, details.trailerYoutubeKey) {
        details.videos.ifEmpty {
            listOfNotNull(details.trailerYoutubeKey?.let { TitleVideo(it, "Trailer", "Trailer") })
        }
    }
    if (videos.isEmpty()) return
    var showDialog by remember { mutableStateOf(false) }
    var activeVideoKey by remember { mutableStateOf<String?>(null) }
    val primaryKey = videos.first().key
    if (videos.size == 1) {
        OutlinedButton(
            onClick = { activeVideoKey = primaryKey },
            compact = compact,
            contentPadding = contentPadding,
        ) {
            Text("Trailer", maxLines = 1, softWrap = false)
        }
    } else {
        var focused by remember { mutableStateOf(false) }
        val renderCard: @Composable () -> Unit = {
            FocusCard(
                onClick = { activeVideoKey = primaryKey },
                onLongClick = { showDialog = true },
                focusScale = 1f,
                showFocusBorder = false,
                shape = PillShape,
                modifier = Modifier
                    .onKeyEvent { event ->
                        if (event.type == KeyEventType.KeyUp && event.key == Key.Menu) {
                            showDialog = true
                            true
                        } else false
                    }
                    .onFocusChanged { focused = it.isFocused },
            ) {
                Box(
                    Modifier
                        .let {
                            if (compact) {
                                it
                            } else {
                                it.defaultMinSize(minWidth = ButtonDefaults.MinWidth, minHeight = ButtonDefaults.MinHeight)
                            }
                        }
                        .background(if (focused) FocusFill else GlassIdle)
                        .padding(contentPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Trailer",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (focused) OnFocusFill else Color.White,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (compact) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                renderCard()
            }
        } else {
            renderCard()
        }
    }
    if (showDialog) {
        ChoiceDialog(
            title = "Trailere și clipuri",
            options = videos.map { v ->
                ChoiceOption(
                    label = v.name,
                    detail = buildString {
                        append(videoTypeLabelRo(v.type))
                        if (v.official) append(" · Oficial")
                    },
                )
            },
            selected = null,
            onPick = { index ->
                videos.getOrNull(index)?.let { v ->
                    activeVideoKey = v.key
                }
            },
            onDismiss = { showDialog = false },
        )
    }
    activeVideoKey?.let { key ->
        YoutubePlayerDialog(videoKey = key, onDismiss = { activeVideoKey = null })
    }
}

private fun videoTypeLabelRo(type: String): String = when (type) {
    "Trailer" -> "Trailer"
    "Teaser" -> "Teaser"
    "Clip" -> "Clip"
    "Featurette" -> "Featurette"
    "Behind the Scenes" -> "În culise"
    else -> type
}

/**
 * Butonul principal pornește direct pe serviciul tău (ex. „Netflix (RO)”), altfel în playerul standard;
 * „Alege unde vezi” / „Alege” deschide lista cu toate variantele.
 */
@Composable
private fun PrimaryActions(
    watch: WatchOptions?,
    focus: FocusRequester,
    compact: Boolean,
    contentPadding: PaddingValues,
    onPlay: () -> Unit,
    onChoose: () -> Unit,
) {
    val target = watch?.recommendedService?.label ?: watch?.recommendedPlayer?.displayName
    val chooseLabel = if (compact) "Alege" else "Alege unde vezi"
    Button(
        onClick = if (target == null) onChoose else onPlay,
        modifier = Modifier.focusRequester(focus),
        compact = compact,
        contentPadding = contentPadding,
    ) {
        Icon(
            Icons.Filled.PlayArrow,
            contentDescription = null,
            modifier = if (compact) Modifier.size(18.dp) else Modifier,
        )
        Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
        Text(target ?: chooseLabel, maxLines = 1, softWrap = false)
    }
    if (target != null) {
        OutlinedButton(onClick = onChoose, compact = compact, contentPadding = contentPadding) {
            Text(chooseLabel, maxLines = 1, softWrap = false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailsHero(details: TitleDetails, heroHeight: Dp, omdbExtras: OmdbExtras?) {
    val item = details.item
    val meta = remember(details) { metaLine(details) }
    val actions = LocalCatalogActions.current
    val genres = remember(details.genreItems) { details.genreItems.take(4) }
    TitleHero(item.title, details.logoUrl, heroHeight, Modifier.heightIn(min = heroHeight)) { lines ->
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PosterRatings(item.kind, item.id, item.rating, Modifier.align(Alignment.CenterVertically))
            omdbExtras?.rottenTomatoes?.let { rt ->
                CompactOmdbBadge("RT $rt%", Color(0xFFFA320A), "Rotten Tomatoes $rt%", Modifier.align(Alignment.CenterVertically))
            }
            omdbExtras?.metacritic?.let { mc ->
                CompactOmdbBadge("MC $mc", metacriticColor(mc), "Metacritic $mc", Modifier.align(Alignment.CenterVertically))
            }
            omdbExtras?.rated?.let { rated ->
                PosterLabel(rated, Modifier.align(Alignment.CenterVertically))
            }
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
        }
        if (genres.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                genres.forEach { genre ->
                    OutlinedButton(
                        onClick = { actions.openDiscoverGenre(genre) },
                        compact = true,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text(
                            genre.name,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        val text = item.overview.ifBlank { details.tagline.orEmpty() }
        if (text.isNotBlank()) ExpandableText(text, collapsedLines = lines)
    }
}

@Composable
private fun CompactOmdbBadge(text: String, accent: Color, description: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .height(BadgeHeight)
            .background(BadgeBackground, BadgeShape)
            .padding(horizontal = 4.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(Modifier.size(6.dp).background(accent, RoundedCornerShape(2.dp)))
        Text(
            text,
            fontSize = 10.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1,
        )
    }
}

private fun metacriticColor(score: Int): Color = when {
    score >= 61 -> Color(0xFF66CC33)
    score >= 40 -> Color(0xFFFFCC33)
    else -> Color(0xFFFF0000)
}

private fun Modifier.tvSectionFocus(isTv: Boolean, name: String, onEnter: (String) -> Unit): Modifier =
    if (!isTv) this else onFocusChanged { if (it.hasFocus) onEnter(name) }.focusGroup()

@Composable
private fun Header(
    details: TitleDetails,
    watch: WatchOptions?,
    playbackSettings: PlaybackSettings,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (layoutSpec().isTv) 6.dp else 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions()
        }
        WhereToWatch(watch, details.availability, playbackSettings)
        details.nextEpisode?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        details.originalTitle?.let {
            Text("Titlu original: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal data class DigitalProvider(
    val provider: ProviderInfo,
    val market: Market,
)

internal fun extractDigitalProviders(
    availability: List<MarketAvailability>,
    playbackSettings: PlaybackSettings = PlaybackSettings(),
    limit: Int = 4,
): List<DigitalProvider> {
    if (availability.isEmpty() || limit <= 0) return emptyList()
    val marketOrder = listOf(Market.RO, Market.US)
    val ordered = marketOrder.mapNotNull { m -> availability.firstOrNull { it.market == m } } +
        availability.filter { it.market !in marketOrder }
    val seenIds = HashSet<Int>()
    val result = ArrayList<DigitalProvider>(limit)
    for (m in ordered) {
        for (p in m.rent + m.buy) {
            val service = StreamingService.fromProvider(p.id, p.name)
            if (service != null && m.market != playbackSettings.marketOf(service)) continue
            if (seenIds.add(p.id)) {
                result += DigitalProvider(p, m.market)
                if (result.size >= limit) return result
            }
        }
    }
    return result
}

/**
 * Unde e titlul, doar în bibliotecile tale (fiecare serviciu în țara setată, RO sau US): serviciile tale pe care
 * îl găsești; dacă nu e pe niciunul, unde se găsește (neinstalat) și playerul în care îl poți porni.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhereToWatch(
    watch: WatchOptions?,
    availability: List<MarketAvailability>,
    playbackSettings: PlaybackSettings,
) {
    watch ?: return
    val spec = layoutSpec()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val limit = if (spec.isTv) 3 else 4
    val digital = remember(availability, playbackSettings, limit) {
        extractDigitalProviders(availability, playbackSettings, limit = limit)
    }
    Column(verticalArrangement = Arrangement.spacedBy(if (spec.isTv) 4.dp else 6.dp)) {
        when {
            watch.services.isNotEmpty() -> FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Pe serviciile tale:", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.align(Alignment.CenterVertically))
                watch.services.forEach { s -> ServiceBadge(s.provider.logoUrl, s.label, Modifier.align(Alignment.CenterVertically)) }
            }
            watch.elsewhere.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Nu e pe serviciile tale. Se găsește pe:", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.align(Alignment.CenterVertically))
                    watch.elsewhere.forEach { s -> ServiceBadge(s.provider.logoUrl, "${s.label} · neinstalat", Modifier.align(Alignment.CenterVertically)) }
                }
                playerHint(watch)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
            }
            else -> Text(
                listOfNotNull("Nu e pe niciun serviciu de streaming din bibliotecile tale (RO / US).", playerHint(watch)).joinToString(" "),
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        if (digital.isNotEmpty()) {
            if (spec.isTv) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Disponibil digital (închiriere / cumpărare):",
                        style = MaterialTheme.typography.bodyMedium,
                        color = muted,
                        maxLines = 1,
                        softWrap = false,
                    )
                    digital.forEach { d -> ServiceBadge(d.provider.logoUrl, "${d.provider.name} (${d.market.code})") }
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Disponibil digital (închiriere / cumpărare):", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.align(Alignment.CenterVertically))
                    digital.forEach { d -> ServiceBadge(d.provider.logoUrl, "${d.provider.name} (${d.market.code})", Modifier.align(Alignment.CenterVertically)) }
                }
            }
        }
    }
}

private fun playerHint(watch: WatchOptions): String? =
    watch.players.firstOrNull()?.let { "Îl poți porni în ${it.displayName}." }
        ?: "Instalează un player (Stremio, Nuvio, DebridStream…) ca să-l poți porni."

@Composable
private fun ServiceBadge(logo: String?, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f))
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        NetworkImage(logo, null, Modifier.size(24.dp).clip(MaterialTheme.shapes.small), fallbackText = null, targetSize = 32.dp to 32.dp, allowRgb565 = false)
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

internal fun metaLine(d: TitleDetails): String = listOfNotNull(
    if (d.item.kind == TitleKind.TV) {
        formatYearRange(d.releaseDate, d.lastAirDate, d.status) ?: d.item.year?.toString()
    } else {
        d.item.year?.toString()
    },
    d.item.kind.label,
    d.runtimeMinutes?.takeIf { it > 0 }?.let { m -> if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m" },
    d.seasonCount?.let { if (it == 1) "1 sezon" else "$it sezoane" },
    if (d.item.kind == TitleKind.TV) d.episodeCount?.takeIf { it > 0 }?.let { "$it ep." } else null,
    if (d.item.kind == TitleKind.TV) translateShowStatus(d.status) else null,
).joinToString(" · ")

private fun trackSummary(isMovie: Boolean, state: TitleTrackState?, progress: ShowProgress?): String? {
    val parts = mutableListOf<String>()
    state?.resume?.let { r ->
        val where = if (r.ref.type == "EPISODE" && r.ref.season != null && r.ref.episode != null) {
            "S${r.ref.season}E${r.ref.episode} "
        } else {
            ""
        }
        parts += "Început: $where" + (r.progress?.let { "${(it * 100).toInt()}%" } ?: "poziție necunoscută")
    }
    if (!isMovie && progress != null && progress.aired > 0) {
        parts += "Văzute ${progress.completed} din ${progress.aired} episoade"
        progress.next?.let { n ->
            val nextLabel = "Urmează S%02dE%02d".format(java.util.Locale.US, n.season, n.episode)
            parts += if (progress.isRewatch) "$nextLabel (Revizionare)" else nextLabel
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** Regia, scenariul, creatorii, studiourile, premiile și datele esențiale de producție, pe două coloane. */
@Composable
private fun InfoLines(
    details: TitleDetails,
    omdbExtras: OmdbExtras?,
    liveOmdbExtras: OmdbExtras? = null,
    modifier: Modifier = Modifier,
) {
    val isTv = layoutSpec().isTv
    val awards = (liveOmdbExtras?.awards ?: omdbExtras?.awards)?.trim()?.takeIf { it.isNotBlank() }
    val lines = remember(details.crew, details.studios, details.productionCountries, details.budget, details.revenue, details.networkNames, liveOmdbExtras?.boxOffice) {
        val list = details.crew
            .groupBy { it.role.orEmpty() }
            .filterKeys { it.isNotBlank() }
            .map { (role, people) -> role to people.take(3).joinToString(", ") { it.name } }
            .toMutableList()
        details.studios.takeIf { it.isNotEmpty() }?.let { s -> list += "Studiouri" to s.take(3).joinToString(", ") { it.name } }
        details.productionCountries.takeIf { it.isNotEmpty() }?.let { c ->
            list += "Țară" to c.take(2).joinToString(", ")
        }
        if (details.item.kind == TitleKind.MOVIE) {
            val budget = formatMoneyShort(details.budget)
            val rev = formatMoneyShort(details.revenue) ?: liveOmdbExtras?.boxOffice
            if (budget != null || rev != null) {
                val label = if (budget != null && rev != null) "Buget / Încasări" else if (budget != null) "Buget" else "Încasări"
                val value = listOfNotNull(budget, rev).joinToString(" / ")
                list += label to value
            }
        } else if (details.networkNames.isNotEmpty()) {
            list += "Rețea" to details.networkNames.take(2).joinToString(", ")
        }
        list
    }
    if (awards == null && lines.isEmpty()) return
    Column(modifier.widthIn(max = 1000.dp), verticalArrangement = Arrangement.spacedBy(if (isTv) 4.dp else 6.dp)) {
        Text("Informații", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        awards?.let { value ->
            Row(Modifier.fillMaxWidth()) {
                Text(
                    "🏆 Premii: ",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFF5C518),
                )
                Text(
                    value,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = if (isTv) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        lines.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                pair.forEach { (label, value) ->
                    Row(Modifier.weight(1f)) {
                        Text("$label: ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            value,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = if (isTv) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

// ---------- Episoade, pe sezoane (ca în AK VOD Hub) ----------

@Composable
private fun EpisodesPane(
    details: TitleDetails,
    selected: Int?,
    episodes: LoadState<Season>?,
    watched: Set<EpisodeNumber>,
    next: EpisodeNumber?,
    resume: ResumePointEntity?,
    canMark: Boolean,
    onSelectSeason: (Int) -> Unit,
    onToggle: (Episode) -> Unit,
    onMarkUpTo: (Episode) -> Unit,
    onToggleSeason: (Int, Boolean) -> Unit,
    onPlay: (Episode) -> Unit,
    onEpisodeDetails: (Episode) -> Unit,
    message: String?,
    onBack: () -> Unit,
) {
    val spec = layoutSpec()
    val seasons = details.seasons
    val current = seasons.firstOrNull { it.number == selected } ?: seasons.firstOrNull() ?: return
    val watchedBySeason = remember(watched, seasons) {
        val limits = seasons.associate { it.number to it.episodeCount }
        val counts = HashMap<Int, Int>(seasons.size)
        watched.forEach { ep ->
            val limit = limits[ep.season]
            if (limit != null && ep.episode <= limit) {
                counts[ep.season] = (counts[ep.season] ?: 0) + 1
            }
        }
        counts
    }
    fun seasonLabel(s: SeasonSummary): String {
        val seen = watchedBySeason[s.number] ?: 0
        return if (seen > 0) "${s.name} · $seen/${s.episodeCount}" else "${s.name} · ${s.episodeCount} ep."
    }
    if (spec.isCompact) {
        Column(Modifier.fillMaxSize().padding(horizontal = spec.screenPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onBack) { Text("Înapoi la fișă") }
            Dropdown("Sezonul", current, seasons, ::seasonLabel, { onSelectSeason(it.number) })
            SeasonEpisodes(current, episodes, watched, next, resume, canMark, onToggle, onMarkUpTo, onToggleSeason, onPlay, onEpisodeDetails, message, Modifier.weight(1f))
        }
        return
    }
    Row(
        Modifier.fillMaxSize().padding(horizontal = spec.screenPadding, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(
            Modifier
                .weight(0.28f)
                .fillMaxHeight()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TitleLogo(details.item.title, details.logoUrl, height = 52.dp, maxWidth = 260.dp, textStyle = MaterialTheme.typography.titleLarge)
            Text(
                listOfNotNull(details.item.year?.toString(), if (seasons.size == 1) "1 sezon" else "${seasons.size} sezoane").joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onBack) { Text("Înapoi la fișă") }
            LazyColumn(
                state = rememberLazyListState(seasons.indexOf(current).coerceAtLeast(0)),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(seasons, key = { it.number }, contentType = { "season" }) { season ->
                    SeasonRow(seasonLabel(season), active = season.number == current.number) { onSelectSeason(season.number) }
                }
            }
        }
        SeasonEpisodes(current, episodes, watched, next, resume, canMark, onToggle, onMarkUpTo, onToggleSeason, onPlay, onEpisodeDetails, message, Modifier.weight(0.72f))
    }
}

@Composable
private fun SeasonRow(label: String, active: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    PillRow(onClick = onClick, active = active, modifier = Modifier.fillMaxWidth()) { focused ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    focused -> c.onSecondary
                    active -> c.onSurface
                    else -> c.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SeasonEpisodes(
    season: SeasonSummary,
    episodes: LoadState<Season>?,
    watched: Set<EpisodeNumber>,
    next: EpisodeNumber?,
    resume: ResumePointEntity?,
    canMark: Boolean,
    onToggle: (Episode) -> Unit,
    onMarkUpTo: (Episode) -> Unit,
    onToggleSeason: (Int, Boolean) -> Unit,
    onPlay: (Episode) -> Unit,
    onEpisodeDetails: (Episode) -> Unit,
    message: String?,
    modifier: Modifier,
) {
    Column(modifier.fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(season.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            val loaded = (episodes as? LoadState.Data)?.value?.takeIf { it.number == season.number }
            if (canMark && loaded != null) {
                val aired = ro.ak.vodunify.core.tracking.SeriesMarker.aired(loaded.episodes)
                if (aired.isNotEmpty() || loaded.episodes.any { EpisodeNumber(it.season, it.number) in watched }) {
                    val seasonWatched = loaded.episodes.isNotEmpty() && loaded.episodes.all { EpisodeNumber(it.season, it.number) in watched }
                    WatchedToggle(seasonWatched, watchedLabel = "✓ Sezon văzut", unwatchedLabel = "Marchează sezonul văzut") {
                        onToggleSeason(season.number, seasonWatched)
                    }
                }
            }
        }
        Box(Modifier.heightIn(min = 22.dp)) {
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        when (episodes) {
            null, LoadState.Loading -> LoadingPanel()
            is LoadState.Failed -> ErrorPanel(episodes.error, onRetry = null)
            is LoadState.Data -> if (episodes.value.number != season.number) {
                LoadingPanel()
            } else if (episodes.value.episodes.isEmpty()) {
                Text("Nu există episoade listate pentru acest sezon.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                key(episodes.value.number) {
                    EpisodeList(episodes.value.episodes, watched, next, resume, canMark, onToggle, onMarkUpTo, onPlay, onEpisodeDetails)
                }
            }
        }
    }
}

internal data class EpisodeResumeInfo(
    val progress: Float,
    val label: String,
)

internal fun episodeResumeInfo(episode: Episode, resume: ResumePointEntity?): EpisodeResumeInfo? {
    val r = resume ?: return null
    if (r.ref.type != "EPISODE" || r.ref.season != episode.season || r.ref.episode != episode.number) return null
    val prog = r.progress?.coerceIn(0f, 1f)
    val posMs = r.positionMs
    val runtime = episode.runtimeMinutes?.takeIf { it > 0 }
    val label = when {
        posMs != null && posMs > 0L -> "În curs · min. ${posMs / 60_000L}"
        prog != null && runtime != null -> "În curs · min. ${(prog * runtime).roundToInt()}"
        prog != null -> "În curs · ${(prog * 100).roundToInt()}%"
        else -> "În curs"
    }
    return EpisodeResumeInfo(progress = prog ?: 0f, label = label)
}

@Composable
private fun EpisodeList(
    list: List<Episode>,
    watched: Set<EpisodeNumber>,
    next: EpisodeNumber?,
    resume: ResumePointEntity?,
    canMark: Boolean,
    onToggle: (Episode) -> Unit,
    onMarkUpTo: (Episode) -> Unit,
    onPlay: (Episode) -> Unit,
    onEpisodeDetails: (Episode) -> Unit,
) {
    val spec = layoutSpec()
    // Focusul intră pe următorul episod de văzut (sau pe primul).
    val initial = remember(list, next) { list.indexOfFirst { EpisodeNumber(it.season, it.number) == next }.coerceAtLeast(0) }
    val focus = remember { FocusRequester() }
    val state = rememberLazyListState(initial)
    var menuEpisode by remember { mutableStateOf<Episode?>(null) }
    if (spec.isTv) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
    }
    LazyColumn(
        state = state,
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(list, key = { "ep_${it.season}_${it.number}" }, contentType = { "episode" }) { ep ->
            val number = EpisodeNumber(ep.season, ep.number)
            val resumeInfo = episodeResumeInfo(ep, resume)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EpisodeRow(
                    episode = ep,
                    watched = number in watched,
                    isNext = number == next,
                    resumeInfo = resumeInfo,
                    modifier = Modifier.weight(1f).then(if (ep == list.getOrNull(initial)) Modifier.focusRequester(focus) else Modifier),
                    onClick = { onPlay(ep) },
                    onLongClick = { menuEpisode = ep },
                )
                if (canMark) {
                    WatchedToggle(number in watched) { onToggle(ep) }
                }
            }
        }
    }
    menuEpisode?.let { ep ->
        val isWatched = EpisodeNumber(ep.season, ep.number) in watched
        val options = buildList {
            add(ChoiceOption("Redă"))
            add(ChoiceOption("Detalii episod"))
            if (canMark) {
                add(ChoiceOption(if (isWatched) "Marchează nevăzut" else "Marchează văzut"))
                add(ChoiceOption("Marchează văzut până la E%02d".format(ep.number)))
            }
        }
        ChoiceDialog(
            title = "S%02dE%02d · %s".format(ep.season, ep.number, ep.name),
            options = options,
            selected = null,
            onPick = { index ->
                when (index) {
                    0 -> onPlay(ep)
                    1 -> onEpisodeDetails(ep)
                    2 -> onToggle(ep)
                    3 -> onMarkUpTo(ep)
                }
            },
            onDismiss = { menuEpisode = null },
        )
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    watched: Boolean,
    isNext: Boolean,
    resumeInfo: EpisodeResumeInfo? = null,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    FocusCard(
        onClick = onClick,
        onLongClick = onLongClick,
        focusScale = 1.01f,
        shape = MaterialTheme.shapes.small,
        modifier = modifier,
    ) {
        Row(
            Modifier.fillMaxWidth().background(c.surface.copy(alpha = 0.92f)).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(136.dp).aspectRatio(16f / 9).clip(MaterialTheme.shapes.small)) {
                NetworkImage(
                    episode.stillUrl,
                    null,
                    Modifier.fillMaxSize(),
                    fallbackText = "E${episode.number}",
                    contentScale = ContentScale.Crop,
                    targetSize = 136.dp to 77.dp,
                )
                when {
                    watched -> Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(c.primary))
                    resumeInfo != null && resumeInfo.progress > 0f -> {
                        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = 0.6f))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(resumeInfo.progress.coerceIn(0f, 1f)).background(c.primary))
                        }
                    }
                }
            }
            Column(Modifier.weight(1f).heightIn(min = 70.dp), verticalArrangement = Arrangement.Center) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${episode.number}. ${episode.name}",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    // Notele episodului: TMDb și IMDb (IMDb doar cu cheia OMDb).
                    episode.rating?.let { RatingChip(it) }
                    episode.imdbRating?.let { ImdbChip(it) }
                    episode.runtimeMinutes?.takeIf { it > 0 }?.let { Text("$it min", style = MaterialTheme.typography.labelMedium) }
                }
                if (episode.overview.isNotBlank()) {
                    Text(episode.overview, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val info = listOfNotNull(
                    "Următorul de văzut".takeIf { isNext },
                    resumeInfo?.label,
                    "Văzut".takeIf { watched },
                    episode.airDate,
                ).joinToString(" · ")
                if (info.isNotEmpty()) {
                    Text(info, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

// ---------- Studiouri / rețele ----------

private val StudioLogoBg = Color(0xFFC2C8D2)
private val StudioLogoFocusedBg = Color(0xFFF6F8FC)
private val StudioLogoFocusInset = Color(0xFF0E1117)
private val StudioFallbackFocusedBg = Color(0xFF1E2330)
private val StudioCaptionBg = Color(0xDD0E1117)

@Composable
private fun StudioRow(studios: List<StudioRef>) {
    if (studios.isEmpty()) return
    val spec = layoutSpec()
    val actions = LocalCatalogActions.current
    // Format compact 16:9 aliniat cu raportul cardurilor landscape din aplicație.
    val cardW = if (spec.isTv) 144.dp else 128.dp
    val cardH = if (spec.isTv) 81.dp else 72.dp
    val rowKey = "studios"
    val state = rememberRestoringRowState(rowKey, studios) { "${it.kind}:${it.id}" }
    val returning = returningFocus()
    val homeRow = LocalHomeRowKey.current
    val returningIndex = remember(returning, homeRow, studios) {
        val target = returning?.takeIf { it.homeRow == homeRow }?.cardKey
            ?.takeIf { it.startsWith("$rowKey|") }
            ?.removePrefix("$rowKey|")
            ?: return@remember null
        studios.indexOfFirst { "${it.kind}:${it.id}" == target }.takeIf { it >= 0 }
    }
    Column {
        SectionTitle("Studiouri și rețele", compact = spec.isTv)
        FixedFocusRow(
            state = state,
            itemCount = studios.size,
            focusedWidth = cardW,
            focusedHeight = cardH,
            horizontalSpacing = rowSpacing(),
            topPadding = 9.dp,
            bottomPadding = 12.dp,
            isReturningTarget = returningIndex != null,
            returningIndex = returningIndex,
        ) { row ->
            itemsIndexed(studios, key = { _, it -> "${it.kind}:${it.id}" }, contentType = { _, _ -> "studio" }) { index, studio ->
                StudioCard(
                    studio = studio,
                    cardW = cardW,
                    cardH = cardH,
                    isTv = spec.isTv,
                    rowKey = rowKey,
                    showFocusBorder = false,
                    focusRequester = row.requester(index),
                    modifier = row.itemModifier(index),
                    onClick = { actions.openStudio(studio.kind, studio.id) },
                )
            }
        }
    }
}

@Composable
private fun StudioCard(
    studio: StudioRef,
    cardW: Dp,
    cardH: Dp,
    isTv: Boolean,
    rowKey: String,
    showFocusBorder: Boolean,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var loadFailed by remember(studio.logoUrl) { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val showLogo = studio.logoUrl != null && !loadFailed
    val cardShape = RoundedCornerShape(10.dp)
    val targetBg = when {
        showLogo && isFocused -> StudioLogoFocusedBg
        showLogo -> StudioLogoBg
        isFocused -> StudioFallbackFocusedBg
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val animatedBg by animateColorAsState(
        targetValue = targetBg,
        animationSpec = tween(durationMillis = 150),
        label = "studioCardBg",
    )
    val logoScale by animateFloatAsState(
        targetValue = if (isFocused) 1.12f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "studioLogoScale",
    )
    val logoAlpha by animateFloatAsState(
        targetValue = if (isFocused) 1f else 0.76f,
        animationSpec = tween(durationMillis = 150),
        label = "studioLogoAlpha",
    )
    FocusCard(
        onClick = onClick,
        modifier = modifier
            .size(cardW, cardH)
            .onFocusChanged { state ->
                isFocused = state.isFocused || state.hasFocus
            },
        shape = cardShape,
        restoreKey = "$rowKey|${studio.kind}:${studio.id}",
        focusScale = if (isTv) 1f else CARD_FOCUS_SCALE,
        showFocusBorder = showFocusBorder,
        focusRequester = focusRequester,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(cardShape)
                .background(animatedBg)
                .then(
                    if (isFocused && showLogo) {
                        Modifier.border(2.5.dp, StudioLogoFocusInset, cardShape)
                    } else {
                        Modifier
                    },
                )
                .clearAndSetSemantics { contentDescription = studio.name },
            contentAlignment = Alignment.Center,
        ) {
            if (showLogo) {
                NetworkImage(
                    url = studio.logoUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = 10.dp,
                            end = 10.dp,
                            top = 8.dp,
                            bottom = if (isFocused) 20.dp else 8.dp,
                        )
                        .graphicsLayer {
                            scaleX = logoScale
                            scaleY = logoScale
                            alpha = logoAlpha
                        },
                    contentScale = ContentScale.Fit,
                    placeholderColor = Color.Transparent,
                    targetSize = (cardW - 20.dp) to (cardH - 16.dp),
                    onError = { loadFailed = true },
                )
                if (isFocused) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(StudioCaptionBg)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = studio.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                StudioFallbackContent(studio.name, isTv = isTv, isFocused = isFocused)
            }
        }
    }
}

@Composable
private fun StudioFallbackContent(name: String, isTv: Boolean, isFocused: Boolean = false) {
    val muted = if (isFocused) Color.White.copy(alpha = 0.9f) else MaterialTheme.colorScheme.onSurfaceVariant
    val monogram = remember(name) { studioMonogram(name) }
    val showMonogram = monogram.isNotEmpty() && !monogram.equals(name.trim(), ignoreCase = true)
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = if (isTv) 12.dp else 8.dp, vertical = if (isTv) 10.dp else 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isTv) 6.dp else 4.dp, Alignment.CenterVertically),
    ) {
        if (showMonogram) {
            Box(
                Modifier
                    .background(if (isFocused) Color.White.copy(alpha = 0.18f) else muted.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = monogram,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isFocused) Color.White else muted,
                    maxLines = 1,
                )
            }
        }
        Text(
            text = name,
            style = MaterialTheme.typography.bodySmall,
            color = if (isFocused) Color.White else muted,
            textAlign = TextAlign.Center,
            maxLines = if (isTv) 3 else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun studioMonogram(name: String): String =
    name.trim()
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.take(1).uppercase() }
