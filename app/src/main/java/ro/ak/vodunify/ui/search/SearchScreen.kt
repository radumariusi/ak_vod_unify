package ro.ak.vodunify.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import ro.ak.vodunify.ui.components.Dropdown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.ui.text.font.FontWeight
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.ui.components.rowSpacing
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import ro.ak.vodunify.ui.components.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import ro.ak.vodunify.ui.navigation.TabBackToStart
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.SearchFilters
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.catalog.SearchType
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.InfiniteGridEffect
import ro.ak.vodunify.ui.components.GridFocusScroll
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.PersonCard
import ro.ak.vodunify.ui.components.PosterCard
import ro.ak.vodunify.ui.components.TextInput
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.gridVerticalSpacing
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringGridState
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
                item(key = "query", span = { GridItemSpan(maxLineSpan) }, contentType = "query") {
                    if (spec.isTv) {
                        TextInput(
                            value = state.query,
                            onValueChange = viewModel::onQueryChange,
                            label = "Caută",
                            placeholder = "Un film, un serial sau o persoană",
                            imeAction = ImeAction.Search,
                            onDone = viewModel::submit,
                            modifier = Modifier.fillMaxWidth().widthIn(max = 900.dp),
                        )
                    } else {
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
