package ro.ak.vodunify.ui.navigation

import android.content.Intent
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.offset
import ro.ak.vodunify.R
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.playback.AppRegistry
import ro.ak.vodunify.core.playback.PlaybackSettings
import ro.ak.vodunify.core.playback.PosterActivity
import ro.ak.vodunify.core.playback.PosterBadgeSettings
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.PosterBadgeLookup
import ro.ak.vodunify.ui.components.LocalPosterActivity
import ro.ak.vodunify.ui.components.LocalPosterBadge
import ro.ak.vodunify.ui.components.LocalPosterEpisodeTotal
import ro.ak.vodunify.ui.components.LocalImdbRating
import ro.ak.vodunify.ui.components.LocalServiceLogos
import ro.ak.vodunify.ui.components.LocalTitleLogo
import ro.ak.vodunify.ui.components.ServiceLogoLookup
import ro.ak.vodunify.ui.components.TitleLookup
import ro.ak.vodunify.ui.components.KeyLookup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialogDefaults
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import ro.ak.vodunify.core.calendar.android.CalendarWork
import ro.ak.vodunify.core.calendar.android.TodayChannel
import ro.ak.vodunify.ui.calendar.CalendarScreen
import ro.ak.vodunify.ui.details.YoutubePlayerDialog
import ro.ak.vodunify.ui.discover.DiscoverNavigator
import ro.ak.vodunify.ui.watch.WatchChooserHost
import ro.ak.vodunify.ui.watch.WatchChooserViewModel
import ro.ak.vodunify.ui.components.BackdropState
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.ExpireFocusRestore
import ro.ak.vodunify.ui.components.FocusRestore
import ro.ak.vodunify.ui.components.IconButton
import ro.ak.vodunify.ui.components.LocalBackdrop
import ro.ak.vodunify.ui.components.LocalFocusRestore
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.TitleBackdrop
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.details.DetailsScreen
import ro.ak.vodunify.ui.diagnostics.DiagnosticsScreen
import ro.ak.vodunify.ui.home.HomeScreen
import ro.ak.vodunify.ui.library.LibraryScreen
import ro.ak.vodunify.ui.person.PersonScreen
import ro.ak.vodunify.ui.search.SearchScreen
import ro.ak.vodunify.ui.discover.DiscoverScreen
import ro.ak.vodunify.ui.settings.SettingsScreen
import ro.ak.vodunify.ui.studio.StudioScreen
import ro.ak.vodunify.ui.theme.FocusFill
import ro.ak.vodunify.ui.theme.GlassActive
import ro.ak.vodunify.ui.theme.GlassBar
import ro.ak.vodunify.ui.theme.GlassIdle
import ro.ak.vodunify.ui.theme.OnFocusFill
import ro.ak.vodunify.ui.theme.PillShape
import androidx.compose.ui.graphics.Brush
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.ui.components.TitleMenuHost
import ro.ak.vodunify.ui.components.TitleMenuViewModel

internal val LocalTabTopFocus = androidx.compose.runtime.staticCompositionLocalOf<() -> Unit> { {} }

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface NavigationEntryPoint {
    fun discoverNavigator(): DiscoverNavigator
}

