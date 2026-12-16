package ro.ak.vodunify.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.tracking.SyncStatus

class HomeRowEqualityTest {

    private fun personalItem(key: String, title: String) = PersonalItem(
        key = key,
        kind = TitleKind.MOVIE,
        tmdbId = 100L,
        title = title,
        subtitle = "45%",
        backdropUrl = null,
        posterUrl = "https://image.tmdb.org/t/p/w500/p.jpg",
        progress = 0.45f,
        showsProgress = true,
    )

    @Test
    fun homeRowEqualityIgnoresContentLambdaAndComparesKeyFocusableAndData() {
        val rowData = CatalogRow(
            id = "popular_movies",
            title = "Filme populare",
            items = listOf(
                CatalogItem(
                    id = 1L,
                    kind = TitleKind.MOVIE,
                    title = "Film A",
                    year = 2025,
                    overview = "",
                    posterUrl = null,
                    backdropUrl = null,
                    rating = 8.1,
                ),
            ),
        )

        val rowA = HomeRow(key = "popular_movies", focusable = true, data = rowData) {}
        val rowB = HomeRow(key = "popular_movies", focusable = true, data = rowData.copy()) {}
        assertEquals(rowA, rowB)
        assertEquals(rowA.hashCode(), rowB.hashCode())

        val differentKey = HomeRow(key = "trending_movies", focusable = true, data = rowData) {}
        assertNotEquals(rowA, differentKey)

        val differentFocusable = HomeRow(key = "popular_movies", focusable = false, data = rowData) {}
        assertNotEquals(rowA, differentFocusable)

        val updatedData = rowData.copy(
            items = rowData.items + CatalogItem(
                id = 2L,
                kind = TitleKind.MOVIE,
                title = "Film B",
                year = 2026,
                overview = "",
                posterUrl = null,
                backdropUrl = null,
                rating = 7.4,
            ),
        )
        val rowUpdated = HomeRow(key = "popular_movies", focusable = true, data = updatedData) {}
        assertNotEquals(rowA, rowUpdated)
    }

    @Test
    fun personalHomeRowsProduceStableRowsAndOnlyInvalidateModifiedRow() {
        val continueMovie = personalItem("resume:1", "Film 1")
        val newMovie = personalItem("new:movie:2", "Film 2")
        val initial = PersonalRows(
            state = PersonalState.CONNECTED,
            continueMovies = listOf(continueMovie),
            newMovies = listOf(newMovie),
        )

        val list1 = personalHomeRows(initial, SyncStatus.Idle) {}
        val list2 = personalHomeRows(initial.copy(), SyncStatus.Idle) {}
        assertEquals(list1, list2)

        val updated = initial.copy(
            continueMovies = listOf(continueMovie, personalItem("resume:3", "Film 3")),
        )
        val list3 = personalHomeRows(updated, SyncStatus.Idle) {}
        assertEquals(2, list3.size)
        assertNotEquals("Rândul modificat trebuie să aibă egalitate falsă", list1[0], list3[0])
        assertEquals("Rândul nemodificat trebuie să rămână egal", list1[1], list3[1])
    }
}
