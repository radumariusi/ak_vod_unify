package ro.ak.vodunify.core.catalog

import ro.ak.vodunify.core.playback.StreamingService
import ro.ak.vodunify.core.prefs.ContentLanguage
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbCompany
import ro.ak.vodunify.core.tmdb.TmdbImage
import ro.ak.vodunify.core.tmdb.TmdbImages
import ro.ak.vodunify.core.tmdb.TmdbListItem
import ro.ak.vodunify.core.tmdb.TmdbProvider
import ro.ak.vodunify.core.tmdb.TmdbRegionProviders
import ro.ak.vodunify.core.tmdb.TmdbTitleDetails

/** Conversii pure DTO → model de domeniu (testabile fără Android). */
object TmdbMappers {

    fun year(date: String?): Int? = date?.takeIf { it.length >= 4 }?.substring(0, 4)?.toIntOrNull()

    /** Alege titlul afișat după limba selectată. */
    fun displayTitle(translated: String?, original: String?, language: ContentLanguage): String {
        val primary = if (language == ContentLanguage.ORIGINAL) original else translated
        return primary?.takeIf { it.isNotBlank() } ?: translated ?: original ?: "Fără titlu"
    }

    private val phoneLike = Regex("""\+?\d[\d\s().\-]{8,}\d""")
    private val spamWords = Regex("""(?i)\b(toll[- ]?free|helpline|customer (care|service|support)|call (us|now)|whatsapp)\b""")

    /**
     * Descrierea, fără spam: unele fișe TMDb sunt vandalizate cu numere de telefon („Ticket+1-888-…”).
     * Acelea contează ca lipsă (null), ca să cădem pe engleză sau să nu arătăm nimic.
     */
    fun cleanOverview(text: String?): String? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val phone = phoneLike.findAll(t).any { m -> m.value.count(Char::isDigit) >= 10 }
        return if (phone || spamWords.containsMatchIn(t)) null else t
    }

    /** `fallbackKind` se folosește pentru listele care nu au `media_type` (ex. /movie/popular). */
    fun item(dto: TmdbListItem, language: ContentLanguage, fallbackKind: TitleKind? = null): CatalogItem? {
        val kind = TitleKind.fromPath(dto.mediaType) ?: fallbackKind ?: return null
        val isMovie = kind == TitleKind.MOVIE
        return CatalogItem(
            id = dto.id,
            kind = kind,
            title = displayTitle(
                if (isMovie) dto.title else dto.name,
                if (isMovie) dto.originalTitle else dto.originalName,
                language,
            ),
            year = year(if (isMovie) dto.releaseDate else dto.firstAirDate),
            overview = cleanOverview(dto.overview).orEmpty(),
            posterUrl = TmdbImages.poster(dto.posterPath),
            backdropUrl = TmdbImages.backdrop(dto.backdropPath),
            rating = dto.voteAverage?.takeIf { it > 0 },
            genreIds = dto.genreIds,
            note = dto.character ?: dto.job,
            origin = TitleOrigin(dto.originalLanguage, dto.originCountry, if (isMovie) dto.originalTitle else dto.originalName),
            voteCount = dto.voteCount,
        )
    }

    fun items(list: List<TmdbListItem>, language: ContentLanguage, fallbackKind: TitleKind? = null): List<CatalogItem> =
        list.filterNot { it.adult }.mapNotNull { item(it, language, fallbackKind) }.distinctBy { it.mediaKey }

    fun origin(details: ro.ak.vodunify.core.tmdb.TmdbTitleDetails, kind: TitleKind): TitleOrigin =
        TitleOrigin(
            details.originalLanguage,
            details.originCountry.ifEmpty { details.productionCountries.map { it.code } },
            if (kind == TitleKind.MOVIE) details.originalTitle else details.originalName,
            details.type,
        )

    fun provider(p: TmdbProvider) = ProviderInfo(p.providerId, p.providerName, TmdbImages.logo(p.logoPath))

    private fun providers(list: List<TmdbProvider>) =
        list.sortedBy { it.displayPriority }.distinctBy { it.providerId }.map(::provider)

    fun availability(market: Market, region: TmdbRegionProviders?): MarketAvailability = MarketAvailability(
        market = market,
        link = region?.link,
        flatrate = providers(region?.flatrate.orEmpty()),
        free = providers(region?.free.orEmpty() + region?.ads.orEmpty()),
        rent = providers(region?.rent.orEmpty()),
        buy = providers(region?.buy.orEmpty()),
    )

    fun withNetworkFallback(
        availability: List<MarketAvailability>,
        networks: List<TmdbCompany>,
    ): List<MarketAvailability> {
        if (networks.isEmpty()) return availability
        return availability.map { m ->
            if (m.flatrate.isNotEmpty() || m.free.isNotEmpty()) return@map m
            val inferred = networks.mapNotNull { net ->
                val service = StreamingService.fromNetwork(net.id, m.market) ?: return@mapNotNull null
                val providerId = service.tmdbProviderIds.firstOrNull() ?: return@mapNotNull null
                service to ProviderInfo(providerId, service.displayName, TmdbImages.logo(net.logoPath))
            }.distinctBy { it.first }.map { it.second }
            if (inferred.isEmpty()) m else m.copy(flatrate = inferred)
        }
    }

    /** Disponibilitatea în RO și în US (fiecare serviciu se verifică apoi în biblioteca lui). */
    fun availabilityFor(details: TmdbTitleDetails): List<MarketAvailability> {
        val results = details.watchProviders?.results.orEmpty()
        val base = Market.entries.map { availability(it, results[it.code]) }
        return withNetworkFallback(base, details.networks)
    }

    /**
     * Sigla titlului (ca în AK VOD Hub): întâi în limba aleasă, apoi engleză, apoi fără text / alte limbi,
     * cea mai votată. Doar PNG: SVG-urile nu se pot desena fără decodor separat.
     */
    fun logoPath(logos: List<TmdbImage>, language: String): String? = logos
        .filter { it.filePath.endsWith(".png", ignoreCase = true) }
        .sortedWith(
            compareBy<TmdbImage>(
                {
                    when (it.language) {
                        language -> 0
                        "en" -> 1
                        null -> 2
                        else -> 3
                    }
                },
                { -(it.voteAverage ?: 0.0) },
            ),
        )
        .firstOrNull()?.filePath

    /**
     * Serviciile principale dintr-o piață, după prioritatea TMDb pentru regiune.
     * Variantele „with Ads” / „Amazon Channel” sunt eliminate ca să nu dubleze rândurile.
     */
    fun topProviders(all: List<TmdbProvider>, market: Market, count: Int): List<ProviderInfo> = all
        .filterNot { p ->
            val n = p.providerName.lowercase()
            "with ads" in n || "channel" in n || "standard" in n || "basic" in n
        }
        .sortedBy { it.displayPriorities[market.code] ?: (1000 + it.displayPriority) }
        .distinctBy { it.providerName.lowercase() }
        .take(count)
        .map(::provider)

    /** Amestecă două liste (ex. filme + seriale pe același serviciu). */
    fun <T> interleave(a: List<T>, b: List<T>): List<T> {
        val out = ArrayList<T>(a.size + b.size)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            if (i < a.size) out += a[i]
            if (i < b.size) out += b[i]
        }
        return out
    }
}
