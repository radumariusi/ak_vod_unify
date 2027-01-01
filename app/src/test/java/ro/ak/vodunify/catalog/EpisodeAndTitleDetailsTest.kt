package ro.ak.vodunify.catalog

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ro.ak.vodunify.core.calendar.omdb.OmdbClient
import ro.ak.vodunify.core.calendar.omdb.OmdbResponse
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.catalog.mapEpisodeDetails
import ro.ak.vodunify.core.catalog.mapKeywords
import ro.ak.vodunify.core.catalog.mapProductionCountries
import ro.ak.vodunify.core.catalog.mapSpokenLanguages
import ro.ak.vodunify.core.tmdb.TmdbEpisodeDetails
import ro.ak.vodunify.core.tmdb.TmdbTitleDetails
import ro.ak.vodunify.ui.details.formatMoneyShort
import ro.ak.vodunify.ui.details.formatVotesCompact
import ro.ak.vodunify.ui.details.formatYearRange
import ro.ak.vodunify.ui.details.metaLine
import ro.ak.vodunify.ui.person.formatPhotoCaption
import ro.ak.vodunify.ui.person.loopRealIndex
import ro.ak.vodunify.ui.person.startVirtualIndex
import ro.ak.vodunify.core.catalog.PersonPhoto

class EpisodeAndTitleDetailsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesTitleExtendedFieldsAndMetaLine() {
        val raw = """
            {
              "id": 1396,
              "name": "Breaking Bad",
              "first_air_date": "2008-01-20",
              "last_air_date": "2013-09-29",
              "status": "Ended",
              "number_of_seasons": 5,
              "number_of_episodes": 62,
              "budget": 0,
              "revenue": 0,
              "production_countries": [{"iso_3166_1": "US"}],
              "spoken_languages": [{"iso_639_1": "en", "english_name": "English", "name": "English"}],
              "keywords": {"results": [{"id": 1, "name": "chemistry"}, {"id": 2, "name": "desert"}, {"id": 3, "name": "chemistry"}]}
            }
        """.trimIndent()
        val dto = json.decodeFromString(TmdbTitleDetails.serializer(), raw)
        assertEquals(listOf("chemistry", "desert"), mapKeywords(dto))
        assertEquals(1, mapProductionCountries(dto).size)
        assertEquals(1, mapSpokenLanguages(dto).size)