@android.annotation.SuppressLint("RestrictedApi")
@Composable
fun AppNavigation(incomingIntent: Intent? = null) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination?.route
    val isTopLevel = current == null || current in TopDestinationByRoute

    val context = LocalContext.current
    val activity = context as? android.app.Activity
    val discoverNavigator = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, NavigationEntryPoint::class.java)
            .discoverNavigator()
    }
    val titleMenu: TitleMenuViewModel = hiltViewModel()
    val chooser: WatchChooserViewModel = hiltViewModel()
    val actions = remember(nav, titleMenu, discoverNavigator) {
        CatalogActions(
            titleMenu = titleMenu::open,
            titleMenuForRewatch = titleMenu::openRewatch,
            playTitle = { item -> titleMenu.playItem(item) },
            playEpisode = { item, season, episode, episodeTitle ->
                titleMenu.playItem(item, season, episode, episodeTitle)
            },
            openWatchChooser = { item -> titleMenu.chooseWhereFor(item) },
            openDiscoverGenre = { genre ->
                discoverNavigator.openGenre(genre)
                nav.navigateTop(TopDestination.DISCOVER)
            },
            openTitle = { kind, id -> nav.navigate(Routes.title(kind, id)) },
            openPerson = { id -> nav.navigate(Routes.person(id)) },
            openStudio = { kind, id -> nav.navigate(Routes.studio(kind, id)) },
            openSettings = { nav.navigateTop(TopDestination.SETTINGS) },
            openDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) },
        )
    }

    var splashVisible by rememberSaveable { mutableStateOf(true) }
    var homeReady by remember { mutableStateOf(false) }

    val watchRequest by titleMenu.watchRequest.collectAsStateWithLifecycle()
    val trailerKey by titleMenu.trailerKey.collectAsStateWithLifecycle()
    LaunchedEffect(watchRequest) {
        watchRequest?.let { target ->
            chooser.open(
                request = target.request,
                availability = target.availability,
                direct = target.direct,
                preferredAppPackage = target.preferredAppPackage,
            )
            titleMenu.consumeWatchRequest()
        }
    }

    // Notificarea / canalul „Azi apare” / Watch Next deschid direct pagina titlului sau Calendarul.
    val observedIntent = incomingIntent ?: activity?.intent
    LaunchedEffect(observedIntent) {
        val intent = observedIntent ?: return@LaunchedEffect
        val rawItem = intent.getStringExtra(TodayChannel.EXTRA_ITEM)
        val openCalendar = intent.getBooleanExtra(CalendarWork.EXTRA_OPEN_CALENDAR, false)
        if (rawItem != null || openCalendar) {
            intent.removeExtra(TodayChannel.EXTRA_ITEM)
            intent.removeExtra(CalendarWork.EXTRA_OPEN_CALENDAR)
            splashVisible = false
            val target = TodayChannel.parseItemTarget(rawItem)
            if (target != null) {
                val entry = nav.currentBackStackEntry
                val useSingleTop = shouldUseSingleTopForTitleIntent(
                    currentRoute = entry?.destination?.route,
                    currentKindPath = entry?.arguments?.getString("kind"),
                    currentId = entry?.arguments?.getLong("id"),
                    targetKind = target.first,
                    targetId = target.second,
                )
                nav.navigate(Routes.title(target.first, target.second)) {
                    launchSingleTop = useSingleTop
                }
            } else if (openCalendar) {
                nav.navigateTop(TopDestination.CALENDAR)
            }
        }
    }

    LaunchedEffect(splashVisible) {
        if (!splashVisible) return@LaunchedEffect
        delay(MIN_SPLASH_MS)
        if (!homeReady) {
            withTimeoutOrNull(MAX_SPLASH_MS - MIN_SPLASH_MS) {
                snapshotFlow { homeReady }.first { it }
            }
        }
        splashVisible = false
    }

    val backdrop = remember { BackdropState() }
    val restore = remember { FocusRestore() }
    val topFocus = remember { TopDestination.entries.associateWith { FocusRequester() } }
    val currentRoute by rememberUpdatedState(current)
    val focusActiveTab: () -> Unit = remember(topFocus) {
        {
            val active = currentRoute?.let { TopDestinationByRoute[it] }
            runCatching { topFocus[active]?.requestFocus() }
        }
    }
    var exitPrompt by remember { mutableStateOf(false) }
    val onHome = current == TopDestination.HOME.route
    val onCalendar = current == TopDestination.CALENDAR.route
    val onDetails = current == Routes.TITLE
    val isMainTab = current == null || current in MAIN_TAB_ROUTES
    val calendarBackdropState = remember { mutableStateOf<String?>(null) }
    val showCalendarBackdrop: (String?) -> Unit = remember { { calendarBackdropState.value = it } }
    val detailsBackdropState = remember { mutableStateOf<String?>(null) }
    val showDetailsBackdrop: (String?) -> Unit = remember { { detailsBackdropState.value = it } }
    SideEffect { restore.show(backStack?.id) }
    ExpireFocusRestore(restore)

    // Pe cele 5 ecrane principale, Back de la începutul primului rând / zonei de sus cere confirmarea ieșirii.
    BackHandler(enabled = isMainTab && !exitPrompt) { exitPrompt = true }
    if (exitPrompt) {
        val stayFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { stayFocus.requestFocus() } }
        Dialog(onDismissRequest = { exitPrompt = false }) {
            Surface(
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
                modifier = Modifier.widthIn(min = 280.dp, max = 420.dp),
            ) {
                Column(
                    Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Ieși din AK VOD Unify?",
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = { exitPrompt = false },
                            modifier = Modifier.focusRequester(stayFocus),
                        ) { Text("Rămâi") }
                        Button(onClick = { exitPrompt = false; activity?.finish() }) { Text("Ieși") }
                    }
                }
            }
        }
    }

    TitleMenuHost(titleMenu, onOpen = { kind, id -> nav.navigate(Routes.title(kind, id)) })
    WatchChooserHost(chooser)
    trailerKey?.let { key ->
        YoutubePlayerDialog(videoKey = key, onDismiss = titleMenu::consumeTrailerKey)
    }

    val badgesModel: PosterBadgesViewModel = hiltViewModel()
    val playbackState = badgesModel.playbackSettings.collectAsStateWithLifecycle(initialValue = PlaybackSettings())
    val badgeSettingsState = UiPrefs.posterBadges.collectAsStateWithLifecycle()
    val posterActivityState = remember { mutableStateOf<Map<String, PosterActivity>>(emptyMap()) }
    LaunchedEffect(badgesModel) {
        badgesModel.activity.collect { posterActivityState.value = it }
    }
    val registryVersionState = AppRegistry.version.collectAsStateWithLifecycle()
    val profileVersionState = badgesModel.profileVersion.collectAsStateWithLifecycle()
    val imdbRating = remember(badgesModel) {
        TitleLookup(peek = badgesModel::peekImdbRating, load = { kind, id -> badgesModel.imdbRating(kind, id) })
    }
    val episodeTotal = remember(badgesModel) {
        TitleLookup(peek = { _, id -> badgesModel.peekEpisodeTotal(id) }, load = { _, id -> badgesModel.episodeTotal(id) })
    }
    val serviceLogos = remember(badgesModel) {
        ServiceLogoLookup(
            byPackage = KeyLookup(peek = badgesModel::peekServiceLogoForPackage, load = { badgesModel.serviceLogoForPackage(it) }),
            byService = KeyLookup(peek = badgesModel::peekServiceLogo, load = { badgesModel.serviceLogo(it) }),
        )
    }
    val titleLogo = remember(badgesModel) {
        TitleLookup(peek = badgesModel::peekTitleLogo, load = { kind, id -> badgesModel.titleLogo(kind, id) })
    }

    CompositionLocalProvider(
        LocalPosterActivity provides posterActivityState,
        LocalPosterEpisodeTotal provides episodeTotal,
        LocalImdbRating provides imdbRating,
        LocalServiceLogos provides serviceLogos,
        LocalTitleLogo provides titleLogo,
        LocalCatalogActions provides actions,
        LocalBackdrop provides backdrop,
        LocalFocusRestore provides restore,
        LocalTabTopFocus provides focusActiveTab,
    ) {
        ProvidePosterBadge(
            badgesModel = badgesModel,
            playbackState = playbackState,
            badgeSettingsState = badgeSettingsState,
            registryVersionState = registryVersionState,
            profileVersionState = profileVersionState,
        ) {
            Box(Modifier.fillMaxSize()) {
            // Fundalul panoramic al titlului focalizat e citit separat, fără a recompune bara de sus / NavHost.
            ScreenBackdrop(onHome, onCalendar, onDetails, backdrop, calendarBackdropState, detailsBackdropState, Modifier.matchParentSize())
            Column(Modifier.fillMaxSize()) {
                val onTopBarBack: () -> Unit = remember(nav) { { nav.popBackStack() } }
                val onTopBarSelect: (TopDestination) -> Unit = remember(nav) { { nav.navigateTop(it) } }
                TopBar(
                    current = current,
                    tabs = topFocus,
                    showBack = !isTopLevel,
                    onBack = onTopBarBack,
                    onSelect = onTopBarSelect,
                )
                val isTv = layoutSpec().isTv
                NavHost(
                    nav,
                    startDestination = TopDestination.HOME.route,
                    modifier = Modifier.fillMaxSize(),
                    enterTransition = { if (isTv) EnterTransition.None else fadeIn(tween(140)) },
                    exitTransition = { if (isTv) ExitTransition.None else fadeOut(tween(140)) },
                    popEnterTransition = { if (isTv) EnterTransition.None else fadeIn(tween(140)) },
                    popExitTransition = { if (isTv) ExitTransition.None else fadeOut(tween(140)) },
                ) {
                    composable(TopDestination.HOME.route) {
                        HomeScreen(
                            splashVisible = splashVisible,
                            onStartupReady = { homeReady = true },
                        )
                    }
                    composable(TopDestination.SEARCH.route) { SearchScreen() }
                    composable(TopDestination.DISCOVER.route) { DiscoverScreen() }
                    composable(TopDestination.CALENDAR.route) { CalendarScreen(onBackdropChange = showCalendarBackdrop) }
                    composable(TopDestination.LIBRARY.route) { LibraryScreen() }
                    composable(TopDestination.SETTINGS.route) { SettingsScreen() }
                    composable(Routes.DIAGNOSTICS) { DiagnosticsScreen() }
                    composable(
                        Routes.TITLE,
                        arguments = listOf(
                            navArgument("kind") { type = NavType.StringType },
                            navArgument("id") { type = NavType.LongType },
                        ),
                    ) { DetailsScreen(onBackdropChange = showDetailsBackdrop) }
                    composable(
                        Routes.PERSON,
                        arguments = listOf(navArgument("id") { type = NavType.LongType }),
                    ) { PersonScreen() }
                    composable(
                        Routes.STUDIO,
                        arguments = listOf(
                            navArgument("kind") { type = NavType.StringType },
                            navArgument("id") { type = NavType.LongType },
                        ),
                    ) { StudioScreen() }
                }
            }
            StartupSplashOverlay(visible = splashVisible)
        }
        }
    }
}

