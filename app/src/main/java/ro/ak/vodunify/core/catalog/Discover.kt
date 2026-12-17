package ro.ak.vodunify.core.catalog

import ro.ak.vodunify.core.prefs.Market
import java.time.LocalDate

/** Ordinea rezultatelor în Descoperă. */
enum class DiscoverSort(val label: String) {
    POPULAR("Cele mai populare"),
    TOP_RATED("Cele mai bine notate"),
    NEWEST("Cele mai noi"),
    MOST_VOTED("Cele mai votate"),
}

/** Perioada de lansare: un an anume, un deceniu sau oricând. */
data class DiscoverPeriod(val label: String, val from: LocalDate?, val to: LocalDate?) {
    companion object {
        val ANY = DiscoverPeriod("Oricând", null, null)

        fun options(today: LocalDate = LocalDate.now()): List<DiscoverPeriod> = buildList {
            add(ANY)
            add(DiscoverPeriod("Ultimele 3 luni", today.minusMonths(3), today))
            val year = today.year
            (year downTo year - 9).forEach { y -> add(DiscoverPeriod("$y", LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31))) }
            listOf(2010, 2000, 1990, 1980, 1970).forEach { d ->
                add(DiscoverPeriod("Anii $d", LocalDate.of(d, 1, 1), LocalDate.of(d + 9, 12, 31)))
            }
            add(DiscoverPeriod("Înainte de 1970", null, LocalDate.of(1969, 12, 31)))
        }
    }
}

/** Serviciul de streaming filtrat, în biblioteca (piața) în care îl folosești. */
data class DiscoverService(
    val name: String,
    val providerIds: Set<Int>,
    val market: Market,
    val owned: Boolean,
    val serviceId: String? = null,
) {
    val label: String get() = "$name (${market.code})"
}

data class DiscoverFilters(
    val sort: DiscoverSort = DiscoverSort.POPULAR,
    val genreId: Int? = null,
    val period: DiscoverPeriod = DiscoverPeriod.ANY,
    val service: DiscoverService? = null,
    val minRating: Int? = null,
    val minVotes: Int? = null,
    /** Țara de origine (ISO, ex. „US”, „KR”). */
    val country: String? = null,
    /** Limba originală (ISO 639-1, ex. „en”, „ko”). */
    val language: String? = null,
)

/** Alias pentru compatibilitate cu specificațiile de mapare genuri. */
typealias CatalogKind = TitleKind

/** Rezultatul rezolvării unui gen TMDb pentru un tip de titlu (`movie` sau `tv`). */
data class ResolvedGenreFilter(
    val withGenres: String? = null,
    val withKeywords: String? = null,
    val supported: Boolean = true,
)

/**
 * Resolver determinist pe ID-uri TMDb pentru diferențele oficiale dintre genurile `/discover/movie` și `/discover/tv`.
 */
object DiscoverGenreResolver {
    private val tvOnlyGenreIds = setOf(10763, 10764, 10766, 10767)

    fun resolveForKind(
        kind: TitleKind,
        rawGenreId: Int?,
        knownGenres: Map<TitleKind, List<Genre>> = emptyMap(),
    ): ResolvedGenreFilter = resolve(genreId = rawGenreId, targetKind = kind, knownGenres = knownGenres)

    fun resolve(
        genreId: Int?,
        targetKind: TitleKind,
        knownGenres: Map<TitleKind, List<Genre>> = emptyMap(),
    ): ResolvedGenreFilter {
        if (genreId == null) return ResolvedGenreFilter(withGenres = null, withKeywords = null, supported = true)
        return when (targetKind) {
            TitleKind.MOVIE -> when (genreId) {
                878 -> ResolvedGenreFilter(withGenres = "878")
                14 -> ResolvedGenreFilter(withGenres = "14")
                10765 -> ResolvedGenreFilter(withGenres = "878|14")
                28 -> ResolvedGenreFilter(withGenres = "28")
                12 -> ResolvedGenreFilter(withGenres = "12")
                10759 -> ResolvedGenreFilter(withGenres = "28|12")
                10752, 10768 -> ResolvedGenreFilter(withGenres = "10752")
                10751, 10762 -> ResolvedGenreFilter(withGenres = "10751")
                10749, 27, 53, 36, 10402 -> ResolvedGenreFilter(withGenres = genreId.toString())
                in tvOnlyGenreIds -> ResolvedGenreFilter(supported = false)
                else -> {
                    val movieGenres = knownGenres[TitleKind.MOVIE].orEmpty()
                    val tvGenres = knownGenres[TitleKind.TV].orEmpty()
                    val tvOnlyFromLists = movieGenres.isNotEmpty() &&
                        tvGenres.any { it.id == genreId } &&
                        movieGenres.none { it.id == genreId }
                    if (tvOnlyFromLists) {
                        ResolvedGenreFilter(supported = false)
                    } else {
                        ResolvedGenreFilter(withGenres = genreId.toString(), supported = true)
                    }
                }
            }
            TitleKind.TV -> when (genreId) {
                878, 14, 10765 -> ResolvedGenreFilter(withGenres = "10765")
                28, 12, 10759 -> ResolvedGenreFilter(withGenres = "10759")
                10752, 10768 -> ResolvedGenreFilter(withGenres = "10768")
                10751 -> ResolvedGenreFilter(withGenres = "10751|10762")
                10762 -> ResolvedGenreFilter(withGenres = "10762")
                10749 -> ResolvedGenreFilter(withGenres = null, withKeywords = "9840")
                27 -> ResolvedGenreFilter(withGenres = null, withKeywords = "315058|12339")
                53 -> ResolvedGenreFilter(withGenres = null, withKeywords = "316362|9748")
                36 -> ResolvedGenreFilter(withGenres = null, withKeywords = "12377")
                10402 -> ResolvedGenreFilter(withGenres = null, withKeywords = "6029")
                else -> ResolvedGenreFilter(withGenres = genreId.toString(), supported = true)
            }
        }
    }