        val details = TitleDetails(
            item = CatalogItem(1396, TitleKind.TV, "Breaking Bad", 2008, "", null, null, 8.9),
            originalTitle = null,
            tagline = null,
            genres = emptyList(),
            runtimeMinutes = 47,
            seasonCount = 5,
            episodeCount = 62,
            status = "Ended",
            voteCount = 14000,
            cast = emptyList(),
            crew = emptyList(),
            studios = emptyList(),
            seasons = emptyList(),
            availability = emptyList(),
            recommendations = emptyList(),
            imdbId = "tt0903747",
            trailerYoutubeKey = null,
            nextEpisode = null,
            releaseDate = "2008-01-20",
            lastAirDate = "2013-09-29",
        )
        assertEquals("2008–2013 · Serial · 47m · 5 sezoane · 62 ep. · Încheiat", metaLine(details))
        assertEquals("2022–prezent", formatYearRange("2022-04-01", "2024-05-01", "Returning Series"))
        assertEquals("$93M", formatMoneyShort(93_000_000L))
        assertEquals("$1.12B", formatMoneyShort(1_120_000_000L))
        assertNull(formatMoneyShort(0L))
        assertEquals("2,1M", formatVotesCompact(2_100_000))
        assertEquals("25k", formatVotesCompact(25_000))
    }

    @Test
    fun parsesEpisodeDetailsWithCrewGuestStarsAndStills() {
        val raw = """
            {
              "id": 62085,
              "season_number": 1,
              "episode_number": 1,
              "name": "Pilot",
              "overview": "A chemistry teacher diagnosed with cancer...",
              "still_path": "/still1.jpg",
              "air_date": "2008-01-20",
              "runtime": 58,
              "vote_average": 9.1,
              "vote_count": 320,
              "production_code": "101",
              "credits": {
                "cast": [{"id": 17419, "name": "Bryan Cranston", "character": "Walter White", "order": 0}],
                "guest_stars": [{"id": 999, "name": "Guest Actor", "character": "Doctor", "order": 1}],
                "crew": [
                  {"id": 66633, "name": "Vince Gilligan", "job": "Director"},
                  {"id": 66633, "name": "Vince Gilligan", "job": "Writer"},
                  {"id": 777, "name": "John Toll", "job": "Director of Photography"}
                ]
              },
              "external_ids": {"imdb_id": "tt0959621"},
              "images": {"stills": [{"file_path": "/still1.jpg"}, {"file_path": "/still2.jpg"}]}
            }
        """.trimIndent()
        val dto = json.decodeFromString(TmdbEpisodeDetails.serializer(), raw)
        val details = mapEpisodeDetails(dto, dto.overview.orEmpty())
        assertEquals(1, details.season)
        assertEquals(1, details.number)
        assertEquals("Pilot", details.name)
        assertEquals("tt0959621", details.imdbId)
        assertEquals(1, details.directors.size)
        assertEquals("Regie", details.directors[0].role)
        assertEquals(1, details.writers.size)
        assertEquals("Scenariu", details.writers[0].role)
        assertEquals(1, details.otherCrew.size)
        assertEquals("Imagine", details.otherCrew[0].role)
        assertEquals(1, details.guestStars.size)
        assertEquals("Doctor", details.guestStars[0].role)
        assertEquals(1, details.cast.size)
        assertEquals(2, details.stills.size)
    }

    @Test
    fun parsesOmdbEpisodeExtrasAndBoxOffice() {
        val ep = OmdbClient.parseEpisodeExtras(
            OmdbResponse(
                response = "True",
                imdbID = "tt0959621",
                imdbRating = "9.0",
                imdbVotes = "45,123",
                rated = "TV-MA",
                plot = "Full episode plot",
                director = "Vince Gilligan",
                writer = "Vince Gilligan",
                actors = "Bryan Cranston, Aaron Paul",
                released = "20 Jan 2008",
            ),
        )
        assertEquals("tt0959621", ep?.imdbId)
        assertEquals(9.0, ep?.imdbRating ?: 0.0, 0.001)
        assertEquals(45_123, ep?.imdbVotes)
        assertEquals("TV-MA", ep?.rated)
        assertEquals("Full episode plot", ep?.plot)

        val titleExtras = OmdbClient.parseExtras(
            OmdbResponse(response = "True", imdbRating = "8.9", boxOffice = "$315,544,750"),
        )
        assertEquals("$315,544,750", titleExtras?.boxOffice)
    }

    @Test
    fun galleryLoopIndexWrapsCircularlyAndStartsAtZero() {
        assertEquals(0, loopRealIndex(0, 0))
        assertEquals(0, startVirtualIndex(1))
        val start = startVirtualIndex(5)
        assertEquals(0, loopRealIndex(start, 5))
        assertEquals(4, loopRealIndex(start - 1, 5))
        assertEquals(1, loopRealIndex(start + 1, 5))
        assertEquals(0, loopRealIndex(start + 5, 5))

        assertEquals("2025 · 60 ani", formatPhotoCaption(PersonPhoto("u", "f", 2025, source = "commons"), birthYear = 1965))
        assertEquals("2014 · John Wick", formatPhotoCaption(PersonPhoto("u", "f", 2014, "John Wick", source = "tmdb_tagged"), birthYear = 1964))
        assertEquals("Portret", formatPhotoCaption(PersonPhoto("u", "f", null, "Portret", source = "tmdb"), birthYear = 1964))
    }
}