@Composable
private fun ProvidePosterBadge(
    badgesModel: PosterBadgesViewModel,
    playbackState: State<PlaybackSettings>,
    badgeSettingsState: State<PosterBadgeSettings>,
    registryVersionState: State<Int>,
    profileVersionState: State<Int>,
    content: @Composable () -> Unit,
) {
    val playback = playbackState.value
    val badgeSettings = badgeSettingsState.value
    val registryVersion = registryVersionState.value
    val profileVersion = profileVersionState.value
    val posterBadge = remember(badgesModel, playback, badgeSettings, registryVersion, profileVersion) {
        PosterBadgeLookup(
            peek = { badgesModel.peekBadges(it, playback, badgeSettings) },
            load = { badgesModel.badges(it, playback, badgeSettings) },
        )
    }
    CompositionLocalProvider(LocalPosterBadge provides posterBadge, content = content)
}

/**
 * Meniul de sus: marca AK VOD în stânga, apoi o singură capsulă din „sticlă”, simetrică: Caută, filele, Setări. Fila curentă = sticlă mai deschisă, fila cu focus = alb plin cu text închis
 * (aceeași identitate ca toate butoanele). Sus din conținut intră direct în fila curentă.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TopBar(
    current: String?,
    tabs: Map<TopDestination, FocusRequester>,
    showBack: Boolean,
    onBack: () -> Unit,
    onSelect: (TopDestination) -> Unit,
) {
    val spec = layoutSpec()
    val active = current?.let { TopDestinationByRoute[it] }
    val scroll = rememberScrollState()
    val pad = if (spec.isCompact) 3.dp else 4.dp
    Row(
        Modifier
            .fillMaxWidth()
            .background(TopBarScrim)
            .padding(horizontal = if (spec.isCompact) 8.dp else 24.dp, vertical = if (spec.isTv) 10.dp else 6.dp)
            .focusProperties { enter = { tabs[active ?: TopDestination.HOME] ?: FocusRequester.Default } }
            .focusGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showBack) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Înapoi")
            }
            Spacer(Modifier.width(8.dp))
        }
        if (!spec.isCompact || !showBack) {
            Brand(compact = spec.isCompact)
            Spacer(Modifier.width(if (spec.isCompact) 8.dp else 24.dp))
        }
        // O singură capsulă, simetrică: Caută la stânga, filele, Setări la dreapta.
        Box(Modifier.weight(1f), contentAlignment = if (spec.isCompact) Alignment.CenterStart else Alignment.Center) {
            Row(
                Modifier
                    .horizontalScroll(scroll)
                    .background(GlassBar, PillShape)
                    .padding(pad),
                horizontalArrangement = Arrangement.spacedBy(if (spec.isCompact) 2.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NavTab(
                    dest = TopDestination.SEARCH,
                    active = active == TopDestination.SEARCH,
                    iconOnly = true,
                    modifier = Modifier.focusRequester(tabs.getValue(TopDestination.SEARCH)),
                    onClick = { onSelect(TopDestination.SEARCH) },
                )
                TopTextDestinations.forEach { dest ->
                    NavTab(
                        dest = dest,
                        active = dest == active,
                        iconOnly = spec.isCompact && dest != active,
                        modifier = Modifier.focusRequester(tabs.getValue(dest)),
                        onClick = { onSelect(dest) },
                    )
                }
                NavTab(
                    dest = TopDestination.SETTINGS,
                    active = active == TopDestination.SETTINGS,
                    iconOnly = true,
                    modifier = Modifier.focusRequester(tabs.getValue(TopDestination.SETTINGS)),
                    onClick = { onSelect(TopDestination.SETTINGS) },
                )
            }
        }
        if (!spec.isCompact) {
            // Echilibrează marca din stânga, ca bara să rămână centrată pe ecran.
            Spacer(Modifier.width(if (showBack) 24.dp else 72.dp))
        }
    }
}

/** Sigla AK VOD Unify: triunghiul roșu cu „UNIFY” scris de jos în sus (fără text alături). */
@Composable
private fun Brand(compact: Boolean) {
    Image(
        painterResource(R.drawable.ic_brand_mark),
        contentDescription = null,
        modifier = Modifier.size(if (compact) 36.dp else 48.dp),
    )
}

