package ro.ak.vodunify.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ro.ak.vodunify.core.backup.DriveClient
import ro.ak.vodunify.core.backup.GoogleAuth
import ro.ak.vodunify.core.calendar.android.CalendarPreferences
import ro.ak.vodunify.core.calendar.android.CalendarRepository
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.VoyoCatalogSource
import ro.ak.vodunify.core.connector.ConnectorRegistry
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheEntity
import ro.ak.vodunify.core.db.TrackedRef
import ro.ak.vodunify.core.db.VodDatabase
import ro.ak.vodunify.core.db.WatchedTitleEntity
import ro.ak.vodunify.core.db.WatchlistEntity
import ro.ak.vodunify.core.imports.ImportSources
import ro.ak.vodunify.core.playback.AppRegistry
import ro.ak.vodunify.core.playback.NoResumeLookup
import ro.ak.vodunify.core.playback.PlaybackPreferences
import ro.ak.vodunify.core.playback.TargetResolver
import ro.ak.vodunify.core.prefs.CatalogPreferences
import ro.ak.vodunify.core.prefs.LibraryLayout
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.publish.LOCAL_SOURCE
import ro.ak.vodunify.core.publish.PublishPreferences
import ro.ak.vodunify.core.publish.PublishRepository
import ro.ak.vodunify.core.scrobble.LaunchHints
import ro.ak.vodunify.core.sync.DriveSyncRepository
import ro.ak.vodunify.core.sync.SyncTombstoneStore
import ro.ak.vodunify.core.sync.SyncedServiceProfileStore
import ro.ak.vodunify.core.tmdb.TmdbClient
import ro.ak.vodunify.core.tracking.HiddenTitles
import ro.ak.vodunify.core.tracking.SeriesMarker
import ro.ak.vodunify.core.tracking.TrackingRepository
import ro.ak.vodunify.ui.calendar.CalendarScreen
import ro.ak.vodunify.ui.calendar.CalendarViewModel
import ro.ak.vodunify.ui.components.BackdropState
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FocusRestore
import ro.ak.vodunify.ui.components.LocalBackdrop
import ro.ak.vodunify.ui.components.LocalFocusRestore
import ro.ak.vodunify.ui.components.LocalLayoutSpec
import ro.ak.vodunify.ui.components.LocalTitleLogo
import ro.ak.vodunify.ui.components.PersonRow
import ro.ak.vodunify.ui.components.PosterCard
import ro.ak.vodunify.ui.components.TitleLogo
import ro.ak.vodunify.ui.components.TitleLookup
import ro.ak.vodunify.ui.components.layoutSpecFor
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.details.DetailsScreen
import ro.ak.vodunify.ui.details.DetailsViewModel
import ro.ak.vodunify.ui.library.LibraryScreen
import ro.ak.vodunify.ui.library.LibrarySnapshotStore
import ro.ak.vodunify.ui.library.LibraryViewModel
import ro.ak.vodunify.ui.navigation.CatalogActions
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import ro.ak.vodunify.ui.theme.VodUnifyTheme
import ro.ak.vodunify.ui.watch.WatchChooserViewModel
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class TvFocusNavigationTest {

    @get:Rule
    val rule = createComposeRule()

    private val tvSpec = layoutSpecFor(isTv = true, widthDp = 960)

    private class FakeTmdbCacheDao(
        private val responses: Map<String, String> = emptyMap(),
    ) : TmdbCacheDao {
        private val map = ConcurrentHashMap<String, TmdbCacheEntity>()
        override suspend fun get(key: String): TmdbCacheEntity? {
            map[key]?.let { return it }
            val matched = responses.entries.firstOrNull { (prefix, _) -> key.startsWith(prefix) }?.value
            return matched?.let {
                TmdbCacheEntity(key, it, System.currentTimeMillis()).also { entity -> map[key] = entity }
            }
        }
        override suspend fun put(entry: TmdbCacheEntity) { map[entry.key] = entry }
        override suspend fun window(first: String, last: String): List<TmdbCacheEntity> = emptyList()
        override suspend fun putAll(entries: List<TmdbCacheEntity>) { entries.forEach { map[it.key] = it } }
        override suspend fun prune(olderThan: Long) = Unit
        override suspend fun clear() = map.clear()
    }

    private data class TestDeps(
        val context: Context,
        val db: VodDatabase,
        val tmdb: TmdbClient,
        val catalog: CatalogRepository,
        val catalogPrefs: CatalogPreferences,
        val playbackPrefs: PlaybackPreferences,
        val tracking: TrackingRepository,
        val resolver: TargetResolver,
        val calendarPrefs: CalendarPreferences,
        val calendarRepo: CalendarRepository,
        val seriesMarker: SeriesMarker,
        val googleAuth: GoogleAuth,
        val driveSync: DriveSyncRepository,
        val chooser: WatchChooserViewModel,
    ) {
        fun close() {
            // In-memory VodDatabase is kept open until process exit so TrackingRepository's
            // internal background CoroutineScope cannot hit an already-closed SQLiteDatabase.
        }
    }

    private fun createDeps(tmdbResponses: Map<String, String> = emptyMap()): TestDeps {
        val context = ApplicationProvider.getApplicationContext<Context>()
        AppRegistry.init(context)
        UiPrefs.init(context)
        val okHttp = OkHttpClient()
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        val db = Room.inMemoryDatabaseBuilder(context, VodDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val cacheDao = FakeTmdbCacheDao(tmdbResponses)
        val tmdb = TmdbClient(okHttp, json, cacheDao).apply {
            if (tmdbResponses.isNotEmpty()) overrideForTest("https://api.themoviedb.org/3/", "test_key")
        }
        val voyo = VoyoCatalogSource(okHttp, cacheDao, json)
        val catalog = CatalogRepository(tmdb, db.mediaDao(), db.availabilityDao(), voyo)
        val registry = ConnectorRegistry(emptySet())
        val hidden = HiddenTitles(context)
        val tombstones = SyncTombstoneStore(context)
        val tracking = TrackingRepository(registry, db.trackingDao(), hidden, db, tombstones)
        val catalogPrefs = CatalogPreferences(context)
        val playbackPrefs = PlaybackPreferences(context)
        val profileStore = SyncedServiceProfileStore(context)
        val resolver = TargetResolver(context, profileStore)
        val calendarPrefs = CalendarPreferences(context, playbackPrefs, tombstones)
        val calendarRepo = CalendarRepository(tmdb, calendarPrefs, catalogPrefs, tracking, playbackPrefs, resolver, cacheDao, okHttp)
        val seriesMarker = SeriesMarker(catalog, tracking, catalogPrefs)
        val googleAuth = GoogleAuth(context, okHttp, json)
        val driveClient = DriveClient(okHttp, json, googleAuth)
        val driveSync = DriveSyncRepository(
            context, googleAuth, driveClient, db, db.trackingDao(),
            hidden, tombstones, calendarPrefs, playbackPrefs, resolver, profileStore,
        )
        val launchHints = LaunchHints(context, json)
        val publishPrefs = PublishPreferences(context)
        val publishRepo = PublishRepository(registry, tracking, db.trackingDao(), db.publishDao(), publishPrefs)
        val chooser = WatchChooserViewModel(resolver, launchHints, playbackPrefs, NoResumeLookup(), publishRepo)
        return TestDeps(
            context, db, tmdb, catalog, catalogPrefs, playbackPrefs, tracking,
            resolver, calendarPrefs, calendarRepo, seriesMarker, googleAuth, driveSync, chooser,
        )
    }

    @Composable
    private fun TvTestScaffold(
        titleLogoLookup: TitleLookup<String>? = null,
        content: @Composable () -> Unit,
    ) {
        VodUnifyTheme(isTv = true) {
            CompositionLocalProvider(
                LocalLayoutSpec provides tvSpec,
                LocalCatalogActions provides CatalogActions(),
                LocalFocusRestore provides FocusRestore(),
                LocalBackdrop provides BackdropState(),
                LocalTitleLogo provides titleLogoLookup,
            ) {
                Box(Modifier.fillMaxSize()) {
                    content()
                }
            }
        }
    }

    private fun assertDpEquals(expected: Dp, actual: Dp, tolerance: Dp = 1.5.dp, label: String = "") {
        assertTrue(
            "$label expected ~$expected but was $actual",
            abs(expected.value - actual.value) <= tolerance.value,
        )
    }

    // ---------- R1 & R5: StudioRow 168×112 dp, fallback întunecat fără duplicat dedesubt, navigare fără mărire ----------

    @Test
    fun r1_and_r5_studioRowUsesExactInverseDimensionsAndNavigatesWithoutExpanding() {
        val movieJson = """
            {
              "id": 603,
              "title": "Film Test",
              "original_title": "Film Test",
              "overview": "Descriere test.",
              "release_date": "2024-01-01",
              "runtime": 110,
              "vote_average": 8.2,
              "vote_count": 200,
              "genres": [{"id": 28, "name": "Acțiune"}],
              "production_companies": [
                {"id": 1, "name": "Studio Fara Logo", "logo_path": null},
                {"id": 2, "name": "A24", "logo_path": "/a24.png"}
              ],
              "networks": [],
              "credits": {"cast": [], "crew": []},
              "recommendations": {"page": 1, "total_pages": 1, "results": []},
              "videos": {"results": []},
              "images": {"logos": []}
            }
        """.trimIndent()
        val deps = createDeps(tmdbResponses = mapOf("movie/603?" to movieJson))
        try {
            val detailsVm = DetailsViewModel(
                savedState = SavedStateHandle(mapOf("kind" to "movie", "id" to 603L)),
                catalog = deps.catalog,
                tracking = deps.tracking,
                prefs = deps.catalogPrefs,
                playbackPrefs = deps.playbackPrefs,
                resolver = deps.resolver,
                calendar = deps.calendarRepo,
                seriesMarker = deps.seriesMarker,
            )

            rule.setContent {
                TvTestScaffold {
                    DetailsScreen(viewModel = detailsVm, chooser = deps.chooser)
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Film Test").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }
            // „Studiouri și rețele” e elementul 1 din LazyColumn (sub secțiunea top cu minHeight = viewport)
            rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .performScrollToIndex(1)
            rule.waitForIdle()
            rule.onNodeWithText("Studiouri și rețele").assertIsDisplayed()

            // Fără text duplicat dedesubt (StudioCard folosește clearAndSetSemantics pe conținut)
            rule.onAllNodesWithText("Studio Fara Logo").assertCountEquals(0)

            val studio1Card = rule.onNodeWithContentDescription("Studio Fara Logo")
            val studio1Bounds = studio1Card.getBoundsInRoot()
            assertDpEquals(tvSpec.posterHeight, studio1Bounds.right - studio1Bounds.left, label = "Studio1 width")
            assertDpEquals(tvSpec.posterWidth, studio1Bounds.bottom - studio1Bounds.top, label = "Studio1 height")

            // Focalizează primul studio și navighează cu D-pad Dreapta: dimensiunile rămân exact 168 × 112 dp
            studio1Card.performSemanticsAction(SemanticsActions.RequestFocus)
            rule.waitForIdle()
            studio1Card.performKeyInput {
                keyDown(Key.DirectionRight)
                keyUp(Key.DirectionRight)
            }

            rule.waitUntil(3_000) {
                runCatching {
                    val b = rule.onNodeWithContentDescription("A24").getBoundsInRoot()
                    abs(b.left.value - tvSpec.screenPadding.value) <= 2f
                }.getOrDefault(false)
            }
            val studio2Bounds = rule.onNodeWithContentDescription("A24").getBoundsInRoot()
            assertDpEquals(tvSpec.screenPadding, studio2Bounds.left, label = "A24 glides to leadPad")
            assertDpEquals(168.dp, studio2Bounds.right - studio2Bounds.left, label = "A24 width stays 168dp")
            assertDpEquals(112.dp, studio2Bounds.bottom - studio2Bounds.top, label = "A24 height stays 112dp")
        } finally {
            deps.close()
        }
    }

    // ---------- R2: Capsule de filtre compacte în Calendar aliniate cu Discover (~28–30 dp) ----------

    @Test
    fun r2_calendarHeaderCapsulesMatchDiscoverCompactHeight() {
        val deps = createDeps()
        try {
            val calendarVm = CalendarViewModel(
                savedState = SavedStateHandle(),
                context = deps.context,
                calendar = deps.calendarRepo,
                catalog = deps.catalog,
                catalogPrefs = deps.catalogPrefs,
                tracking = deps.tracking,
                resolver = deps.resolver,
                playback = deps.playbackPrefs,
            )

            rule.setContent {
                TvTestScaffold {
                    Column(Modifier.fillMaxSize()) {
                        // Control de referință exact ca în Discover (Dropdown compact = true)
                        Row(Modifier.fillMaxWidth()) {
                            Dropdown(
                                label = null,
                                value = "DiscoverRef",
                                options = listOf("DiscoverRef"),
                                optionLabel = { it },
                                onSelect = {},
                                compact = true,
                            )
                        }
                        CalendarScreen(
                            onBackdropChange = {},
                            viewModel = calendarVm,
                            chooser = deps.chooser,
                        )
                    }
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Filtre").fetchSemanticsNode()
                    rule.onNodeWithText("Reîncarcă").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }
            rule.waitForIdle()

            val discoverBounds = rule.onNodeWithText("DiscoverRef").getBoundsInRoot()
            val discoverHeight = discoverBounds.bottom - discoverBounds.top
            assertTrue("Discover compact dropdown ($discoverHeight) trebuie să fie ~28-30dp, nu 40dp", discoverHeight in 24.dp..33.dp)

            listOf("Filtre", "Reîncarcă", "Azi", "Seriale").forEach { label ->
                if (label == "Azi") {
                    // „Azi” apare și în Dropdown Perioada și în butonul „Azi” — verificăm selectorul și butonul
                    val nodes = rule.onAllNodesWithText("Azi").fetchSemanticsNodes()
                    assertTrue("Trebuie să existe selectorul și butonul Azi", nodes.size >= 2)
                    nodes.forEach { n ->
                        val h = with(rule.density) { n.boundsInRoot.height.toDp() }
                        assertTrue("Controlul '$label' ($h) e prea înalt (nu compact)", h <= 34.dp)
                    }
                    return@forEach
                }
                val b = rule.onNodeWithText(label).getBoundsInRoot()
                val h = b.bottom - b.top
                assertDpEquals(discoverHeight, h, tolerance = 2.5.dp, label = "Calendar '$label' height vs Discover")
            }

            val prevH = rule.onNodeWithContentDescription("Perioada anterioară").getBoundsInRoot().let { it.bottom - it.top }
            val nextH = rule.onNodeWithContentDescription("Perioada următoare").getBoundsInRoot().let { it.bottom - it.top }
            assertDpEquals(discoverHeight, prevH, tolerance = 2.5.dp, label = "Calendar prev IconButton")
            assertDpEquals(discoverHeight, nextH, tolerance = 2.5.dp, label = "Calendar next IconButton")
        } finally {
            deps.close()
        }
    }

    // ---------- R3: LibraryTvHeader afișează mereu „Sincronizează” și acțiunile compacte unitare ----------

    @Test
    fun r3_libraryTvHeaderDisplaysSyncAndCompactActionPillsUniformly() {
        val deps = createDeps()
        try {
            UiPrefs.setLibraryLayout(LibraryLayout.GRID)
            runBlocking {
                deps.db.trackingDao().upsertWatchlist(
                    listOf(
                        WatchlistEntity(
                            id = "$LOCAL_SOURCE|movie:tmdb:603",
                            source = LOCAL_SOURCE,
                            ref = TrackedRef("movie:tmdb:603", "MOVIE", "The Matrix", 1999, null, null, null, 603L, null, null, null),
                            listedAt = 2_000L,
                        ),
                        WatchlistEntity(
                            id = "${ImportSources.NETFLIX}|movie:tmdb:438631",
                            source = ImportSources.NETFLIX,
                            ref = TrackedRef("movie:tmdb:438631", "MOVIE", "Dune", 2021, null, null, null, 438631L, null, null, null),
                            listedAt = 3_000L,
                        ),
                    ),
                )
            }
            val libraryVm = LibraryViewModel(
                tracking = deps.tracking,
                catalog = deps.catalog,
                prefs = deps.catalogPrefs,
                snapshots = LibrarySnapshotStore(deps.context),
                driveSync = deps.driveSync,
                googleAuth = deps.googleAuth,
            )

            rule.setContent {
                TvTestScaffold {
                    LibraryScreen(viewModel = libraryVm)
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Sincronizează").assertIsDisplayed()
                    rule.onNodeWithText("Aspect: Grilă").assertIsDisplayed()
                    rule.onNodeWithText("Ordine: Recent").assertIsDisplayed()
                    rule.onNodeWithText("Tip: Toate").assertIsDisplayed()
                    rule.onNodeWithText("Arată: Toate").assertIsDisplayed()
                    rule.onNodeWithText("Sursa: Toate (2)").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }

            val heights = listOf(
                "Sincronizează",
                "Aspect: Grilă",
                "Ordine: Recent",
                "Tip: Toate",
                "Arată: Toate",
                "Sursa: Toate (2)",
            ).map { label ->
                val b = rule.onNodeWithText(label).getBoundsInRoot()
                label to (b.bottom - b.top)
            }

            val referenceH = heights.first().second
            assertTrue("Butonul compact 'Sincronizează' ($referenceH) trebuie să fie ~28-30dp", referenceH in 24.dp..33.dp)
            heights.forEach { (label, h) ->
                assertDpEquals(referenceH, h, tolerance = 2.dp, label = "LibraryTvHeader '$label' height")
            }
        } finally {
            deps.close()
        }
    }

    @Test
    fun r3_libraryTvGridReachesWatchedViaDpadDownWhenInProgressAndWatchlistEmpty() {
        val deps = createDeps()
        try {
            UiPrefs.setLibraryLayout(LibraryLayout.GRID)
            runBlocking {
                deps.db.trackingDao().upsertWatched(
                    listOf(
                        WatchedTitleEntity(
                            id = "$LOCAL_SOURCE|movie:tmdb:603",
                            source = LOCAL_SOURCE,
                            ref = TrackedRef("movie:tmdb:603", "MOVIE", "Matrix Văzut", 1999, null, null, null, 603L, null, null, null),
                            lastWatchedAt = 5_000L,
                        ),
                        WatchedTitleEntity(
                            id = "$LOCAL_SOURCE|movie:tmdb:438631",
                            source = LOCAL_SOURCE,
                            ref = TrackedRef("movie:tmdb:438631", "MOVIE", "Dune Văzut", 2021, null, null, null, 438631L, null, null, null),
                            lastWatchedAt = 4_000L,
                        ),
                    ),
                )
            }
            val libraryVm = LibraryViewModel(
                tracking = deps.tracking,
                catalog = deps.catalog,
                prefs = deps.catalogPrefs,
                snapshots = LibrarySnapshotStore(deps.context),
                driveSync = deps.driveSync,
                googleAuth = deps.googleAuth,
            )

            rule.setContent {
                TvTestScaffold {
                    LibraryScreen(viewModel = libraryVm)
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Văzute").assertIsDisplayed()
                    rule.onNodeWithContentDescription("Matrix Văzut, 1999").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }
            rule.waitForIdle()

            // Pornește din antet („Sincronizează”) și apasă D-pad Jos: trebuie să sară peste secțiunile goale
            // („Vreau să văd Filme/Seriale”) și să ajungă direct pe primul card din „Văzute”.
            val syncBtn = rule.onNodeWithText("Sincronizează")
            syncBtn.performSemanticsAction(SemanticsActions.RequestFocus)
            rule.waitForIdle()
            syncBtn.performKeyInput {
                keyDown(Key.DirectionDown)
                keyUp(Key.DirectionDown)
            }

            val watchedCard = rule.onNodeWithContentDescription("Matrix Văzut, 1999")
            rule.waitUntil(3_000) {
                runCatching {
                    val b = watchedCard.getBoundsInRoot()
                    abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
                }.getOrDefault(false)
            }
            watchedCard.assertIsFocused()
            val watchedBounds = watchedCard.getBoundsInRoot()
            assertDpEquals(40.dp, watchedBounds.left, label = "Watched card at leadPad")
            assertDpEquals(298.dp, watchedBounds.right - watchedBounds.left, label = "Watched card expanded width")
            assertDpEquals(168.dp, watchedBounds.bottom - watchedBounds.top, label = "Watched card height")
        } finally {
            deps.close()
        }
    }

    // ---------- R4: PosterCard + FixedFocusRow glisează la x=40dp, se extinde la 298×168 dp, siglă condiționată ----------

    @Test
    fun r4_posterRowGlidesAndExpandsToLandscapeAndRespectsShowTitleLogoOnFocus() {
        val items = listOf(
            CatalogItem(1L, TitleKind.MOVIE, "Film Unu", 2023, "", "https://example.invalid/p1.jpg", "https://example.invalid/w1280/b1.jpg", 8.1),
            CatalogItem(2L, TitleKind.MOVIE, "Film Doi", 2024, "", "https://example.invalid/p2.jpg", "https://example.invalid/w1280/b2.jpg", 8.4),
            CatalogItem(3L, TitleKind.TV, "Serial Trei", 2022, "", "https://example.invalid/p3.jpg", "https://example.invalid/w1280/b3.jpg", 7.9),
        )
        var showLogo by mutableIntStateOf(0) // 0 = false (ecran cu Hero), 1 = true (ecran fără Hero)
        val lookedUpIds = mutableListOf<Long>()
        val logoSpy = TitleLookup<String>(
            peek = { _, id ->
                lookedUpIds += id
                null
            },
            load = { _, _ -> null },
        )

        rule.setContent {
            TvTestScaffold(titleLogoLookup = logoSpy) {
                val state = rememberLazyListState()
                Column(Modifier.fillMaxSize()) {
                    FixedFocusRow(
                        state = state,
                        itemCount = items.size,
                        focusedWidth = tvSpec.cardWidth,
                        focusedHeight = tvSpec.cardHeight,
                        horizontalSpacing = rowSpacing(),
                    ) { row ->
                        itemsIndexed(items, key = { _, it -> it.mediaKey }) { index, item ->
                            PosterCard(
                                item = item,
                                rowKey = "test_row",
                                showTitleLogoOnFocus = showLogo == 1,
                                showFocusBorder = false,
                                focusRequester = row.requester(index),
                                modifier = row.itemModifier(index),
                            )
                        }
                    }
                    // Verifică dimensiunile maxime ale TitleLogo pe cardul fără Hero
                    TitleLogo(
                        title = "Titlu Lung Fără Logo",
                        logoUrl = null,
                        height = 40.dp,
                        maxWidth = 176.dp,
                        modifier = Modifier.testTag("titleLogoBox"),
                    )
                }
            }
        }

        // Ne-focalizat: 112 × 168 dp
        val unfocusedCard2 = rule.onNodeWithContentDescription("Film Doi").getBoundsInRoot()
        assertDpEquals(112.dp, unfocusedCard2.right - unfocusedCard2.left, label = "Unfocused width")
        assertDpEquals(168.dp, unfocusedCard2.bottom - unfocusedCard2.top, label = "Unfocused height")

        // Focalizează primul card (showTitleLogoOnFocus = false -> 0 interogări de siglă)
        val card1 = rule.onNodeWithContentDescription("Film Unu")
        card1.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitUntil(3_000) {
            val b = card1.getBoundsInRoot()
            abs((b.right - b.left).value - 298f) <= 2f
        }
        val card1Bounds = card1.getBoundsInRoot()
        assertDpEquals(40.dp, card1Bounds.left, label = "Card 1 at leadPad")
        assertDpEquals(298.dp, card1Bounds.right - card1Bounds.left, label = "Card 1 expanded width")
        assertDpEquals(168.dp, card1Bounds.bottom - card1Bounds.top, label = "Card 1 height unchanged (no 1.10x)")
        assertEquals("Cu showTitleLogoOnFocus = false nu trebuie cerută sigla titlului", 0, lookedUpIds.size)

        // D-pad Dreapta -> Card 2 glisează la x=40dp și se extinde la 298×168 dp
        card1.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        val card2 = rule.onNodeWithContentDescription("Film Doi")
        rule.waitUntil(3_000) {
            val b2 = card2.getBoundsInRoot()
            abs(b2.left.value - 40f) <= 2f &&
                abs((b2.right - b2.left).value - 298f) <= 2f
        }
        val card2Bounds = card2.getBoundsInRoot()
        assertDpEquals(40.dp, card2Bounds.left, label = "Card 2 glided to leadPad")
        assertDpEquals(298.dp, card2Bounds.right - card2Bounds.left, label = "Card 2 expanded width")
        assertDpEquals(168.dp, card2Bounds.bottom - card2Bounds.top, label = "Card 2 height stays 168dp")
        assertEquals(0, lookedUpIds.size)

        // D-pad Stânga -> Card 1 revine la x=40dp (298×168 dp), iar Card 2 vizibil în dreapta revine la 112×168 dp
        card2.performKeyInput {
            keyDown(Key.DirectionLeft)
            keyUp(Key.DirectionLeft)
        }
        rule.waitUntil(3_000) {
            val b1 = card1.getBoundsInRoot()
            val b2 = card2.getBoundsInRoot()
            abs(b1.left.value - 40f) <= 2f &&
                abs((b1.right - b1.left).value - 298f) <= 2f &&
                abs((b2.right - b2.left).value - 112f) <= 2f
        }
        val card2Collapsed = card2.getBoundsInRoot()
        assertDpEquals(112.dp, card2Collapsed.right - card2Collapsed.left, label = "Card 2 collapsed back to 112dp")
        assertDpEquals(168.dp, card2Collapsed.bottom - card2Collapsed.top, label = "Card 2 collapsed height")

        // Activează showTitleLogoOnFocus = true (ecran fără Hero) -> cardul focalizat (1L) declanșează TitleLogo
        rule.runOnUiThread { showLogo = 1 }
        rule.waitUntil(3_000) { 1L in lookedUpIds }
        assertTrue("Pe ecran fără Hero, TitleLogo trebuie cerut pentru titlul focalizat", 1L in lookedUpIds)

        val logoBounds = rule.onNodeWithTag("titleLogoBox").getBoundsInRoot()
        assertDpEquals(40.dp, logoBounds.bottom - logoBounds.top, label = "TitleLogo height")
        assertTrue("TitleLogo maxWidth <= 176dp", (logoBounds.right - logoBounds.left) <= 176.5.dp)
    }

    @Test
    fun r4_fixedFocusRowLastItemSettlesFlushAtLeadPadAfterDpadRight() {
        val items = listOf(
            CatalogItem(1L, TitleKind.MOVIE, "Primul Titlu", 2023, "", "https://example.invalid/p1.jpg", "https://example.invalid/w1280/b1.jpg", 8.0),
            CatalogItem(2L, TitleKind.MOVIE, "Al Doilea Titlu", 2024, "", "https://example.invalid/p2.jpg", "https://example.invalid/w1280/b2.jpg", 8.2),
            CatalogItem(3L, TitleKind.TV, "Ultimul Titlu", 2025, "", "https://example.invalid/p3.jpg", "https://example.invalid/w1280/b3.jpg", 8.5),
        )

        rule.setContent {
            TvTestScaffold {
                val state = rememberLazyListState()
                FixedFocusRow(
                    state = state,
                    itemCount = items.size,
                    focusedWidth = tvSpec.cardWidth,
                    focusedHeight = tvSpec.cardHeight,
                    horizontalSpacing = rowSpacing(),
                ) { row ->
                    itemsIndexed(items, key = { _, it -> it.mediaKey }) { index, item ->
                        PosterCard(
                            item = item,
                            rowKey = "last_item_row",
                            showTitleLogoOnFocus = false,
                            showFocusBorder = false,
                            focusRequester = row.requester(index),
                            modifier = row.itemModifier(index),
                        )
                    }
                }
            }
        }

        val c1 = rule.onNodeWithContentDescription("Primul Titlu")
        val c2 = rule.onNodeWithContentDescription("Al Doilea Titlu")
        val c3 = rule.onNodeWithContentDescription("Ultimul Titlu")

        c1.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitUntil(3_000) {
            val b = c1.getBoundsInRoot()
            abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
        }

        c1.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        rule.waitUntil(3_000) {
            val b = c2.getBoundsInRoot()
            abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
        }

        c2.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        rule.waitUntil(3_000) {
            val b = c3.getBoundsInRoot()
            abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
        }
        val lastBounds = c3.getBoundsInRoot()
        assertDpEquals(40.dp, lastBounds.left, label = "Last item settles flush at leadPad")
        assertDpEquals(298.dp, lastBounds.right - lastBounds.left, label = "Last item expanded width")
        assertDpEquals(168.dp, lastBounds.bottom - lastBounds.top, label = "Last item height")

        // D-pad Dreapta suplimentar pe ultimul element nu pierde focusul și nu deplasează cardul.
        c3.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        rule.waitForIdle()
        c3.assertIsFocused()
        val clampedBounds = c3.getBoundsInRoot()
        assertDpEquals(40.dp, clampedBounds.left, label = "Last item stays clamped at leadPad")
        assertDpEquals(298.dp, clampedBounds.right - clampedBounds.left, label = "Last item width stays 298dp")
    }

    // ---------- R5: PersonRow navighează prin FixedFocusRow fără modificarea dimensiunilor (112×168 dp) ----------

    @Test
    fun r5_personRowNavigatesWithDpadWithoutResizingCards() {
        val people = listOf(
            PersonSummary(10L, "Actor Unu", null, "Rol 1"),
            PersonSummary(11L, "Actor Doi", null, "Rol 2"),
            PersonSummary(12L, "Actor Trei", null, "Rol 3"),
        )

        rule.setContent {
            TvTestScaffold {
                PersonRow(title = "Distribuție", people = people)
            }
        }

        val p1 = rule.onNodeWithContentDescription("Actor Unu, Rol 1")
        val p2 = rule.onNodeWithContentDescription("Actor Doi, Rol 2")

        p1.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()

        val p1Initial = p1.getBoundsInRoot()
        assertDpEquals(40.dp, p1Initial.left, label = "Person 1 at leadPad")
        assertDpEquals(112.dp, p1Initial.right - p1Initial.left, label = "Person 1 focused width")
        assertDpEquals(168.dp, p1Initial.bottom - p1Initial.top, label = "Person 1 focused height")

        // D-pad Dreapta -> Actor Doi glisează la x=40dp, păstrând 112×168 dp
        p1.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        rule.waitUntil(3_000) {
            abs(p2.getBoundsInRoot().left.value - 40f) <= 2f
        }
        val p2Focused = p2.getBoundsInRoot()
        assertDpEquals(40.dp, p2Focused.left, label = "Person 2 at leadPad")
        assertDpEquals(112.dp, p2Focused.right - p2Focused.left, label = "Person 2 width unchanged")
        assertDpEquals(168.dp, p2Focused.bottom - p2Focused.top, label = "Person 2 height unchanged")

        // D-pad Stânga -> Actor Unu revine la x=40dp, păstrând 112×168 dp
        p2.performKeyInput {
            keyDown(Key.DirectionLeft)
            keyUp(Key.DirectionLeft)
        }
        rule.waitUntil(3_000) {
            abs(p1.getBoundsInRoot().left.value - 40f) <= 2f
        }
        val p1Returned = p1.getBoundsInRoot()
        assertDpEquals(40.dp, p1Returned.left, label = "Person 1 returned to leadPad")
        assertDpEquals(112.dp, p1Returned.right - p1Returned.left, label = "Person 1 width unchanged")
        assertDpEquals(168.dp, p1Returned.bottom - p1Returned.top, label = "Person 1 height unchanged")
    }
}
