package ro.ak.vodunify.ui.home

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.HomeCatalog
import ro.ak.vodunify.core.catalog.MovieReleaseEvent
import ro.ak.vodunify.core.catalog.ReleaseChannel
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.TitleOrigin
import java.io.File
import kotlin.io.path.createTempDirectory

class HomeSnapshotStoreTest {
    private val tempDir: File = createTempDirectory("home-snapshot-test").toFile()
    private val legacyJson = Json { ignoreUnknownKeys = true }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun loadsLegacyJsonFormatWrittenWithEncodeToStringForBackwardCompatibility() = runTest {
        val file = File(tempDir, "home_snapshot.json")
        val legacySnapshot = HomeSnapshot(
            catalog = HomeCatalog(
                hero = listOf(
                    CatalogItem(
                        id = 603L,
                        kind = TitleKind.MOVIE,
                        title = "The Matrix",
                        year = 1999,
                        overview = "Welcome to the Real World.",
                        posterUrl = "https://image.tmdb.org/t/p/w500/matrix.jpg",
                        backdropUrl = "https://image.tmdb.org/t/p/w1280/matrix_bg.jpg",
                        rating = 8.7,
                        genreIds = listOf(28, 878),
                        origin = TitleOrigin(language = "en", countries = listOf("US"), originalTitle = "The Matrix"),
                    ),
                ),
                rows = listOf(
                    CatalogRow(
                        id = "movies",
                        title = "Filme populare",
                        items = listOf(
                            CatalogItem(
                                id = 603L,
                                kind = TitleKind.MOVIE,
                                title = "The Matrix",
                                year = 1999,
                                overview = "Welcome to the Real World.",
                                posterUrl = "https://image.tmdb.org/t/p/w500/matrix.jpg",
                                backdropUrl = "https://image.tmdb.org/t/p/w1280/matrix_bg.jpg",
                                rating = 8.7,
                            ),
                        ),
                    ),
                ),
            ),
            personal = PersonalRows(
                state = PersonalState.CONNECTED,
                continueMovies = listOf(
                    PersonalItem(
                        key = "resume:1",
                        kind = TitleKind.MOVIE,
                        tmdbId = 603L,
                        title = "The Matrix",
                        subtitle = "45%",
                        backdropUrl = "https://image.tmdb.org/t/p/w1280/matrix_bg.jpg",
                        posterUrl = "https://image.tmdb.org/t/p/w500/matrix.jpg",
                        progress = 0.45f,
                        showsProgress = true,
                        appPackage = "com.netflix.ninja",
                    ),
                ),
                newMovies = listOf(
                    PersonalItem(
                        key = "new:movie:10",
                        kind = TitleKind.MOVIE,
                        tmdbId = 10L,
                        title = "Premieră RO",
                        subtitle = "Azi",
                        backdropUrl = null,
                        posterUrl = null,
                        progress = null,
                        showsProgress = false,
                        release = MovieReleaseEvent(
                            channel = ReleaseChannel.STREAMING,
                            region = "RO",
                            date = "2026-12-16",
                            serviceId = "netflix",
                            serviceName = "Netflix",
                            mine = true,
                        ),
                        eventDate = "2026-12-16",
                    ),
                ),
            ),
            releaseRefresh = HomeReleaseRefresh(key = "ro-RO|2026-12-16", at = 1_700_000_000_000L),
            catalogSavedAt = 1_700_000_000_123L,
        )

        // Simulăm fișierul exact scris de v1.0.16 prin encodeToString, plus un câmp necunoscut din versiuni viitoare/trecute.
        val raw = legacyJson.encodeToString(HomeSnapshot.serializer(), legacySnapshot)
        val rawWithUnknownField = raw.dropLast(1) + ""","legacyExtraField":42}"""
        file.writeText(rawWithUnknownField, Charsets.UTF_8)

        val store = HomeSnapshotStore(file, saveDebounceMs = 0L)
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals(legacySnapshot, loaded)
        assertEquals(legacySnapshot, store.memory)
    }

    @Test
    fun streamingSaveAndLoadRoundTripAndAtomicOverwrite() = runTest {
        val file = File(tempDir, "nested/home_snapshot.json")
        val store = HomeSnapshotStore(file, saveDebounceMs = 0L)

        val firstCatalog = HomeCatalog(
            hero = listOf(CatalogItem(1L, TitleKind.MOVIE, "Film 1", 2025, "Desc", null, null, 7.5)),
            rows = listOf(CatalogRow("movies", "Filme populare", listOf(CatalogItem(1L, TitleKind.MOVIE, "Film 1", 2025, "Desc", null, null, 7.5)))),
        )
        val personal = PersonalRows(
            state = PersonalState.CONNECTED,
            continueMovies = listOf(
                PersonalItem("resume:1", TitleKind.MOVIE, 1L, "Film 1", "20%", null, null, 0.2f, true),
            ),
        )
        store.saveCatalog(firstCatalog)
        store.savePersonal(personal)
        store.markReleasesRefreshed("key-1")
        store.awaitPendingSave()

        assertTrue(file.exists())
        assertFalse(File(file.parentFile, file.name + ".tmp").exists())

        // Verificăm că UTF-8 JSON-ul scris prin encodeToStream este complet compatibil cu decodeFromString și cu un nou store.
        val decodedLegacy = legacyJson.decodeFromString(HomeSnapshot.serializer(), file.readText(Charsets.UTF_8))
        assertEquals(firstCatalog, decodedLegacy.catalog)
        assertEquals(personal, decodedLegacy.personal)
        assertEquals("key-1", decodedLegacy.releaseRefresh?.key)

        val freshStoreAfterFirst = HomeSnapshotStore(file, saveDebounceMs = 0L)
        assertEquals(decodedLegacy, freshStoreAfterFirst.load())

        // Suprascriere ulterioară când fișierul există deja pe disc.
        val secondCatalog = HomeCatalog(
            hero = listOf(CatalogItem(2L, TitleKind.TV, "Serial 2", 2026, "Desc 2", null, null, 8.4)),
            rows = listOf(CatalogRow("shows", "Seriale populare", listOf(CatalogItem(2L, TitleKind.TV, "Serial 2", 2026, "Desc 2", null, null, 8.4)))),
        )
        store.saveCatalog(secondCatalog)
        store.awaitPendingSave()

        assertFalse(File(file.parentFile, file.name + ".tmp").exists())
        val freshStoreAfterSecond = HomeSnapshotStore(file, saveDebounceMs = 0L)
        val reloaded = freshStoreAfterSecond.load()
        assertEquals(secondCatalog, reloaded?.catalog)
        assertEquals(personal, reloaded?.personal)
    }

    @Test
    fun loadReturnsNullWhenMissingOrMalformed() = runTest {
        val missingFile = File(tempDir, "missing_snapshot.json")
        assertNull(HomeSnapshotStore(missingFile, saveDebounceMs = 0L).load())

        val corruptFile = File(tempDir, "corrupt_snapshot.json")
        corruptFile.writeText("{not valid json", Charsets.UTF_8)
        assertNull(HomeSnapshotStore(corruptFile, saveDebounceMs = 0L).load())
    }
}