/**
 * O filă din meniu. În repaus: doar text alb îngroșat (iconițele: cerc de sticlă); fila curentă: capsulă de
 * sticlă mai deschisă; cu focus: capsulă albă plină, text bleumarin. Fără linie sub fila curentă.
 */
@Composable
private fun NavTab(
    dest: TopDestination,
    active: Boolean,
    iconOnly: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val spec = layoutSpec()
    Surface(
        onClick = onClick,
        modifier = modifier.semantics {
            selected = active
            role = Role.Tab
        },
        shape = PillShape,
        color = when {
            focused -> FocusFill
            active -> GlassActive
            iconOnly -> GlassIdle
            else -> Color.Transparent
        },
        contentColor = if (focused) OnFocusFill else Color.White,
        interactionSource = interaction,
    ) {
        if (iconOnly) {
            Box(Modifier.size(if (spec.isTv) 36.dp else 34.dp), contentAlignment = Alignment.Center) {
                Icon(dest.icon, contentDescription = dest.label, modifier = Modifier.size(if (spec.isTv) 20.dp else 18.dp))
            }
        } else {
            Box(
                Modifier.height(if (spec.isTv) 36.dp else 34.dp).padding(horizontal = if (spec.isTv) 18.dp else 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    dest.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (focused) FontWeight.Medium else FontWeight.Bold,
                )
            }
        }
    }
}

