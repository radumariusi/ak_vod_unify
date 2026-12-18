package ro.ak.vodunify.ui.search

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.core.content.ContextCompat
import java.util.Locale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverQuery
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
import ro.ak.vodunify.core.catalog.Genre
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.core.catalog.SearchResult
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FixedFocusRowHandle
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.IconButton
import ro.ak.vodunify.ui.components.InfiniteRowEffect
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.LocalHomeRowKey
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.OutlinedButton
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
import ro.ak.vodunify.ui.discover.DISCOVER_TV_FILTER_MAX_WIDTHS
import ro.ak.vodunify.ui.discover.DISCOVER_TV_FILTER_PADDING
import ro.ak.vodunify.ui.discover.DISCOVER_TV_RESET_MAX_WIDTH
import ro.ak.vodunify.ui.discover.DISCOVER_TV_RESET_PADDING
import ro.ak.vodunify.ui.discover.DISCOVER_TV_ROW_BOTTOM_PAD
import ro.ak.vodunify.ui.discover.DISCOVER_TV_ROW_TOP_PAD
import ro.ak.vodunify.ui.discover.discoverCountryCompactLabel
import ro.ak.vodunify.ui.discover.discoverGenreCompactLabel
import ro.ak.vodunify.ui.discover.discoverLanguageCompactLabel
import ro.ak.vodunify.ui.discover.discoverPeriodCompactLabel
import ro.ak.vodunify.ui.discover.discoverRatingCompactLabel
import ro.ak.vodunify.ui.discover.discoverServiceCompactLabel
import ro.ak.vodunify.ui.discover.discoverSortCompactLabel
import ro.ak.vodunify.ui.discover.discoverVotesCompactLabel
import ro.ak.vodunify.ui.discover.discoverRowWindow
import ro.ak.vodunify.ui.discover.discoverTvRowHeight
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import ro.ak.vodunify.ui.navigation.MainTabBackHandler
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.components.LogoText
import ro.ak.vodunify.ui.theme.PillShape

private val SEARCH_RATINGS = listOf<Int?>(null, 5, 6, 7, 8)

private val MicIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "Microphone",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 14f)
            curveTo(13.66f, 14f, 15f, 12.66f, 15f, 11f)
            verticalLineTo(5f)
            curveTo(15f, 3.34f, 13.66f, 2f, 12f, 2f)
            reflectiveCurveTo(9f, 3.34f, 9f, 5f)
            verticalLineTo(11f)
            curveTo(9f, 12.66f, 10.34f, 14f, 12f, 14f)
            close()
            moveTo(17.91f, 11f)
            curveTo(17.42f, 11f, 17.01f, 11.36f, 16.93f, 11.85f)
            curveTo(16.52f, 14.2f, 14.47f, 16f, 12f, 16f)
            reflectiveCurveTo(7.48f, 14.2f, 7.07f, 11.85f)
            curveTo(6.99f, 11.36f, 6.58f, 11f, 6.09f, 11f)
            curveTo(5.48f, 11f, 5f, 11.54f, 5.09f, 12.14f)
            curveTo(5.58f, 15.14f, 7.98f, 17.49f, 11f, 17.92f)
            verticalLineTo(20f)
            curveTo(11f, 20.55f, 11.45f, 21f, 12f, 21f)
            reflectiveCurveTo(13f, 20.55f, 13f, 20f)
            verticalLineTo(17.92f)
            curveTo(16.02f, 17.49f, 18.42f, 15.14f, 18.91f, 12.14f)
            curveTo(19f, 11.54f, 18.52f, 11f, 17.91f, 11f)
            close()
        }
    }.build()
}

internal object VoiceSearchHelper {
    fun pickBestResult(matches: List<String>?): String? =
        matches?.firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }

    fun errorMessageRo(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_NO_MATCH -> "Nu am înțeles. Încearcă din nou."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Nu s-a auzit nimic. Apasă și vorbește aproape de telecomandă."
        SpeechRecognizer.ERROR_AUDIO -> "Microfonul nu a putut înregistra sunetul."
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Lipsă conexiune la serviciul vocal."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Lipsește permisiunea pentru microfon."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Serviciul vocal este ocupat. Încearcă din nou."
        else -> "Recunoașterea vocală nu a reușit."
    }

    fun buildRecognizerIntent(
        packageName: String,
        localeTag: String?,
        prompt: String = "Spune un titlu sau un nume",
        partialResults: Boolean = true,
    ): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        if (partialResults) {
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        if (prompt.isNotBlank()) {
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        }
        localeTag?.trim()?.takeIf { it.isNotEmpty() }?.let { tag ->
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        }
    }
}