    fun equivalentIds(genreId: Int, @Suppress("UNUSED_PARAMETER") targetKind: TitleKind? = null): Set<Int> = when (genreId) {
        878 -> setOf(878, 10765)
        14 -> setOf(14, 10765)
        10765 -> setOf(10765, 878, 14)
        28 -> setOf(28, 10759)
        12 -> setOf(12, 10759)
        10759 -> setOf(10759, 28, 12)
        10752 -> setOf(10752, 10768)
        10768 -> setOf(10768, 10752)
        10751 -> setOf(10751, 10762)
        10762 -> setOf(10762, 10751)
        else -> setOf(genreId)
    }

    fun matchesItem(genreId: Int?, itemGenreIds: List<Int>?, itemKind: TitleKind? = null): Boolean =
        genreId == null || (itemGenreIds != null && equivalentIds(genreId, itemKind).any { it in itemGenreIds })

    fun matchesGenre(selectedGenreId: Int?, itemGenreIds: List<Int>?, kind: TitleKind? = null): Boolean =
        matchesItem(selectedGenreId, itemGenreIds, kind)
}

/** Construiește parametrii /discover din filtre (pur, testabil). */
object DiscoverQuery {
    val minVotesOptions: List<Int?> = listOf(null, 100, 500, 1000, 5000)

    fun params(
        f: DiscoverFilters,
        page: Int,
        apiLanguage: String,
        today: LocalDate = LocalDate.now(),
        targetKind: TitleKind = TitleKind.MOVIE,
        genreIdOverride: Int? = f.genreId,
        withGenresOverride: String? = genreIdOverride?.toString(),
        withKeywordsOverride: String? = null,
    ): Map<String, String?> {
        val movie = targetKind == TitleKind.MOVIE
        val dateField = if (movie) "primary_release_date" else "first_air_date"
        val sortBy = when (f.sort) {
            DiscoverSort.POPULAR -> "popularity.desc"
            DiscoverSort.TOP_RATED -> "vote_average.desc"
            DiscoverSort.NEWEST -> "$dateField.desc"
            DiscoverSort.MOST_VOTED -> "vote_count.desc"
        }
        // Notele contează doar cu destule voturi; „Cele mai noi” nu arată ce n-a apărut încă.
        val baseMinVotes = when {
            f.sort == DiscoverSort.TOP_RATED -> 300
            f.minRating != null -> 100
            f.sort == DiscoverSort.NEWEST -> 5
            else -> 20
        }
        val minVotes = maxOf(baseMinVotes, f.minVotes ?: 0)
        val to = listOfNotNull(f.period.to, if (f.sort == DiscoverSort.NEWEST) today else null).minOrNull()
        return mapOf(
            "language" to apiLanguage,
            "sort_by" to sortBy,
            "page" to page.toString(),
            "vote_count.gte" to minVotes.toString(),
            "with_genres" to withGenresOverride,
            "with_keywords" to withKeywordsOverride,
            "$dateField.gte" to f.period.from?.toString(),
            "$dateField.lte" to to?.toString(),
            "vote_average.gte" to f.minRating?.toString(),
            "with_origin_country" to f.country,
            "with_original_language" to f.language,
            "with_watch_providers" to f.service?.providerIds?.sorted()?.joinToString("|"),
            "watch_region" to f.service?.market?.code,
            "with_watch_monetization_types" to f.service?.let { "flatrate|free|ads" },
        )
    }

    val countries: List<Pair<String?, String>> = listOf(
        null to "Oricare",
        "US" to "SUA",
        "GB" to "Marea Britanie",
        "RO" to "România",
        "KR" to "Coreea de Sud",
        "JP" to "Japonia",
        "FR" to "Franța",
        "DE" to "Germania",
        "ES" to "Spania",
        "IT" to "Italia",
        "SE" to "Suedia",
        "DK" to "Danemarca",
        "NO" to "Norvegia",
        "TR" to "Turcia",
        "IN" to "India",
        "CA" to "Canada",
        "AU" to "Australia",
        "MX" to "Mexic",
    )

    val languages: List<Pair<String?, String>> = listOf(
        null to "Oricare",
        "en" to "Engleză",
        "ro" to "Română",
        "ko" to "Coreeană",
        "ja" to "Japoneză",
        "es" to "Spaniolă",
        "fr" to "Franceză",
        "de" to "Germană",
        "it" to "Italiană",
        "tr" to "Turcă",
        "hi" to "Hindi",
        "sv" to "Suedeză",
        "da" to "Daneză",
    )
}
