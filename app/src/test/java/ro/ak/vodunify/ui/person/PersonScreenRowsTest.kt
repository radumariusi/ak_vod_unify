package ro.ak.vodunify.ui.person

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.PersonCreditGroup
import ro.ak.vodunify.core.catalog.TitleKind

class PersonScreenRowsTest {

    private fun item(id: Long): CatalogItem = CatalogItem(
        kind = TitleKind.MOVIE,
        id = id,
        title = "Titlu $id",
        overview = "",
        posterUrl = null,
        backdropUrl = null,
        year = 2024,
        rating = 7.5,
    )

    @Test
    fun personRowTitleKeepsFullCountWithoutChunking() {
        val largeGroup = PersonCreditGroup(
            id = "acting",
            label = "Actor",
            items = (1L..120L).map(::item),
        )
        assertEquals("Actor (120)", personRowTitle(largeGroup))
    }

    @Test
    fun personReturningGroupIndexMatchesTitleRowCardKey() {
        val acting = PersonCreditGroup("acting", "Actor", listOf(item(1), item(2)))
        val directing = PersonCreditGroup("directing", "Regizor", listOf(item(3), item(4), item(5)))
        val groups = listOf(acting, directing)

        assertEquals(0, personReturningGroupIndex(groups, "Actor (2)|movie:2"))
        assertEquals(1, personReturningGroupIndex(groups, "Regizor (3)|movie:4"))
        assertNull(personReturningGroupIndex(groups, "Scenarist (1)|movie:9"))
        assertNull(personReturningGroupIndex(groups, null))
    }
}
