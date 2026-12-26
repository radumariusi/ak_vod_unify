package ro.ak.vodunify.ui.settings

import ro.ak.vodunify.ui.theme.RowShape
import ro.ak.vodunify.ui.theme.PillShape
import ro.ak.vodunify.ui.theme.GlassActive
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.OnOffDropdown
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import ro.ak.vodunify.ui.components.TextInput
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ro.ak.vodunify.ui.components.restoreCardFocus
import ro.ak.vodunify.ui.navigation.TabBackToStart
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.BuildConfig
import ro.ak.vodunify.core.connector.ExternalTrackers
import ro.ak.vodunify.core.prefs.ContentLanguage
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.update.UpdateState
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.FilterChip
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.TextButton
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.readable

/** Categoriile setărilor (stânga pe TV / tabletă, listă pe telefon). */
private enum class SettingsCategory(val title: String, val subtitle: String) {
    APP("Aplicație", "Versiune, actualizări, aplicațiile AK"),
    CATALOG("Catalog", "Limba, note IMDb (OMDb), disponibilitate extinsă"),
    INTERFACE("Interfață", "Derulare și iconițe pe postere"),
    APPS("Aplicații și servicii", "Ce citim din fiecare, biblioteci RO/US, playere"),
    PLAYBACK("Redare", "Player standard, unde se deschid serviciile"),
    SCROBBLER("AK Scrobbler", "Continuă vizionarea, automat"),
    IMPORT("Import istoric", "Netflix, Prime Video, fișiere CSV"),
    CALENDAR("Calendar", "Seriale urmărite, calitate"),
    BACKUP("Backup", "Google Drive"),
    ACCOUNTS("Conturi", "Trakt, SIMKL, publicare"),
    ;