@Composable
fun SearchScreen(viewModel: SearchViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val spec = layoutSpec()
    val context = LocalContext.current
    val periods = remember { DiscoverPeriod.options() }
    val moviesHandle = rememberFixedFocusRowHandle()
    val showsHandle = rememberFixedFocusRowHandle()
    val peopleHandle = rememberFixedFocusRowHandle()

    val hasRecognizerService = remember(context) {
        runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }
    val hasSpeechActivity = remember(context) {
        runCatching {
            context.packageManager.resolveActivity(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0) != null
        }.getOrDefault(false)
    }
    val speechAvailable = hasRecognizerService || hasSpeechActivity
    var showVoiceDialog by remember { mutableStateOf(false) }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = VoiceSearchHelper.pickBestResult(
                result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS),
            )
            if (spoken != null) {
                viewModel.selectHistoryQuery(spoken)
            }
        }
    }

    val launchExternalVoice: (() -> Unit)? = if (hasSpeechActivity) {
        {
            val localeTag = Locale.getDefault().toLanguageTag().takeIf { it.isNotBlank() }
            val intent = VoiceSearchHelper.buildRecognizerIntent(
                packageName = context.packageName,
                localeTag = localeTag,
                partialResults = false,
            )
            runCatching { speechLauncher.launch(intent) }.onFailure {
                Toast.makeText(context, "Căutarea vocală nu este disponibilă.", Toast.LENGTH_SHORT).show()
            }
        }
    } else {
        null
    }

    val recordAudioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && hasRecognizerService) {
            showVoiceDialog = true
        } else if (launchExternalVoice != null) {
            launchExternalVoice()
        } else {
            Toast.makeText(context, "Permisiunea pentru microfon este necesară.", Toast.LENGTH_SHORT).show()
        }
    }

    val onVoiceSearch: (() -> Unit)? = if (speechAvailable) {
        {
            if (hasRecognizerService) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    showVoiceDialog = true
                } else {
                    recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            } else {
                launchExternalVoice?.invoke()
            }
        }
    } else {
        null
    }

    if (showVoiceDialog) {
        VoiceListeningDialog(
            onResult = { spoken ->
                showVoiceDialog = false
                viewModel.selectHistoryQuery(spoken)
            },
            onFallbackActivity = launchExternalVoice,
            onDismiss = { showVoiceDialog = false },
        )
    }

    if (spec.isTv) {
        SearchTvScreen(
            state = state,
            history = history,
            periods = periods,
            moviesHandle = moviesHandle,
            showsHandle = showsHandle,
            peopleHandle = peopleHandle,
            onVoiceSearch = onVoiceSearch,
            viewModel = viewModel,
        )
    } else {
        SearchTouchScreen(
            state = state,
            history = history,
            periods = periods,
            moviesHandle = moviesHandle,
            showsHandle = showsHandle,
            peopleHandle = peopleHandle,
            onVoiceSearch = onVoiceSearch,
            viewModel = viewModel,
        )
    }
}

