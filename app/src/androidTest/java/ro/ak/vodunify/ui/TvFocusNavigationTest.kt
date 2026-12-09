package ro.ak.vodunify.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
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
import ro.ak.vodunify.core.catalog.DiscoverFilters
import ro.ak.vodunify.core.catalog.DiscoverPeriod
import ro.ak.vodunify.core.catalog.DiscoverService
import ro.ak.vodunify.core.catalog.DiscoverSort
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
import ro.ak.vodunify.core.prefs.Market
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
import ro.ak.vodunify.core.update.ApkInstaller
import ro.ak.vodunify.core.update.UpdateRepository
import ro.ak.vodunify.ui.calendar.CalendarScreen
import ro.ak.vodunify.ui.calendar.CalendarViewModel
import ro.ak.vodunify.ui.components.BackdropState
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.Dropdown
import ro.ak.vodunify.ui.components.FixedFocusRow
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.FocusRestore
import ro.ak.vodunify.ui.components.HomeRowFocus
import ro.ak.vodunify.ui.components.HomeRows
import ro.ak.vodunify.ui.components.LocalBackdrop
import ro.ak.vodunify.ui.components.LocalFocusRestore
import ro.ak.vodunify.ui.components.LocalHomeRows
import ro.ak.vodunify.ui.components.LocalLayoutSpec
import ro.ak.vodunify.ui.components.LocalTitleLogo
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PersonRow
import ro.ak.vodunify.ui.components.PosterCard
import ro.ak.vodunify.ui.components.TitleLogo
import ro.ak.vodunify.ui.components.TitleLookup
import ro.ak.vodunify.ui.components.layoutSpecFor
import ro.ak.vodunify.ui.components.rowSpacing
import ro.ak.vodunify.ui.details.DetailsScreen
import ro.ak.vodunify.ui.details.DetailsViewModel
import ro.ak.vodunify.ui.discover.DiscoverScreen
import ro.ak.vodunify.ui.discover.DiscoverSnapshotStore
import ro.ak.vodunify.ui.discover.DiscoverViewModel
import ro.ak.vodunify.ui.library.LibraryScreen
import ro.ak.vodunify.ui.library.LibrarySnapshotStore
import ro.ak.vodunify.ui.library.LibraryViewModel
import ro.ak.vodunify.ui.navigation.CatalogActions
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
import ro.ak.vodunify.ui.settings.AccountsViewModel
import ro.ak.vodunify.ui.settings.SettingsScreen
import ro.ak.vodunify.ui.settings.SettingsViewModel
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
        val okHttp: OkHttpClient,
        val json: Json,
        val db: VodDatabase,
        val tmdb: TmdbClient,
        val catalog: CatalogRepository,
        val registry: ConnectorRegistry,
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
            context, okHttp, json, db, tmdb, catalog, registry, catalogPrefs, playbackPrefs, tracking,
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

    private fun discoverMockResponses(): Map<String, String> = mapOf(
        "genre/movie/list?" to """
            {"genres":[{"id":28,"name":"Acțiune"},{"id":10765,"name":"Science Fiction & Fantasy"}]}
        """.trimIndent(),
        "genre/tv/list?" to """
            {"genres":[{"id":18,"name":"Dramă"},{"id":10765,"name":"Science Fiction & Fantasy"}]}
        """.trimIndent(),
        "discover/movie?" to """
            {"page":1,"total_pages":3,"results":[
              {"id":101,"title":"Film Discover 1","release_date":"2025-01-01","vote_average":8.1},
              {"id":102,"title":"Film Discover 2","release_date":"2025-02-01","vote_average":7.8},
              {"id":103,"title":"Film Discover 3","release_date":"2025-03-01","vote_average":7.5}
            ]}
        """.trimIndent(),
        "discover/tv?" to """
            {"page":1,"total_pages":3,"results":[
              {"id":201,"name":"Serial Discover 1","first_air_date":"2025-01-01","vote_average":8.5},
              {"id":202,"name":"Serial Discover 2","first_air_date":"2025-02-01","vote_average":8.2}
            ]}
        """.trimIndent(),
    )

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

    // ---------- R1: Navigare spre dreapta pe rând portrait cu unfocusedWidth fără recul/balans ----------

    @Test
    fun r1_portraitRowRightNavigationWithUnfocusedWidthSettlesSmoothlyWithoutRecoil() {
        val items = listOf(
            CatalogItem(11L, TitleKind.MOVIE, "Portrait 1", 2023, "", "https://example.invalid/p1.jpg", "https://example.invalid/w1280/b1.jpg", 8.0),
            CatalogItem(12L, TitleKind.MOVIE, "Portrait 2", 2024, "", "https://example.invalid/p2.jpg", "https://example.invalid/w1280/b2.jpg", 8.2),
            CatalogItem(13L, TitleKind.TV, "Portrait 3", 2025, "", "https://example.invalid/p3.jpg", "https://example.invalid/w1280/b3.jpg", 8.4),
            CatalogItem(14L, TitleKind.MOVIE, "Portrait 4", 2025, "", "https://example.invalid/p4.jpg", "https://example.invalid/w1280/b4.jpg", 8.6),
        )

        rule.setContent {
            TvTestScaffold {
                Box(Modifier.requiredSize(960.dp, 540.dp)) {
                    val state = rememberLazyListState()
                    FixedFocusRow(
                        state = state,
                        itemCount = items.size,
                        focusedWidth = tvSpec.cardWidth,
                        focusedHeight = tvSpec.cardHeight,
                        unfocusedWidth = tvSpec.posterWidth,
                        horizontalSpacing = rowSpacing(),
                    ) { row ->
                        itemsIndexed(items, key = { _, it -> it.mediaKey }) { index, item ->
                            PosterCard(
                                item = item,
                                rowKey = "r1_portrait_row",
                                showTitleLogoOnFocus = false,
                                showFocusBorder = false,
                                focusRequester = row.requester(index),
                                modifier = row.itemModifier(index),
                            )
                        }
                    }
                }
            }
        }

        val c1 = rule.onNodeWithContentDescription("Portrait 1")
        val c2 = rule.onNodeWithContentDescription("Portrait 2")
        val c3 = rule.onNodeWithContentDescription("Portrait 3")

        c1.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitUntil(3_000) {
            val b = c1.getBoundsInRoot()
            abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
        }

        // Navigări consecutive spre dreapta: fiecare card se așază exact la 40dp, 298×168 dp, iar vecinii revin la 112dp
        c1.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        rule.waitUntil(3_000) {
            val b = c2.getBoundsInRoot()
            abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
        }
        c2.assertIsFocused()
        val c2Bounds = c2.getBoundsInRoot()
        assertDpEquals(40.dp, c2Bounds.left, label = "Portrait 2 at leadPad")
        assertDpEquals(298.dp, c2Bounds.right - c2Bounds.left, label = "Portrait 2 expanded width")
        assertDpEquals(168.dp, c2Bounds.bottom - c2Bounds.top, label = "Portrait 2 height")

        c2.performKeyInput {
            keyDown(Key.DirectionRight)
            keyUp(Key.DirectionRight)
        }
        rule.waitUntil(3_000) {
            val b = c3.getBoundsInRoot()
            abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
        }
        c3.assertIsFocused()
        val c3Bounds = c3.getBoundsInRoot()
        assertDpEquals(40.dp, c3Bounds.left, label = "Portrait 3 at leadPad")
        assertDpEquals(298.dp, c3Bounds.right - c3Bounds.left, label = "Portrait 3 expanded width")
        assertDpEquals(168.dp, c3Bounds.bottom - c3Bounds.top, label = "Portrait 3 height")
    }

    // ---------- R2: Tranziție verticală fluidă între rânduri la navigare sus/jos ----------

    @Test
    fun r2_verticalRowNavigationAnimatesDownAndBackUpAcrossHomeRows() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        UiPrefs.init(context)
        assertTrue("rowAnimation trebuie să fie pornit implicit (row_animation_v3)", UiPrefs.rowAnimation.value)

        val rowItems = listOf(
            listOf(CatalogItem(1L, TitleKind.MOVIE, "Rând 0 Film", 2023, "", null, null, 8.0)),
            listOf(CatalogItem(2L, TitleKind.MOVIE, "Rând 1 Film", 2024, "", null, null, 8.1)),
            listOf(CatalogItem(3L, TitleKind.MOVIE, "Rând 2 Film", 2025, "", null, null, 8.2)),
        )
        val keys = listOf("row_0", "row_1", "row_2")
        val rowHeight = 203.dp

        lateinit var verticalListState: androidx.compose.foundation.lazy.LazyListState
        rule.setContent {
            TvTestScaffold {
                Box(Modifier.requiredSize(960.dp, 240.dp)) {
                    verticalListState = rememberLazyListState()
                    val scope = rememberCoroutineScope()
                    val rows = remember(rowHeight, verticalListState, scope) {
                        HomeRows(slotHeight = rowHeight, state = verticalListState, scope = scope, visibleRows = 1)
                    }
                    FixedRowsScroll(true) {
                        CompositionLocalProvider(LocalHomeRows provides rows) {
                            LazyColumn(
                                state = verticalListState,
                                userScrollEnabled = false,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clipToBounds()
                                    .onPreviewKeyEvent { rows.move(it, keys, animate = UiPrefs.rowAnimation.value) },
                            ) {
                                itemsIndexed(rowItems, key = { idx, _ -> keys[idx] }) { idx, items ->
                                    HomeRowFocus(keys[idx], idx) {
                                        val rowState = rememberLazyListState()
                                        Box(Modifier.fillMaxWidth().height(rowHeight)) {
                                            FixedFocusRow(
                                                state = rowState,
                                                itemCount = items.size,
                                                focusedWidth = tvSpec.cardWidth,
                                                focusedHeight = tvSpec.cardHeight,
                                                unfocusedWidth = tvSpec.posterWidth,
                                                horizontalSpacing = rowSpacing(),
                                            ) { row ->
                                                itemsIndexed(items, key = { _, it -> it.mediaKey }) { cardIdx, item ->
                                                    PosterCard(
                                                        item = item,
                                                        rowKey = keys[idx],
                                                        showTitleLogoOnFocus = false,
                                                        showFocusBorder = false,
                                                        focusRequester = row.requester(cardIdx),
                                                        modifier = row.itemModifier(cardIdx),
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

        val r0Card = rule.onNodeWithContentDescription("Rând 0 Film")
        val r1Card = rule.onNodeWithContentDescription("Rând 1 Film")
        r0Card.performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        r0Card.assertIsFocused()
        assertEquals(0, verticalListState.firstVisibleItemIndex)

        // D-pad Jos -> rândul 1 urcă la index 1 și primește focus
        r0Card.performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        rule.waitUntil(3_000) {
            verticalListState.firstVisibleItemIndex == 1 &&
                verticalListState.firstVisibleItemScrollOffset == 0
        }
        rule.waitUntil(3_000) {
            runCatching {
                r1Card.assertIsFocused()
                true
            }.getOrDefault(false)
        }

        // D-pad Sus din rândul 1 (când rândul 0 este în afara viewport-ului sus) -> animă și revine curat pe rândul 0
        r1Card.performKeyInput {
            keyDown(Key.DirectionUp)
            keyUp(Key.DirectionUp)
        }
        rule.waitUntil(3_000) {
            verticalListState.firstVisibleItemIndex == 0 &&
                verticalListState.firstVisibleItemScrollOffset == 0
        }
        rule.waitUntil(3_000) {
            runCatching {
                r0Card.assertIsFocused()
                true
            }.getOrDefault(false)
        }
    }

    // ---------- R2 (Calendar): Capsule de filtre compacte în Calendar aliniate cu Discover (~28–30 dp) ----------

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

    // ---------- R3: Descoperă — 2 rânduri infinite („Filme” & „Seriale”) și 8 filtre compacte + „Șterge” pe un singur rând în 960×540 dp ----------

    @Test
    fun r3_discoverTvShowsTwoRowsAndSingleRowCompactFiltersWithLongSelectionsIn960x540() {
        val deps = createDeps(tmdbResponses = discoverMockResponses())
        try {
            val discoverVm = DiscoverViewModel(
                catalog = deps.catalog,
                prefs = deps.catalogPrefs,
                playback = deps.playbackPrefs,
                resolver = deps.resolver,
                snapshotStore = DiscoverSnapshotStore(deps.context),
            )

            rule.setContent {
                TvTestScaffold {
                    // Viewport disponibil sub TopBar (~68dp): folosim exact 960×472 dp (sau 960×540 dp complet)
                    Box(Modifier.requiredSize(960.dp, 472.dp)) {
                        DiscoverScreen(viewModel = discoverVm)
                    }
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Filme").assertIsDisplayed()
                    rule.onNodeWithText("Seriale").assertIsDisplayed()
                    rule.onNodeWithContentDescription("Film Discover 1").fetchSemanticsNode()
                    rule.onNodeWithContentDescription("Serial Discover 1").fetchSemanticsNode()
                    rule.onNodeWithText("Populare").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }

            // Filtrele eliminate în R3 nu trebuie să existe
            rule.onAllNodesWithText("Filme și seriale", substring = true).assertCountEquals(0)
            rule.onAllNodesWithText("Fără:", substring = true).assertCountEquals(0)
            rule.onAllNodesWithText("Durată", substring = true).assertCountEquals(0)

            // Aplicăm selecții lungi pe toate cele 8 filtre -> apare și „Șterge”
            val period3m = DiscoverPeriod.options().first { it.label == "Ultimele 3 luni" }
            val longService = DiscoverService("Amazon Prime Video", setOf(119), Market.RO, owned = true)
            rule.runOnUiThread {
                discoverVm.setFilters {
                    DiscoverFilters(
                        sort = DiscoverSort.TOP_RATED,
                        genreId = 10765,
                        period = period3m,
                        service = longService,
                        minRating = 8,
                        minVotes = 5000,
                        country = "KR",
                        language = "ko",
                    )
                }
            }

            val activeLabels = listOf(
                "Top note",
                "Gen: Science Fiction & Fantasy",
                "Per: 3 luni",
                "Pe: Amazon Prime Video (RO)",
                "Notă ≥8",
                "Vot ≥5000",
                "Țară: KR",
                "Limbă: KO",
                "Șterge",
            )
            rule.waitUntil(5_000) {
                runCatching {
                    activeLabels.forEach { rule.onNodeWithText(it).fetchSemanticsNode() }
                    true
                }.getOrDefault(false)
            }
            rule.waitForIdle()

            // Toate cele 8 filtre + „Șterge” trebuie să stea pe un singur rând orizontal, în interiorul [40dp..920dp]
            val filterCentersY = mutableListOf<Dp>()
            activeLabels.forEach { label ->
                val bounds = rule.onNodeWithText(label).getBoundsInRoot()
                assertTrue("Filtrul '$label' (${bounds.left}) depășește marginea stângă", bounds.left >= 39.dp)
                assertTrue("Filtrul '$label' (${bounds.right}) depășește marginea dreaptă 920dp", bounds.right <= 921.dp)
                filterCentersY += (bounds.top + bounds.bottom) / 2f
            }
            val minY = filterCentersY.min()
            val maxY = filterCentersY.max()
            assertTrue("Filtrele trebuie să rămână pe un singur rând (deltaY=${maxY - minY})", maxY - minY <= 4.dp)

            // Ambele rânduri („Filme” și „Seriale”) și posterele lor rămân vizibile simultan
            val moviesTitleBounds = rule.onNodeWithText("Filme").getBoundsInRoot()
            val showsTitleBounds = rule.onNodeWithText("Seriale").getBoundsInRoot()
            assertTrue("'Filme' trebuie să fie sub bara de filtre", moviesTitleBounds.top > maxY)
            assertTrue("'Seriale' trebuie să fie sub 'Filme'", showsTitleBounds.top > moviesTitleBounds.bottom)
            assertTrue("'Seriale' și rândul său încap în viewport-ul TV", showsTitleBounds.bottom <= 472.dp)
            rule.onNodeWithContentDescription("Film Discover 1").assertIsDisplayed()
            rule.onNodeWithContentDescription("Serial Discover 1").assertIsDisplayed()
        } finally {
            deps.close()
        }
    }

    // ---------- R4: Lanț Back în 3 pași + butoane dialog de ieșire centrate ----------

    @Test
    fun r4_threeStepBackChainAndCenteredExitDialogOnDiscover() {
        val deps = createDeps(tmdbResponses = discoverMockResponses())
        try {
            val discoverVm = DiscoverViewModel(
                catalog = deps.catalog,
                prefs = deps.catalogPrefs,
                playback = deps.playbackPrefs,
                resolver = deps.resolver,
                snapshotStore = DiscoverSnapshotStore(deps.context),
            )
            var exitPrompt by mutableStateOf(false)
            lateinit var backDispatcher: androidx.activity.OnBackPressedDispatcher

            rule.setContent {
                backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
                TvTestScaffold {
                    Box(Modifier.requiredSize(960.dp, 472.dp)) {
                        BackHandler(enabled = !exitPrompt) { exitPrompt = true }
                        DiscoverScreen(viewModel = discoverVm)
                        if (exitPrompt) {
                            Dialog(onDismissRequest = { exitPrompt = false }) {
                                Surface(
                                    shape = AlertDialogDefaults.shape,
                                    color = AlertDialogDefaults.containerColor,
                                    tonalElevation = AlertDialogDefaults.TonalElevation,
                                    modifier = Modifier
                                        .widthIn(min = 280.dp, max = 420.dp)
                                        .testTag("exitDialogSurface"),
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
                                            OutlinedButton(onClick = { exitPrompt = false }) { Text("Rămâi") }
                                            Button(onClick = { exitPrompt = false }) { Text("Ieși") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithContentDescription("Film Discover 1").fetchSemanticsNode()
                    rule.onNodeWithContentDescription("Film Discover 2").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }

            val film1 = rule.onNodeWithContentDescription("Film Discover 1")
            val film2 = rule.onNodeWithContentDescription("Film Discover 2")
            film1.performSemanticsAction(SemanticsActions.RequestFocus)
            rule.waitUntil(3_000) {
                val b = film1.getBoundsInRoot()
                abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
            }

            // Navigăm pe al doilea element din rând
            film1.performKeyInput {
                keyDown(Key.DirectionRight)
                keyUp(Key.DirectionRight)
            }
            rule.waitUntil(3_000) {
                val b = film2.getBoundsInRoot()
                abs(b.left.value - 40f) <= 2f && abs((b.right - b.left).value - 298f) <= 2f
            }
            film2.assertIsFocused()

            // Pasul 1 Back: din interiorul rândului -> la începutul rândului (Film Discover 1)
            rule.runOnUiThread { backDispatcher.onBackPressed() }
            rule.waitUntil(3_000) {
                runCatching {
                    film1.assertIsFocused()
                    val b = film1.getBoundsInRoot()
                    abs(b.left.value - 40f) <= 2f
                }.getOrDefault(false)
            }
            assertTrue("Pasul 1 Back nu trebuie să deschidă dialogul de ieșire", !exitPrompt)

            // Pasul 2 Back: de la începutul rândului -> în zona de sus (primul filtru: „Populare”)
            rule.runOnUiThread { backDispatcher.onBackPressed() }
            rule.waitUntil(3_000) {
                runCatching {
                    rule.onNodeWithText("Populare").assertIsFocused()
                    true
                }.getOrDefault(false)
            }
            assertTrue("Pasul 2 Back nu trebuie să deschidă dialogul de ieșire", !exitPrompt)

            // Pasul 3 Back: din zona de sus -> deschide dialogul de ieșire cu butoane centrate
            rule.runOnUiThread { backDispatcher.onBackPressed() }
            rule.waitUntil(3_000) {
                runCatching {
                    rule.onNodeWithText("Ieși din AK VOD Unify?").assertIsDisplayed()
                    rule.onNodeWithText("Rămâi").assertIsDisplayed()
                    rule.onNodeWithText("Ieși").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }

            val surfaceBounds = rule.onNodeWithTag("exitDialogSurface").getBoundsInRoot()
            val stayBounds = rule.onNodeWithText("Rămâi").getBoundsInRoot()
            val exitBounds = rule.onNodeWithText("Ieși").getBoundsInRoot()
            val leftMargin = stayBounds.left - surfaceBounds.left
            val rightMargin = surfaceBounds.right - exitBounds.right
            assertDpEquals(leftMargin, rightMargin, tolerance = 4.dp, label = "Exit dialog buttons centered horizontally")
        } finally {
            deps.close()
        }
    }

    // ---------- R5: Lista mea fără opțiune „Aspect: Grilă/Rânduri” și navigare D-pad Jos peste secțiuni goale ----------

    @Test
    fun r5_libraryTvHeaderDisplaysSyncAndSortWithoutGridAspectOption() {
        val deps = createDeps()
        try {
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
                    rule.onNodeWithText("Ordine: Recent").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }

            // R5: nicio opțiune „Aspect: Grilă” sau „Aspect: Rânduri” în Lista mea
            rule.onAllNodesWithText("Aspect:", substring = true).assertCountEquals(0)

            val syncBounds = rule.onNodeWithText("Sincronizează").getBoundsInRoot()
            val sortBounds = rule.onNodeWithText("Ordine: Recent").getBoundsInRoot()
            val referenceH = syncBounds.bottom - syncBounds.top
            val sortH = sortBounds.bottom - sortBounds.top
            assertTrue("Butonul compact 'Sincronizează' ($referenceH) trebuie să fie ~28-30dp", referenceH in 24.dp..33.dp)
            assertDpEquals(referenceH, sortH, tolerance = 2.dp, label = "LibraryTvHeader 'Ordine: Recent' height")
        } finally {
            deps.close()
        }
    }

    @Test
    fun r5_libraryTvRowsReachWatchedViaDpadDownWhenInProgressAndWatchlistEmpty() {
        val deps = createDeps()
        try {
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
                    rule.onNodeWithText("Văzute · Filme (2)").assertIsDisplayed()
                    rule.onNodeWithContentDescription("Matrix Văzut, 1999").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }
            rule.waitForIdle()

            // Pornește din antet („Sincronizează”) și apasă D-pad Jos: trebuie să sară peste secțiunile goale
            // („Vreau să văd Filme/Seriale”) și să ajungă direct pe primul card din „Văzute · Filme”.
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

    // ---------- R5: Setări fără opțiune de aspect grilă & Calendar Lună păstrat ----------

    @Test
    fun r5_settingsHidesLibraryGridOptionAndCalendarMonthPreserved() {
        val deps = createDeps()
        try {
            val settingsVm = SettingsViewModel(
                updates = UpdateRepository(deps.context, deps.okHttp, deps.json),
                installer = ApkInstaller(deps.context),
                registry = deps.registry,
                catalogPrefs = deps.catalogPrefs,
                catalog = deps.catalog,
            )
            val accountsVm = AccountsViewModel(deps.registry, deps.tracking)

            rule.setContent {
                TvTestScaffold {
                    SettingsScreen(viewModel = settingsVm, accounts = accountsVm)
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Interfață").fetchSemanticsNode()
                    true
                }.getOrDefault(false)
            }
            rule.onNodeWithText("Interfață").performClick()

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Animație la schimbarea rândului (TV)").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }

            // În Setări → Interfață nu mai există opțiunea de aspect grilă pentru Lista mea
            rule.onAllNodesWithText("Grilă", substring = true).assertCountEquals(0)
            rule.onAllNodesWithText("Aspect", substring = true).assertCountEquals(0)
        } finally {
            deps.close()
        }
    }

    @Test
    fun r5_calendarMonthModeRemainsAvailable() {
        val deps = createDeps()
        try {
            val calendarVm = CalendarViewModel(
                savedState = SavedStateHandle(mapOf("mode" to "MONTH")),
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
                    CalendarScreen(
                        onBackdropChange = {},
                        viewModel = calendarVm,
                        chooser = deps.chooser,
                    )
                }
            }

            rule.waitUntil(5_000) {
                runCatching {
                    rule.onNodeWithText("Lună").assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
        } finally {
            deps.close()
        }
    }

    // ---------- R1 & PosterCard: FixedFocusRow cu unfocusedWidth glisează la x=40dp, se extinde la 298×168 dp, siglă condiționată ----------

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
                        unfocusedWidth = tvSpec.posterWidth,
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
                    unfocusedWidth = tvSpec.posterWidth,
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
