package ro.ak.vodunify.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.StudioDetails
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.animateVerticalToWindow
import ro.ak.vodunify.ui.components.layoutSpec

private val StudioLogoBg = Color(0xFFE6E8EC)

/** Pagina unui studio (companie de producție) sau a unei rețele TV. */
@Composable
fun StudioScreen(viewModel: StudioViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val movies by viewModel.moviesPaging.collectAsStateWithLifecycle()
    val shows by viewModel.showsPaging.collectAsStateWithLifecycle()
    when (val s = state) {
        LoadState.Loading -> LoadingPanel(Modifier.fillMaxSize())
        is LoadState.Failed -> ErrorPanel(s.error, onRetry = viewModel::retry)
        is LoadState.Data -> StudioContent(s.value, movies, shows, viewModel::loadMoreMovies, viewModel::loadMoreShows)
    }
}

@Composable
private fun StudioContent(
    studio: StudioDetails,
    moviesPaging: StudioViewModel.RowPaging,
    showsPaging: StudioViewModel.RowPaging,
    onLoadMoreMovies: () -> Unit,
    onLoadMoreShows: () -> Unit,
) {
    val spec = layoutSpec()
    val listState = rememberLazyListState()
    val movieItems = moviesPaging.items.ifEmpty { studio.movies }
    val showItems = showsPaging.items.ifEmpty { studio.shows }
    val hasMovies = movieItems.isNotEmpty()
    var targetIndex by remember(studio.ref.id) { mutableIntStateOf(0) }
    var scrollTick by remember(studio.ref.id) { mutableIntStateOf(0) }

    FixedRowsScroll(spec.isTv) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val rowHeight = if (spec.isTv) (maxHeight / 2).coerceAtLeast(214.dp) else androidx.compose.ui.unit.Dp.Unspecified
            val rowMod = if (spec.isTv) Modifier.fillMaxWidth().height(rowHeight).clipToBounds() else Modifier.fillMaxWidth()
            if (spec.isTv) {
                val rowHeightPx = with(LocalDensity.current) { rowHeight.toPx() }
                val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
                LaunchedEffect(scrollTick, animate) {
                    if (scrollTick > 0 && (listState.firstVisibleItemIndex != targetIndex || listState.firstVisibleItemScrollOffset != 0)) {
                        animateVerticalToWindow(listState, targetIndex, rowHeightPx, animate)
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = if (spec.isTv) 4.dp else 8.dp, bottom = if (spec.isTv) 0.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(if (spec.isTv) 0.dp else 16.dp),
            ) {
                item(key = "header") {
                    Row(
                        Modifier.padding(horizontal = spec.screenPadding, vertical = if (spec.isTv) 8.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (studio.ref.logoUrl != null) {
                            Box(
                                Modifier
                                    .size(
                                        width = if (spec.isTv) 160.dp else 176.dp,
                                        height = if (spec.isTv) 90.dp else 99.dp,
                                    )
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(StudioLogoBg),
                                contentAlignment = Alignment.Center,
                            ) {
                                NetworkImage(
                                    studio.ref.logoUrl,
                                    studio.ref.name,
                                    Modifier.fillMaxSize().padding(10.dp),
                                    contentScale = ContentScale.Fit,
                                    placeholderColor = Color.Transparent,
                                    targetSize = if (spec.isTv) (140.dp to 70.dp) else (156.dp to 79.dp),
                                )
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(studio.ref.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Text(
                                listOfNotNull(studio.ref.kind.label, studio.country, studio.headquarters).joinToString(" · "),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            studio.description?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.widthIn(max = 900.dp),
                                    maxLines = 5,
                                )
                            }
                        }
                    }
                }
                if (hasMovies) {
                    item(key = "movies") {
                        Box(rowMod.studioRowFocus(spec.isTv) { targetIndex = 1; scrollTick++ }) {
                            TitleRow(
                                "Filme",
                                movieItems,
                                hasMore = moviesPaging.hasMore,
                                loadingMore = moviesPaging.loading,
                                onLoadMore = onLoadMoreMovies,
                                compactTitle = spec.isTv,
                                showTitleLogoOnFocus = true,
                            )
                        }
                    }
                }
                if (showItems.isNotEmpty()) {
                    item(key = "shows") {
                        Box(rowMod.studioRowFocus(spec.isTv) { targetIndex = if (hasMovies) 2 else 1; scrollTick++ }) {
                            TitleRow(
                                "Seriale",
                                showItems,
                                hasMore = showsPaging.hasMore,
                                loadingMore = showsPaging.loading,
                                onLoadMore = onLoadMoreShows,
                                compactTitle = spec.isTv,
                                showTitleLogoOnFocus = true,
                            )
                        }
                    }
                }
                if (studio.movies.isEmpty() && studio.shows.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            "TMDb nu are titluri listate pentru ${studio.ref.name}.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = spec.screenPadding),
                        )
                    }
                }
                if (!spec.isTv) item(key = "attribution") { AttributionNote(includeJustWatch = false) }
            }
        }
    }
}

private fun Modifier.studioRowFocus(isTv: Boolean, onEnter: () -> Unit): Modifier =
    if (!isTv) this else onFocusChanged { if (it.hasFocus) onEnter() }.focusGroup()