/** Izolează citirea fundalului focalizat ca schimbarea posterelelor pe TV să nu recompună tot ecranul. */
@Composable
private fun ScreenBackdrop(
    onHome: Boolean,
    onCalendar: Boolean,
    onDetails: Boolean,
    backdrop: BackdropState,
    calendarBackdrop: State<String?>,
    detailsBackdrop: State<String?>,
    modifier: Modifier = Modifier,
) {
    if (onHome) TitleBackdrop(backdrop.url, modifier)
    if (onCalendar) calendarBackdrop.value?.let { TitleBackdrop(it, modifier) }
    if (onDetails) detailsBackdrop.value?.let { TitleBackdrop(it, modifier, opacity = 0.9f, settleMillis = 0) }
}

/** Navigation păstrează intrările reale ale fiecărei file, cu ViewModel și starea Compose. */
@android.annotation.SuppressLint("RestrictedApi")
private fun NavHostController.navigateTop(dest: TopDestination) {
    val tab = currentBackStack.value.lastOrNull { entry ->
        entry.destination.route in TopDestinationByRoute
    }
    if (tab?.destination?.route == dest.route) {
        popBackStack(dest.route, inclusive = false)
        return
    }
    navigate(dest.route) {
        popUpTo(graph.id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

private val TopTextDestinations = TopDestination.entries.filter { !it.iconTab }
private val TopDestinationByRoute = TopDestination.entries.associateBy { it.route }

private val MAIN_TAB_ROUTES = setOf(
    TopDestination.HOME.route,
    TopDestination.DISCOVER.route,
    TopDestination.SEARCH.route,
    TopDestination.LIBRARY.route,
    TopDestination.CALENDAR.route,
)

private val TopBarScrim = Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent))

internal const val MIN_SPLASH_MS = 1_500L
internal const val MAX_SPLASH_MS = 15_000L

internal fun shouldUseSingleTopForTitleIntent(
    currentRoute: String?,
    currentKindPath: String?,
    currentId: Long?,
    targetKind: TitleKind,
    targetId: Long,
): Boolean =
    currentRoute == Routes.TITLE &&
        currentKindPath == targetKind.path &&
        currentId == targetId