    companion object {
        val visible: List<SettingsCategory> = entries.filter { it != ACCOUNTS || ExternalTrackers.ENABLED }
    }
}

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
    accounts: AccountsViewModel = hiltViewModel(),
) {
    val spec = layoutSpec()
    var selectedName by rememberSaveable { mutableStateOf(if (spec.isCompact) null else SettingsCategory.APP.name) }
    var focusedName by rememberSaveable { mutableStateOf(SettingsCategory.APP.name) }
    val selected = selectedName?.let { n -> SettingsCategory.entries.firstOrNull { it.name == n } }
    val categoryScroll = rememberScrollState()
    val contentScroll = rememberScrollState()
    if (spec.isTv) {
        LaunchedEffect(focusedName) {
            val target = focusedName
            if (target != selectedName) {
                delay(150)
                selectedName = target
            }
        }
    }
    LaunchedEffect(selectedName) {
        contentScroll.scrollTo(0)
    }
    TabBackToStart {
        selectedName = if (spec.isCompact) null else SettingsCategory.APP.name
        focusedName = SettingsCategory.APP.name
        categoryScroll.scrollTo(0)
        contentScroll.scrollTo(0)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (viewModel.update.value is UpdateState.NeedsInstallPermission) viewModel.onReturnedFromPermission()
    }

    if (spec.isCompact) {
        if (selected == null) {
            Column(
                Modifier.fillMaxSize().verticalScroll(categoryScroll).padding(horizontal = spec.screenPadding, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SettingsCategory.visible.forEach { cat ->
                    CategoryItem(cat, selected = false, selectOnFocus = false) { selectedName = cat.name }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().verticalScroll(contentScroll).padding(horizontal = spec.screenPadding, vertical = 8.dp)) {
                TextButton(onClick = { selectedName = null }) { Text("‹ Setări") }
                Text(selected.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                CategoryContent(selected, viewModel, accounts)
            }
        }
        return
    }

    val current = selected ?: SettingsCategory.APP
    val categoryRequesters = remember { SettingsCategory.visible.associateWith { FocusRequester() } }
    var inRightPane by remember { mutableStateOf(false) }
    BackHandler(enabled = spec.isTv && inRightPane) {
        runCatching { categoryRequesters[current]?.requestFocus() }
    }
    @OptIn(ExperimentalComposeUiApi::class)
    Row(Modifier.fillMaxSize().padding(start = spec.screenPadding, top = 16.dp)) {
        Column(
            Modifier
                .width(300.dp)
                .fillMaxHeight()
                .verticalScroll(categoryScroll)
                .focusProperties {
                    enter = { categoryRequesters[current] ?: FocusRequester.Default }
                }
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SettingsCategory.visible.forEach { cat ->
                // Pe TV, focusul alege categoria după o mică pauză (ca navigarea rapidă să nu monteze fiecare secțiune).
                val activeCat = if (spec.isTv) cat.name == focusedName else cat == current
                CategoryItem(
                    cat,
                    selected = activeCat,
                    selectOnFocus = spec.isTv,
                    modifier = Modifier
                        .focusRequester(categoryRequesters.getValue(cat))
                        .onPreviewKeyEvent { event ->
                            if (spec.isTv && event.type == KeyEventType.KeyDown && event.key == Key.DirectionRight) {
                                selectedName = cat.name
                            }
                            false
                        },
                    onFocusSelect = { focusedName = cat.name },
                    onSelect = {
                        focusedName = cat.name
                        selectedName = cat.name
                    },
                )
            }
        }
        Spacer(Modifier.width(24.dp))
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(contentScroll)
                .padding(end = spec.screenPadding, bottom = 24.dp)
                .onFocusChanged { inRightPane = it.hasFocus }
                .focusProperties {
                    exit = { direction ->
                        if (spec.isTv && direction == FocusDirection.Left) {
                            categoryRequesters[current] ?: FocusRequester.Default
                        } else {
                            FocusRequester.Default
                        }
                    }
                }
                .focusGroup(),
        ) {
            androidx.compose.runtime.key(current) {
                CategoryContent(current, viewModel, accounts)
            }
        }
    }
}

@Composable
private fun CategoryItem(
    cat: SettingsCategory,
    selected: Boolean,
    selectOnFocus: Boolean,
    modifier: Modifier = Modifier,
    onFocusSelect: () -> Unit = {},
    onSelect: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val c = MaterialTheme.colorScheme
    val bg = when {
        focused -> c.secondary
        selected -> GlassActive
        else -> Color.Transparent
    }
    val fg = if (focused) c.onSecondary else c.onSurface
    Row(
        modifier
            .restoreCardFocus("settings|${cat.name}")
            .fillMaxWidth()
            .clip(RowShape)
            .background(bg)
            .onFocusChanged { if (it.isFocused && selectOnFocus && !selected) onFocusSelect() }
            .clickable(interactionSource = interaction, indication = null, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(6.dp))
        Column {
            Text(cat.title, color = fg, fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold)
            Text(cat.subtitle, style = MaterialTheme.typography.bodySmall, color = if (focused) fg else c.onSurfaceVariant)
        }
    }
}

@Composable
private fun CategoryContent(cat: SettingsCategory, viewModel: SettingsViewModel, accounts: AccountsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        when (cat) {
            SettingsCategory.APP -> AppCategory(viewModel)
            SettingsCategory.CATALOG -> {
                OmdbKeySection()
                StreamingAvailabilityKeyCard(viewModel)
                CatalogCategory(viewModel)
            }
            SettingsCategory.INTERFACE -> {
                InterfaceCategory()
                PosterBadgesSection()
            }
            SettingsCategory.APPS -> AppsSection()
            SettingsCategory.PLAYBACK -> PlaybackSection()
            SettingsCategory.SCROBBLER -> ScrobblerSection()
            SettingsCategory.IMPORT -> ImportSection()
            SettingsCategory.CALENDAR -> CalendarSection()
            SettingsCategory.BACKUP -> BackupSection()
            SettingsCategory.ACCOUNTS -> {
                // Trakt/SIMKL ascunși implicit (vezi ExternalTrackers); codul rămâne.
                PublishSection()
                accounts.connectors.forEach { AccountCard(it, accounts) }
            }
        }
    }
}

@Composable
private fun AppCategory(viewModel: SettingsViewModel) {
    val spec = layoutSpec()
    val update by viewModel.update.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsCard("Aplicație") {
        Text("Versiune ${BuildConfig.VERSION_NAME} (cod ${BuildConfig.VERSION_CODE})")
        Text(
            if (spec.isTv) "Mod: Android TV (D-pad)" else "Mod: telefon/tabletă (touch)",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (BuildConfig.DEBUG) {
            SettingHint("Build de debug: actualizarea instalează varianta release, ca aplicație separată.")
        }
        Spacer(Modifier.height(8.dp))
        UpdatePanel(
            state = update,
            onCheck = viewModel::checkForUpdates,
            onInstall = viewModel::downloadAndInstall,
            onGrantPermission = { context.startActivity(viewModel.installPermissionIntent()) },
        )
        CompanionsPanel()
    }
}

@Composable
private fun StreamingAvailabilityKeyCard(viewModel: SettingsViewModel) {
    val catalog by viewModel.catalogSettings.collectAsStateWithLifecycle()
    var text by rememberSaveable(catalog.streamingAvailabilityApiKey) { mutableStateOf(catalog.streamingAvailabilityApiKey) }
    SettingsCard("Disponibilitate extinsă (Streaming Availability API)") {
        SettingHint(
            when {
                catalog.streamingAvailabilityApiKey.isNotBlank() ->
                    "Cheie RapidAPI salvată: se folosește ca rezervă în Detalii (RO și US) și oferă link direct unde există."
                viewModel.streamingAvailabilityBuiltIn ->
                    "Cheie inclusă la build (STREAMING_AVAILABILITY_API_KEY): activă ca rezervă în Detalii."
                else ->
                    "Opțional: cheie gratuită RapidAPI pentru „Streaming Availability API” (Movie of the Night, ~1.000 cereri/lună). " +
                        "Se apelează doar când TMDb nu găsește titlul pe serviciile tale."
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextInput(
                value = text,
                onValueChange = { text = it },
                label = "Cheie RapidAPI",
                onDone = { viewModel.setStreamingAvailabilityApiKey(text) },
                modifier = Modifier.widthIn(max = 360.dp),
            )
            OutlinedButton(onClick = { viewModel.setStreamingAvailabilityApiKey(text) }) { Text("Salvează") }
        }
    }
}

@Composable
private fun CatalogCategory(viewModel: SettingsViewModel) {
    val catalog by viewModel.catalogSettings.collectAsStateWithLifecycle()
    val cacheMessage by viewModel.cacheMessage.collectAsStateWithLifecycle()
    SettingsCard("Catalog (TMDb)") {
        Text(
            if (viewModel.tmdbConfigured) "Cheie TMDb prezentă" else "Lipsește cheia TMDb (secretul TMDB_API_KEY)",
            color = if (viewModel.tmdbConfigured) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(4.dp))
        Dropdown(
            label = "Titluri și descrieri",
            value = catalog.language,
            options = ContentLanguage.entries,
            optionLabel = { it.label },
            onSelect = viewModel::setLanguage,
            optionDetail = {
                when (it) {
                    ContentLanguage.ROMANIAN -> "Traduse unde există; descrierile lipsă se iau în engleză"
                    ContentLanguage.ENGLISH -> "Titluri și descrieri în engleză"
                    ContentLanguage.ORIGINAL -> "Titlul original al producției, descrieri în engleză"
                }
            },
        )
        SettingHint(
            "Disponibilitatea pe servicii nu mai depinde de o piață aici: fiecare serviciu se caută în biblioteca lui " +
                "(RO sau US), din Aplicații și servicii.",
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = viewModel::clearCatalogCache) { Text("Golește cache-ul catalogului") }
        cacheMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.readable()) }
        Text(
            "Acest produs folosește API-ul TMDb, dar nu este aprobat sau certificat de TMDb. " +
                "Disponibilitatea pe servicii de streaming este furnizată de JustWatch.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InterfaceCategory(playback: PlaybackSettingsViewModel = hiltViewModel()) {
    val animation by ro.ak.vodunify.core.prefs.UiPrefs.rowAnimation.collectAsStateWithLifecycle()
    val watchNextEnabled by ro.ak.vodunify.core.prefs.UiPrefs.watchNextEnabled.collectAsStateWithLifecycle()
    val homeRows by ro.ak.vodunify.core.prefs.UiPrefs.homeRows.collectAsStateWithLifecycle()
    val installed by playback.installed.collectAsStateWithLifecycle()
    val registryVersion by playback.registryVersion.collectAsStateWithLifecycle()
    val installedServices = remember(installed, registryVersion) {
        ro.ak.vodunify.core.playback.StreamingService.owned(installed.keys)
    }
    var showHomeRowsDialog by remember { mutableStateOf(false) }

    SettingsCard("Interfață") {
        OnOffDropdown(
            label = "Animație la schimbarea rândului (TV)",
            value = animation,
            onSelect = ro.ak.vodunify.core.prefs.UiPrefs::setRowAnimation,
            on = "Pornită: rândul urcă animat",
            off = "Oprită: rândul apare pe loc",
        )
        SettingHint("Se aplică în Acasă, Calendar și Lista mea.")
        Spacer(Modifier.height(4.dp))
        OnOffDropdown(
            label = "Rândul „Următorul” pe Android TV",
            value = watchNextEnabled,
            onSelect = ro.ak.vodunify.core.prefs.UiPrefs::setWatchNextEnabled,
            on = "Pornit: apare pe ecranul principal TV",
            off = "Oprit",
        )
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = { showHomeRowsDialog = true }) {
            Text("Personalizează rândurile de pe Acasă")
        }
    }

    if (showHomeRowsDialog) {
        HomeRowsDialog(
            config = homeRows,
            installedServices = installedServices,
            onToggle = ro.ak.vodunify.core.prefs.UiPrefs::setHomeRowVisible,
            onMove = { groupId, delta ->
                ro.ak.vodunify.core.prefs.UiPrefs.moveHomeRow(groupId, delta, installedServices)
            },
            onReset = ro.ak.vodunify.core.prefs.UiPrefs::resetHomeRows,
            onDismiss = { showHomeRowsDialog = false },
        )
    }
}

@Composable
private fun UpdatePanel(
    state: UpdateState,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onGrantPermission: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state) {
            UpdateState.Idle -> Unit
            UpdateState.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(end = 12.dp))
                Text("Se verifică…")
            }
            UpdateState.UpToDate -> Text("Ai cea mai nouă versiune.")
            is UpdateState.Available -> {
                Text("Versiune nouă: ${state.update.versionName}", fontWeight = FontWeight.SemiBold)
                if (state.update.notes.isNotBlank()) {
                    Text(state.update.notes.take(600), style = MaterialTheme.typography.bodySmall, modifier = Modifier.readable())
                }
                Button(onClick = onInstall) { Text("Descarcă și instalează") }
            }
            is UpdateState.Downloading -> {
                Text("Se descarcă ${(state.progress * 100).toInt()}%")
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            }
            UpdateState.NeedsInstallPermission -> {
                Text("Permite instalarea din această aplicație, apoi revino aici.")
                Button(onClick = onGrantPermission) { Text("Deschide permisiunea") }
            }
            UpdateState.Installing -> Text("Se pornește instalarea… confirmă în fereastra sistemului.")
            is UpdateState.Error -> Text("Eroare: ${state.message}", color = MaterialTheme.colorScheme.error)
        }
        OutlinedButton(onClick = onCheck) { Text("Verifică actualizări") }
    }
}
