package ro.ak.vodunify.catalog

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.ak.vodunify.core.catalog.PersonMediaEnricher
import ro.ak.vodunify.core.catalog.PersonPhoto
import ro.ak.vodunify.core.catalog.mergePersonPhotos

class PersonMediaEnricherTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun extractsYearFromMetadataFilenameAndDescriptionWithinBirthRange() {
        assertEquals(
            2024,
            PersonMediaEnricher.extractPhotoYear("2024-05-12 18:30:00", "Actor_2019.jpg", null, birthYear = 1964, currentYear = 2026),
        )
        assertEquals(
            2019,
            PersonMediaEnricher.extractPhotoYear(null, "File:Keanu_Reeves_2019.jpg", null, birthYear = 1964, currentYear = 2026),
        )
        assertEquals(
            2003,
            PersonMediaEnricher.extractPhotoYear(null, "File:Portrait.jpg", "<p>Taken in 2003 at premiere</p>", birthYear = 1964, currentYear = 2026),
        )
        // Anul anterior nașterii sau din viitor se ignoră
        assertNull(
            PersonMediaEnricher.extractPhotoYear("1950-01-01", "File:Old_1955.jpg", "Future 2099", birthYear = 1964, currentYear = 2026),
        )
    }

    @Test
    fun filtersNonPhotoFilesAndTinyOrUltraWideImages() {
        assertTrue(PersonMediaEnricher.isValidCommonsPhoto("File:Actor_2022.jpg", "image/jpeg", 800, 1000))
        assertFalse(PersonMediaEnricher.isValidCommonsPhoto("File:Actor_signature.png", "image/png", 800, 400))
        assertFalse(PersonMediaEnricher.isValidCommonsPhoto("File:Actor_walk_of_fame_star.jpg", "image/jpeg", 800, 800))
        assertFalse(PersonMediaEnricher.isValidCommonsPhoto("File:Actor.svg", "image/svg+xml", 800, 800))
        assertFalse(PersonMediaEnricher.isValidCommonsPhoto("File:Tiny.jpg", "image/jpeg", 200, 250))
        assertFalse(PersonMediaEnricher.isValidCommonsPhoto("File:Banner.jpg", "image/jpeg", 2000, 500))
    }

    @Test
    fun parsesCommonsResponseSortedDescendingWithMaxTwoPerYear() {
        val body = """
            {
              "query": {
                "pages": {
                  "1": {
                    "title": "File:Actor_2010.jpg",
                    "imageinfo": [{
                      "mime": "image/jpeg", "width": 800, "height": 1000,
                      "url": "https://commons/2010.jpg", "thumburl": "https://commons/2010_t.jpg",
                      "extmetadata": {"DateTimeOriginal": {"value": "2010-03-01"}}
                    }]
                  },
                  "2": {
                    "title": "File:Actor_2025_a.jpg",
                    "imageinfo": [{
                      "mime": "image/jpeg", "width": 900, "height": 1200,
                      "url": "https://commons/2025a.jpg", "thumburl": "https://commons/2025a_t.jpg",
                      "extmetadata": {"DateTimeOriginal": {"value": "2025-07-01"}}
                    }]
                  },
                  "3": {
                    "title": "File:Actor_2025_b.jpg",
                    "imageinfo": [{
                      "mime": "image/jpeg", "width": 800, "height": 1000,
                      "url": "https://commons/2025b.jpg", "thumburl": "https://commons/2025b_t.jpg",
                      "extmetadata": {"DateTimeOriginal": {"value": "2025-01-01"}}
                    }]
                  },
                  "4": {
                    "title": "File:Actor_2025_c.jpg",
                    "imageinfo": [{
                      "mime": "image/jpeg", "width": 400, "height": 500,
                      "url": "https://commons/2025c.jpg", "thumburl": "https://commons/2025c_t.jpg",
                      "extmetadata": {"DateTimeOriginal": {"value": "2025-02-01"}}
                    }]
                  },
                  "5": {
                    "title": "File:Actor_autograph_2026.jpg",
                    "imageinfo": [{
                      "mime": "image/jpeg", "width": 800, "height": 800,
                      "url": "https://commons/sig.jpg", "thumburl": "https://commons/sig_t.jpg",
                      "extmetadata": {"DateTimeOriginal": {"value": "2026-01-01"}}
                    }]
                  }
                }
              }
            }
        """.trimIndent()

        val photos = PersonMediaEnricher.parseCommonsDatedPhotos(json, body, birthYear = 1970, currentYear = 2026)
        assertEquals(3, photos.size)
        assertEquals(listOf(2025, 2025, 2010), photos.map { it.year })
    }

    @Test
    fun mergePersonPhotosOrdersRecentCommonsFirstAndFallsBackToTaggedWhenFew() {
        val commonsFew = listOf(
            PersonPhoto("https://c/2018", "https://c/2018f", 2018, source = "commons"),
            PersonPhoto("https://c/2025", "https://c/2025f", 2025, source = "commons"),
        )
        val tagged = listOf(
            PersonPhoto("https://t/2014", "https://t/2014f", 2014, "John Wick", source = "tmdb_tagged"),
            PersonPhoto("https://t/2023", "https://t/2023f", 2023, "John Wick 4", source = "tmdb_tagged"),
        )
        val profiles = listOf(
            PersonPhoto("https://p/1", "https://p/1f", null, "Portret", source = "tmdb"),
            PersonPhoto("https://c/2025", "https://c/2025f", null, "Portret", source = "tmdb"),
        )
        val merged = mergePersonPhotos(commonsFew, profiles, tagged)
        assertEquals(
            listOf("https://c/2025", "https://c/2018", "https://t/2023", "https://t/2014", "https://p/1"),
            merged.map { it.thumbUrl },
        )

        // Când avem >= 6 poze Commons datate, nu mai adăugăm cadrele tagged
        val commonsMany = (2020..2025).map { y -> PersonPhoto("https://c/$y", "https://c/${y}f", y, source = "commons") }
        val mergedMany = mergePersonPhotos(commonsMany, listOf(PersonPhoto("https://p/1", "https://p/1f", null, source = "tmdb")), tagged)
        assertEquals(2025, mergedMany.first().year)
        assertEquals(7, mergedMany.size)
        assertTrue(mergedMany.none { it.source == "tmdb_tagged" })
    }
}