/**
 * Căutare pe TV: caseta de căutare + toate filtrele din Descoperă (Ordine, Gen, Perioadă, Serviciu, Notă, Voturi, Țară, Limbă)
 * stau pe un singur rând orizontal derulabil pentru a preveni orice overflow pe ecran.
 * Dedesubt sunt rânduri orizontale independente (Filme, Seriale, Persoane) cu derulare infinită.
 * Rândurile cu 0 rezultate sunt ascunse complet pentru a preveni blocarea navigării verticale D-pad.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchTvScreen(
    state: SearchUiState,
    history: List<String>,
    periods: List<DiscoverPeriod>,
    moviesHandle: FixedFocusRowHandle,
    showsHandle: FixedFocusRowHandle,
    peopleHandle: FixedFocusRowHandle,
    onVoiceSearch: (() -> Unit)?,
    viewModel: SearchViewModel,
) {
    val spec = layoutSpec()
    val searchFocus = remember { FocusRequester() }
    val prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = 4) }
    val listState = rememberLazyListState(prefetchStrategy = prefetchStrategy)
    val returning = returningFocus()
    val genreOptions = remember(state.genres) { listOf<Genre?>(null) + state.genres }
    val serviceOptions = remember(state.services) { listOf<DiscoverService?>(null) + state.services }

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

    LaunchedEffect(state.query, state.filters) {
        if (listState.firstVisibleItemIndex != 0 || listState.firstVisibleItemScrollOffset != 0) {
            listState.scrollToItem(0)
        }
    }

    MainTabBackHandler(
        step1CanMoveToRowStart = {
            val activeRowHandle = when {
                moviesHandle.hasFocus -> moviesHandle
                showsHandle.hasFocus -> showsHandle
                peopleHandle.hasFocus -> peopleHandle
                else -> null
            }
            activeRowHandle != null && !activeRowHandle.isAtStart
        },
        onStep1RowStart = {
            val activeRowHandle = when {
                moviesHandle.hasFocus -> moviesHandle
                showsHandle.hasFocus -> showsHandle
                peopleHandle.hasFocus -> peopleHandle
                else -> null
            }
            activeRowHandle?.scrollToStartAndFocus()
        },
        step2CanMoveToTop = {
            val activeRowHandle = when {
                moviesHandle.hasFocus -> moviesHandle
                showsHandle.hasFocus -> showsHandle
                peopleHandle.hasFocus -> peopleHandle
                else -> null
            }
            val step1 = activeRowHandle != null && !activeRowHandle.isAtStart
            !step1 && (
                activeRowHandle != null ||
                    listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
                )
        },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                SearchBoxPill(
                    query = state.query,
                    onQueryChange = viewModel::onQueryChange,
                    onSubmit = viewModel::submit,
                    compact = true,
                    modifier = Modifier
                        .widthIn(min = 180.dp, max = 240.dp)
                        .focusRequester(searchFocus),
                )
                if (onVoiceSearch != null) {
                    IconButton(onClick = onVoiceSearch, compact = true) {
                        Icon(MicIcon, contentDescription = "Căutare vocală")
                    }
                }
                Dropdown(
                    label = null,
                    value = state.filters.sort,
                    options = DiscoverSort.entries,
                    optionLabel = { it.label },
                    buttonLabel = ::discoverSortCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[0],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { s -> viewModel.onSortChange(s) },
                    dialogTitle = "Ordinea",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = genreOptions.firstOrNull { it?.id == state.filters.genreId },
                    options = genreOptions,
                    optionLabel = { "Gen: " + (it?.name ?: "Oricare") },
                    buttonLabel = ::discoverGenreCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[1],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { g -> viewModel.onGenreChange(g?.id) },
                    dialogTitle = "Genul",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = periods.firstOrNull { it == state.filters.period } ?: DiscoverPeriod.ANY,
                    options = periods,
                    optionLabel = { "Perioada: ${it.label}" },
                    buttonLabel = ::discoverPeriodCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[2],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { p -> viewModel.onPeriodChange(p) },
                    dialogTitle = "Lansat în",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = serviceOptions.firstOrNull { it == state.filters.service },
                    options = serviceOptions,
                    optionLabel = { "Pe: " + (it?.label ?: "Oricare") },
                    buttonLabel = ::discoverServiceCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[3],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    optionDetail = { s -> s?.let { if (it.owned) "Serviciul tău" else "Neinstalat" } },
                    onSelect = { s -> viewModel.onServiceChange(s) },
                    dialogTitle = "Disponibil pe (în biblioteca ta)",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = state.filters.minRating,
                    options = SEARCH_RATINGS,
                    optionLabel = { "Nota: " + (it?.let { r -> "≥ $r" } ?: "Oricare") },
                    buttonLabel = ::discoverRatingCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[4],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { r -> viewModel.onRatingChange(r) },
                    dialogTitle = "Nota minimă TMDb",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = state.filters.minVotes,
                    options = DiscoverQuery.minVotesOptions,
                    optionLabel = { "Voturi: " + (it?.let { v -> "≥ $v" } ?: "Oricare") },
                    buttonLabel = ::discoverVotesCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[5],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { v -> viewModel.onVotesChange(v) },
                    dialogTitle = "Număr minim de voturi",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = DiscoverQuery.countries.firstOrNull { it.first == state.filters.country } ?: DiscoverQuery.countries.first(),
                    options = DiscoverQuery.countries,
                    optionLabel = { "Țara: ${it.second}" },
                    buttonLabel = ::discoverCountryCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[6],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { c -> viewModel.onCountryChange(c.first) },
                    dialogTitle = "Țara de origine",
                    compact = true,
                )
                Dropdown(
                    label = null,
                    value = DiscoverQuery.languages.firstOrNull { it.first == state.filters.language } ?: DiscoverQuery.languages.first(),
                    options = DiscoverQuery.languages,
                    optionLabel = { "Limba: ${it.second}" },
                    buttonLabel = ::discoverLanguageCompactLabel,
                    maxWidth = DISCOVER_TV_FILTER_MAX_WIDTHS[7],
                    contentPadding = DISCOVER_TV_FILTER_PADDING,
                    onSelect = { l -> viewModel.onLanguageChange(l.first) },
                    dialogTitle = "Limba originală",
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
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Scrie un titlu sau un nume, ori alege un gen, perioadă sau filtru ca să răsfoiești catalogul.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (history.isNotEmpty()) {
                        SearchHistorySection(
                            history = history,
                            compact = true,
                            onSelect = viewModel::selectHistoryQuery,
                            onClear = viewModel::clearHistory,
                        )
                    }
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
    history: List<String>,
    periods: List<DiscoverPeriod>,
    moviesHandle: FixedFocusRowHandle,
    showsHandle: FixedFocusRowHandle,
    peopleHandle: FixedFocusRowHandle,
    onVoiceSearch: (() -> Unit)?,
    viewModel: SearchViewModel,
) {
    val spec = layoutSpec()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val listState = rememberLazyListState()
    val genreOptions = remember(state.genres) { listOf<Genre?>(null) + state.genres }
    val serviceOptions = remember(state.services) { listOf<DiscoverService?>(null) + state.services }

    val movieItems: List<CatalogItem> = remember(state.movies.items) {
        state.movies.items.filterIsInstance<SearchResult.Title>().map { it.item }
    }
    val showItems: List<CatalogItem> = remember(state.shows.items) {
        state.shows.items.filterIsInstance<SearchResult.Title>().map { it.item }
    }
    val peopleItems: List<SearchResult.Person> = remember(state.people.items) {
        state.people.items.filterIsInstance<SearchResult.Person>()
    }

    MainTabBackHandler(
        step1CanMoveToRowStart = {
            moviesHandle.isHorizontallyScrolled ||
                showsHandle.isHorizontallyScrolled ||
                peopleHandle.isHorizontallyScrolled
        },
        onStep1RowStart = {
            val scrolledHandle = when {
                moviesHandle.isHorizontallyScrolled -> moviesHandle
                showsHandle.isHorizontallyScrolled -> showsHandle
                peopleHandle.isHorizontallyScrolled -> peopleHandle
                else -> null
            }
            scrolledHandle?.scrollToStartAndFocus()
        },
        step2CanMoveToTop = {
            !moviesHandle.isHorizontallyScrolled &&
                !showsHandle.isHorizontallyScrolled &&
                !peopleHandle.isHorizontallyScrolled &&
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
            item(key = "query", contentType = "query") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = viewModel::onQueryChange,
                        modifier = Modifier.weight(1f).widthIn(max = 900.dp),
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
                    if (onVoiceSearch != null) {
                        IconButton(onClick = onVoiceSearch) {
                            Icon(MicIcon, contentDescription = "Căutare vocală")
                        }
                    }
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
                            value = state.filters.sort,
                            options = DiscoverSort.entries,
                            optionLabel = { it.label },
                            dialogTitle = "Ordinea",
                            onSelect = { s -> viewModel.onSortChange(s) },
                        )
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
                            value = periods.firstOrNull { it == state.filters.period } ?: DiscoverPeriod.ANY,
                            options = periods,
                            optionLabel = { "Perioada: ${it.label}" },
                            onSelect = { p -> viewModel.onPeriodChange(p) },
                            dialogTitle = "Lansat în",
                        )
                        Dropdown(
                            label = null,
                            value = serviceOptions.firstOrNull { it == state.filters.service },
                            options = serviceOptions,
                            optionLabel = { "Pe: " + (it?.label ?: "Oricare") },
                            optionDetail = { s -> s?.let { if (it.owned) "Serviciul tău" else "Neinstalat" } },
                            onSelect = { s -> viewModel.onServiceChange(s) },
                            dialogTitle = "Disponibil pe (în biblioteca ta)",
                        )
                        Dropdown(
                            label = null,
                            value = state.filters.minRating,
                            options = SEARCH_RATINGS,
                            optionLabel = { "Nota: " + (it?.let { r -> "≥ $r" } ?: "Oricare") },
                            onSelect = { r -> viewModel.onRatingChange(r) },
                            dialogTitle = "Nota minimă TMDb",
                        )
                        Dropdown(
                            label = null,
                            value = state.filters.minVotes,
                            options = DiscoverQuery.minVotesOptions,
                            optionLabel = { "Voturi: " + (it?.let { v -> "≥ $v" } ?: "Oricare") },
                            onSelect = { v -> viewModel.onVotesChange(v) },
                            dialogTitle = "Număr minim de voturi",
                        )
                        Dropdown(
                            label = null,
                            value = DiscoverQuery.countries.firstOrNull { it.first == state.filters.country } ?: DiscoverQuery.countries.first(),
                            options = DiscoverQuery.countries,
                            optionLabel = { "Țara: ${it.second}" },
                            onSelect = { c -> viewModel.onCountryChange(c.first) },
                            dialogTitle = "Țara de origine",
                        )
                        Dropdown(
                            label = null,
                            value = DiscoverQuery.languages.firstOrNull { it.first == state.filters.language } ?: DiscoverQuery.languages.first(),
                            options = DiscoverQuery.languages,
                            optionLabel = { "Limba: ${it.second}" },
                            onSelect = { l -> viewModel.onLanguageChange(l.first) },
                            dialogTitle = "Limba originală",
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
                            "Scrie un titlu sau un nume, ori alege un gen, perioadă sau filtru ca să răsfoiești catalogul.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = spec.screenPadding, vertical = 8.dp),
                        )
                    }
                    if (history.isNotEmpty()) {
                        item(key = "history", contentType = "history") {
                            Box(Modifier.fillMaxWidth().padding(horizontal = spec.screenPadding, vertical = 4.dp)) {
                                SearchHistorySection(
                                    history = history,
                                    compact = false,
                                    onSelect = viewModel::selectHistoryQuery,
                                    onClear = viewModel::clearHistory,
                                )
                            }
                        }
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
                SearchPersonCard(
                    person = result.person,
                    knownFor = result.knownFor,
                    rowKey = title,
                    focusRequester = row.requester(index),
                    modifier = row.itemModifier(index),
                )
            }
        }
    }
}

private val PersonCardCornerShape = RoundedCornerShape(10.dp)
private val PersonCardScrim = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.45f to Color(0x66000000),
    1.0f to Color(0xEE000000),
)
private val PersonNameStyle = LogoText.copy(fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold)
private val PersonSubStyle = LogoText.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Normal)

private fun personInitials(name: String) =
    name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }

/**
 * Card dedicat pentru persoană în rândul de Căutare.
 * Afișează poza persoanei în interiorul FocusCard-ului de 112 × 168 dp (sau 84 × 126 dp pe touch),
 * iar în partea inferioară, peste un gradient vertical negru semi-transparent (scrim),
 * randează numele persoanei cu font semi-bold alb, 100% vizibil și protejat împotriva decupării.
 */
