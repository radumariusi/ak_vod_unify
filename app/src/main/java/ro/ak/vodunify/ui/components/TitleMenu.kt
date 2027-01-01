package ro.ak.vodunify.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.connector.ExternalIds
import ro.ak.vodunify.core.connector.MediaRef
import ro.ak.vodunify.core.connector.MediaType
import ro.ak.vodunify.core.playback.PlaybackRequest
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.tracking.TitleTrackState
import ro.ak.vodunify.core.tracking.TrackingRepository
import ro.ak.vodunify.ui.watch.playbackRequest
import javax.inject.Inject

/** Meniul rapid al unui titlu (apăsare lungă pe orice poster): redare, trailer, Lista mea, văzut, pagina titlului. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class TitleMenuViewModel @Inject constructor(
    private val tracking: TrackingRepository,
    private val seriesMarker: ro.ak.vodunify.core.tracking.SeriesMarker,
    private val correction: ro.ak.vodunify.core.scrobble.TitleCorrection,
    private val catalog: CatalogRepository,
    private val catalogPrefs: CatalogPreferences,
) : ViewModel() {
    data class WatchTarget(
        val request: PlaybackRequest,
        val availability: List<MarketAvailability>,
        val direct: Boolean,
        val preferredAppPackage: String? = null,
    )

    private val controller = TitleMenuController(
        scope = viewModelScope,
        titleState = { mediaKey -> tracking.titleState(mediaKey) },
        setInWatchlist = { ref, inList -> tracking.setInWatchlist(ref, inList) },
        setWatched = { ref, watched -> tracking.setWatched(ref, watched) },
        removeFromContinueWatching = { key -> tracking.removeFromContinueWatching(key) },
        markSeries = { item, watched -> seriesMarker.mark(item.id, item.title, item.year, null, watched) },
        loadDetails = { kind, id -> resolveDetails(kind, id) },
        skipRewatch = { key -> tracking.skipRewatch(key) },
    )

    /** „Titlu greșit”: lista de variante cu același nume (null = închisă). */
    data class FixUi(
        val item: CatalogItem,
        val resume: ro.ak.vodunify.core.db.ResumePointEntity?,
        val watched: Boolean,
        val name: String,
        val options: List<ro.ak.vodunify.core.scrobble.TitleCorrection.Option>? = null,
    )

    private val _fix = MutableStateFlow<FixUi?>(null)
    val fix: StateFlow<FixUi?> = _fix.asStateFlow()

    fun openFix() {
        val i = item.value ?: return
        val s = state.value
        close()
        val key = TitleMenuController.ref(i).titleKey
        val name = correction.searchName(key, i.title, s?.resume)
        val ui = FixUi(i, s?.resume, s?.watched == true, name)
        _fix.value = ui
        viewModelScope.launch {
            val current = s?.resume?.ref?.let { ro.ak.vodunify.core.tracking.TrackingEntities.media(it).itemKey } ?: key
            val options = runCatching { correction.options(name, current) }.getOrDefault(emptyList())
            if (_fix.value?.item?.mediaKey == i.mediaKey) _fix.value = ui.copy(options = options)
        }
    }

    fun closeFix() {
        _fix.value = null
    }

    fun chooseFix(option: ro.ak.vodunify.core.scrobble.TitleCorrection.Option) {
        val f = _fix.value ?: return
        _fix.value = null
        viewModelScope.launch {
            controller.postMessage(
                try {
                    correction.apply(TitleMenuController.ref(f.item), f.resume, f.watched, option.media, option.runtimeMs)
                    "Corectat: ${option.label}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "Eroare: ${e.message ?: e.javaClass.simpleName}"
                },
            )
        }
    }

    val item: StateFlow<CatalogItem?> = controller.item
    val state: StateFlow<TitleTrackState?> = controller.state
    val message: StateFlow<String?> = controller.message
    val watchRequest: StateFlow<WatchTarget?> = controller.watchRequest
    val trailerUrl: StateFlow<String?> = controller.trailerUrl
    val trailerKey: StateFlow<String?> = controller.trailerKey
    val confirmUnwatchSeries: StateFlow<CatalogItem?> = controller.confirmUnwatchSeries
    internal val rewatchInfo: StateFlow<TitleMenuController.RewatchMenuInfo?> = controller.rewatchInfo

    fun open(item: CatalogItem) = controller.open(item)
    fun openRewatch(item: CatalogItem, unwatchedNextCode: String?) = controller.openRewatch(item, unwatchedNextCode)
    fun skipRewatch() = controller.skipRewatch()
    fun close() = controller.close()
    fun toggleList() = controller.toggleList()
    fun toggleWatched() = controller.toggleWatched()
    fun markSeries(watched: Boolean) = controller.markSeries(watched)
    fun requestMarkSeriesUnwatched() = controller.requestMarkSeriesUnwatched()
    fun cancelMarkSeriesUnwatched() = controller.cancelMarkSeriesUnwatched()
    fun confirmMarkSeriesUnwatched() = controller.confirmMarkSeriesUnwatched()
    fun chooseWhere() = controller.chooseWhere()
    fun chooseWhereFor(item: CatalogItem) = controller.chooseWhereFor(item)
    fun playItem(
        item: CatalogItem,
        season: Int? = null,
        episode: Int? = null,
        episodeTitle: String? = null,
    ) = controller.playItem(item, season, episode, episodeTitle)
    fun openTrailer() = controller.openTrailer()
    fun removeFromContinue() = controller.removeFromContinue()
    fun consumeMessage() = controller.consumeMessage()
    fun consumeWatchRequest() = controller.consumeWatchRequest()
    fun consumeTrailerUrl() = controller.consumeTrailerUrl()
    fun consumeTrailerKey() = controller.consumeTrailerKey()

    private suspend fun resolveDetails(kind: TitleKind, id: Long): TitleDetails {
        val settings = catalogPrefs.settings.first()
        val cached = runCatching { catalog.cachedDetails(kind, id, settings) }.getOrNull()
        if (cached != null && cached.fresh) return cached.value
        return try {
            catalog.detailsFast(kind, id, settings)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            cached?.value ?: throw e
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class TitleMenuController(
    private val scope: CoroutineScope,
    private val titleState: (String) -> Flow<TitleTrackState?>,
    private val setInWatchlist: suspend (MediaRef, Boolean) -> Unit,
    private val setWatched: suspend (MediaRef, Boolean) -> Unit,
    private val removeFromContinueWatching: suspend (String) -> Unit,
    private val markSeries: suspend (CatalogItem, Boolean) -> Int,
    private val loadDetails: suspend (TitleKind, Long) -> TitleDetails,
    private val skipRewatch: (String) -> Unit = {},
) {
    data class RewatchMenuInfo(val unwatchedNextCode: String?)

    private val _item = MutableStateFlow<CatalogItem?>(null)
    val item: StateFlow<CatalogItem?> = _item.asStateFlow()

    private val _rewatchInfo = MutableStateFlow<RewatchMenuInfo?>(null)
    val rewatchInfo: StateFlow<RewatchMenuInfo?> = _rewatchInfo.asStateFlow()

    val state: StateFlow<TitleTrackState?> = _item
        .flatMapLatest { it?.let { i -> titleState(i.mediaKey) } ?: flowOf(null) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _watchRequest = MutableStateFlow<TitleMenuViewModel.WatchTarget?>(null)
    val watchRequest: StateFlow<TitleMenuViewModel.WatchTarget?> = _watchRequest.asStateFlow()

    private val _trailerUrl = MutableStateFlow<String?>(null)
    val trailerUrl: StateFlow<String?> = _trailerUrl.asStateFlow()

    private val _trailerKey = MutableStateFlow<String?>(null)
    val trailerKey: StateFlow<String?> = _trailerKey.asStateFlow()

    private val _confirmUnwatchSeries = MutableStateFlow<CatalogItem?>(null)
    val confirmUnwatchSeries: StateFlow<CatalogItem?> = _confirmUnwatchSeries.asStateFlow()

    private var mediaJob: Job? = null

    fun open(item: CatalogItem) {
        _confirmUnwatchSeries.value = null
        _rewatchInfo.value = null
        _item.value = item
    }

    fun openRewatch(item: CatalogItem, unwatchedNextCode: String?) {
        _confirmUnwatchSeries.value = null
        _rewatchInfo.value = RewatchMenuInfo(unwatchedNextCode)
        _item.value = item
    }

    fun skipRewatch() {
        val i = _item.value ?: return
        val info = _rewatchInfo.value
        close()
        skipRewatch(i.mediaKey)
        _message.value = if (!info?.unwatchedNextCode.isNullOrBlank()) {
            "„${i.title}”: sărit la ${info?.unwatchedNextCode}"
        } else {
            "Revizionare oprită pentru „${i.title}”"
        }
    }

    fun close() {
        _confirmUnwatchSeries.value = null
        _rewatchInfo.value = null
        _item.value = null
    }

    fun postMessage(text: String) {
        _message.value = text
    }

    fun toggleList() = act { i, s ->
        val inList = s?.inMyList == true
        setInWatchlist(ref(i), !inList)
        if (inList) "„${i.title}” scos din Lista mea" else "„${i.title}” adăugat în Lista mea"
    }

    fun toggleWatched() = act { i, s ->
        val watched = s?.watched == true
        setWatched(ref(i), !watched)
        if (watched) "„${i.title}” marcat ca nevăzut" else "„${i.title}” marcat ca văzut"
    }

    fun markSeries(watched: Boolean) = act { i, _ ->
        val n = markSeries(i, watched)
        if (watched) "„${i.title}”: $n episoade marcate ca văzute" else "„${i.title}” marcat ca nevăzut"
    }

    fun requestMarkSeriesUnwatched() {
        val i = _item.value ?: return
        if (i.kind != TitleKind.TV) return
        _confirmUnwatchSeries.value = i
    }

    fun cancelMarkSeriesUnwatched() {
        _confirmUnwatchSeries.value = null
    }

    fun confirmMarkSeriesUnwatched() {
        val i = _confirmUnwatchSeries.value ?: return
        _confirmUnwatchSeries.value = null
        _item.value = null
        scope.launch {
            _message.value = try {
                markSeries(i, false)
                "„${i.title}” marcat ca nevăzut"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Eroare: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun chooseWhere() {
        val i = _item.value ?: return
        close()
        chooseWhereFor(i)
    }

    fun chooseWhereFor(item: CatalogItem) {
        loadWatchTarget(item, season = null, episode = null, episodeTitle = null, direct = false)
    }

    fun playItem(
        item: CatalogItem,
        season: Int? = null,
        episode: Int? = null,
        episodeTitle: String? = null,
    ) {
        loadWatchTarget(item, season = season, episode = episode, episodeTitle = episodeTitle, direct = true)
    }

    fun openTrailer() {
        val i = _item.value ?: return
        close()
        mediaJob?.cancel()
        mediaJob = scope.launch {
            val details = runCatching { loadDetails(i.kind, i.id) }.getOrNull()
            val key = details?.videos?.firstOrNull()?.key ?: details?.trailerYoutubeKey
            if (!key.isNullOrBlank()) {
                _trailerKey.value = key
                _trailerUrl.value = "https://www.youtube.com/watch?v=$key"
            } else {
                _message.value = "Nu există trailer disponibil."
            }
        }
    }

    private fun loadWatchTarget(
        item: CatalogItem,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        direct: Boolean,
    ) {
        mediaJob?.cancel()
        mediaJob = scope.launch {
            try {
                val details = loadDetails(item.kind, item.id)
                val base = details.playbackRequest()
                val request = if (season != null && episode != null) {
                    base.copy(
                        type = PlaybackRequest.Type.EPISODE,
                        season = season,
                        episode = episode,
                        episodeTitle = episodeTitle ?: base.episodeTitle,
                    )
                } else {
                    base
                }
                _watchRequest.value = TitleMenuViewModel.WatchTarget(request, details.availability, direct = direct)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = if (direct) {
                    "Nu am putut porni redarea. Verifică conexiunea."
                } else {
                    "Nu am putut încărca opțiunile de redare. Verifică conexiunea."
                }
            }
        }
    }

    fun removeFromContinue() = act { i, _ ->
        removeFromContinueWatching(i.mediaKey)
        "„${i.title}” scos din Continuă vizionarea"
    }

    private fun act(block: suspend (CatalogItem, TitleTrackState?) -> String) {
        val i = _item.value ?: return
        val cached = state.value
        close()
        scope.launch {
            _message.value = try {
                val resolved = cached ?: runCatching { titleState(i.mediaKey).first() }.getOrNull()
                block(i, resolved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Eroare: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun consumeWatchRequest() {
        _watchRequest.value = null
    }

    fun consumeTrailerUrl() {
        _trailerUrl.value = null
    }

    fun consumeTrailerKey() {
        _trailerKey.value = null
        _trailerUrl.value = null
    }

    companion object {
        fun ref(i: CatalogItem) = MediaRef(
            type = if (i.kind == TitleKind.MOVIE) MediaType.MOVIE else MediaType.SHOW,
            ids = ExternalIds(tmdb = i.id),
            title = i.title,
            year = i.year,
        )
    }
}

@Composable
fun TitleMenuHost(viewModel: TitleMenuViewModel, onOpen: (TitleKind, Long) -> Unit) {
    val item by viewModel.item.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val fix by viewModel.fix.collectAsStateWithLifecycle()
    val confirmUnwatch by viewModel.confirmUnwatchSeries.collectAsStateWithLifecycle()
    val rewatchInfo by viewModel.rewatchInfo.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }
    fix?.let { FixDialog(it, viewModel) }
    confirmUnwatch?.let { target ->
        ConfirmUnwatchSeriesDialog(
            item = target,
            onConfirm = viewModel::confirmMarkSeriesUnwatched,
            onDismiss = viewModel::cancelMarkSeriesUnwatched,
        )
        return
    }
    val i = item ?: return
    val first = remember(i.mediaKey) { FocusRequester() }
    LaunchedEffect(i.mediaKey) { runCatching { first.requestFocus() } }
    AlertDialog(
        onDismissRequest = viewModel::close,
        // Deschis cu OK ținut apăsat: ridicarea lui nu trebuie să aleagă prima opțiune.
        modifier = Modifier.ignoreHeldOk(),
        title = { Text(i.title + (i.year?.let { " ($it)" } ?: "")) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val inList = state?.inMyList == true
                Button(onClick = viewModel::chooseWhere, modifier = Modifier.fillMaxWidth().focusRequester(first)) {
                    Text("Redă / Alege unde vezi")
                }
                OutlinedButton(onClick = viewModel::openTrailer, modifier = Modifier.fillMaxWidth()) {
                    Text("Trailer")
                }
                OutlinedButton(onClick = viewModel::toggleList, modifier = Modifier.fillMaxWidth()) {
                    Text(if (inList) "Scoate din Lista mea" else "+ Lista mea (De văzut)")
                }
                if (state?.resume != null) {
                    OutlinedButton(onClick = viewModel::removeFromContinue, modifier = Modifier.fillMaxWidth()) {
                        Text("Scoate din Continuă vizionarea")
                    }
                }
                val rewatch = rewatchInfo
                if (i.kind == TitleKind.TV && rewatch != null) {
                    val label = rewatch.unwatchedNextCode?.takeIf { it.isNotBlank() }
                        ?.let { "Sari la episoadele nevăzute ($it)" }
                        ?: "Oprește revizionarea"
                    OutlinedButton(onClick = viewModel::skipRewatch, modifier = Modifier.fillMaxWidth()) {
                        Text(label)
                    }
                }
                if (i.kind == TitleKind.MOVIE) {
                    OutlinedButton(onClick = viewModel::toggleWatched, modifier = Modifier.fillMaxWidth()) {
                        Text(if (state?.watched == true) "Marchează nevăzut" else "Marchează văzut")
                    }
                } else {
                    OutlinedButton(onClick = { viewModel.markSeries(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Marchează tot serialul văzut")
                    }
                    OutlinedButton(onClick = viewModel::requestMarkSeriesUnwatched, modifier = Modifier.fillMaxWidth()) {
                        Text("Marchează tot serialul nevăzut")
                    }
                }
                if (state?.resume != null || state?.watched == true) {
                    OutlinedButton(onClick = viewModel::openFix, modifier = Modifier.fillMaxWidth()) {
                        Text("Titlu greșit")
                    }
                }
                OutlinedButton(
                    onClick = {
                        viewModel.close()
                        onOpen(i.kind, i.id)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Deschide pagina titlului") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = viewModel::close) { Text("Închide") } },
    )
}

@Composable
private fun ConfirmUnwatchSeriesDialog(
    item: CatalogItem,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cancelFocus = remember(item.mediaKey) { FocusRequester() }
    LaunchedEffect(item.mediaKey) { runCatching { cancelFocus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.ignoreHeldOk(),
        title = { Text("Marchezi „${item.title}” nevăzut?") },
        text = { Text("Se șterg toate episoadele marcate ca văzute pentru acest serial din istoricul local.") },
        confirmButton = {
            OutlinedButton(onClick = onConfirm) {
                Text("Marchează nevăzut")
            }
        },
        dismissButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.focusRequester(cancelFocus),
            ) {
                Text("Renunță")
            }
        },
    )
}

/** Lista de variante cu același nume: episoade (serial + SxEy) și filme (cu anul). */
@Composable
private fun FixDialog(f: TitleMenuViewModel.FixUi, viewModel: TitleMenuViewModel) {
    val first = remember(f.item.mediaKey, f.options) { FocusRequester() }
    LaunchedEffect(f.item.mediaKey, f.options) { runCatching { first.requestFocus() } }
    AlertDialog(
        onDismissRequest = viewModel::closeFix,
        modifier = Modifier.ignoreHeldOk(),
        title = { Text("Ce ai văzut de fapt? („${f.name}”)") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val options = f.options
                when {
                    options == null -> Text("Caut titlurile cu numele ăsta…")
                    options.isEmpty() -> Text("N-am găsit alt film sau episod cu numele „${f.name}”.")
                    else -> options.forEachIndexed { index, o ->
                        OutlinedButton(
                            onClick = { viewModel.chooseFix(o) },
                            modifier = Modifier.fillMaxWidth().let { if (index == 0) it.focusRequester(first) else it },
                        ) { Text(o.label) }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = viewModel::closeFix, modifier = if (f.options.isNullOrEmpty()) Modifier.focusRequester(first) else Modifier) {
                Text("Renunță")
            }
        },
    )
}