@Composable
private fun SearchPersonCard(
    person: PersonSummary,
    knownFor: String?,
    modifier: Modifier = Modifier,
    rowKey: String = "Persoane",
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val actions = LocalCatalogActions.current
    val spec = layoutSpec()
    val w = if (spec.isTv) spec.posterWidth else 84.dp
    val h = if (spec.isTv) spec.posterHeight else 84.dp * 1.5f

    FocusCard(
        onClick = { actions.openPerson(person.id) },
        modifier = modifier.size(w, h),
        shape = PersonCardCornerShape,
        restoreKey = "$rowKey|${person.id}|${person.role ?: knownFor}",
        focusScale = if (spec.isTv) 1f else 1.05f,
        showFocusBorder = true,
        focusRequester = focusRequester,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clearAndSetSemantics {
                    contentDescription = listOfNotNull(person.name, (person.role ?: knownFor)?.takeIf { it.isNotBlank() }).joinToString(", ")
                },
        ) {
            NetworkImage(
                url = person.profileUrl,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                fallbackText = personInitials(person.name),
                targetSize = w to h,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(PersonCardScrim)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = person.name,
                        color = Color.White,
                        style = PersonNameStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    val sub = (person.role ?: knownFor)?.takeIf { it.isNotBlank() }
                    if (sub != null) {
                        Text(
                            text = sub,
                            color = Color(0xFFCCCCCC),
                            style = PersonSubStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchHistorySection(
    history: List<String>,
    compact: Boolean,
    onSelect: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Căutări recente",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            OutlinedButton(onClick = onClear, compact = compact) {
                Text("Șterge istoricul")
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            history.forEach { entry ->
                OutlinedButton(
                    onClick = { onSelect(entry) },
                    compact = compact,
                ) {
                    Text(entry, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun VoiceListeningDialog(
    onResult: (String) -> Unit,
    onFallbackActivity: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnFallback by rememberUpdatedState(onFallbackActivity)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    var attempt by remember { mutableIntStateOf(0) }
    var listening by remember { mutableStateOf(true) }
    var partialText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var rmsLevel by remember { mutableFloatStateOf(0f) }
    var readyReported by remember { mutableStateOf(false) }

    val retryFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }

    DisposableEffect(attempt) {
        var disposed = false
        listening = true
        partialText = ""
        errorText = null
        rmsLevel = 0f
        readyReported = false

        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        if (recognizer == null) {
            currentOnDismiss()
            currentOnFallback?.invoke()
            return@DisposableEffect onDispose { }
        }

        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (disposed) return
                    readyReported = true
                    listening = true
                    errorText = null
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    if (!disposed) {
                        rmsLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    }
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    if (!disposed) listening = false
                }

                override fun onError(error: Int) {
                    if (disposed) return
                    listening = false
                    val shouldFallback = !readyReported &&
                        (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) &&
                        currentOnFallback != null
                    if (shouldFallback) {
                        currentOnDismiss()
                        currentOnFallback?.invoke()
                    } else {
                        errorText = VoiceSearchHelper.errorMessageRo(error)
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (disposed) return
                    listening = false
                    val best = VoiceSearchHelper.pickBestResult(
                        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                    )
                    if (best != null) {
                        currentOnResult(best)
                    } else {
                        errorText = VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_NO_MATCH)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (disposed) return
                    val partial = VoiceSearchHelper.pickBestResult(
                        partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                    )
                    if (partial != null) {
                        partialText = partial
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )

        val localeTag = Locale.getDefault().toLanguageTag().takeIf { it.isNotBlank() }
        val intent = VoiceSearchHelper.buildRecognizerIntent(
            packageName = context.packageName,
            localeTag = localeTag,
            partialResults = true,
        )
        runCatching { recognizer.startListening(intent) }.onFailure {
            if (!disposed) {
                if (currentOnFallback != null) {
                    currentOnDismiss()
                    currentOnFallback?.invoke()
                } else {
                    listening = false
                    errorText = VoiceSearchHelper.errorMessageRo(SpeechRecognizer.ERROR_CLIENT)
                }
            }
        }

        onDispose {
            disposed = true
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }

    Dialog(onDismissRequest = { currentOnDismiss() }) {
        LaunchedEffect(errorText) {
            withFrameNanos { }
            if (errorText != null) {
                runCatching { retryFocus.requestFocus() }
            } else {
                runCatching { cancelFocus.requestFocus() }
            }
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = c.surface,
            modifier = Modifier.widthIn(max = 500.dp).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val micScale = if (listening) 0.25f + 0.55f * rmsLevel else 0.14f
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .background(
                            (if (errorText != null) c.error else c.primary).copy(alpha = micScale),
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        MicIcon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Text(
                    text = when {
                        errorText != null -> errorText.orEmpty()
                        listening && readyReported -> "Ascult… vorbește acum"
                        listening -> "Inițializare microfon…"
                        else -> "Se procesează…"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                if (partialText.isNotBlank()) {
                    Text(
                        text = "„$partialText”",
                        style = MaterialTheme.typography.bodyLarge,
                        color = c.secondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                } else if (errorText == null) {
                    Text(
                        text = "Spune un titlu de film, serial sau numele unui actor",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (errorText != null) {
                        Button(
                            onClick = { attempt++ },
                            modifier = Modifier.focusRequester(retryFocus),
                        ) {
                            Text("Încearcă din nou")
                        }
                    }
                    OutlinedButton(
                        onClick = { currentOnDismiss() },
                        modifier = Modifier.focusRequester(cancelFocus),
                    ) {
                        Text("Anulează")
                    }
                }
            }
        }
    }
}
