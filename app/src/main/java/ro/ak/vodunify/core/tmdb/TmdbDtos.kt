package ro.ak.vodunify.core.tmdb

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * DTO-uri TMDb (API v3). Un singur tip pentru rezultate de listă, pentru că
 * TMDb folosește aceleași câmpuri pentru filme (title) și seriale (name).
 */

@Serializable
data class TmdbPage<T>(
    val page: Int = 1,
    val results: List<T> = emptyList(),
    @SerialName("total_pages") val totalPages: Int = 1,
    @SerialName("total_results") val totalResults: Int = 0,
)

@Serializable
data class TmdbListItem(
    val id: Long,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    val popularity: Double? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null,
    val character: String? = null,
    val job: String? = null,
    val department: String? = null,
    val adult: Boolean = false,
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
    @SerialName("vote_count") val voteCount: Int? = null,
)

@Serializable
data class TmdbGenre(val id: Int, val name: String)

@Serializable
data class TmdbGenreList(val genres: List<TmdbGenre> = emptyList())

@Serializable
data class TmdbCompany(
    val id: Long,
    val name: String,
    @SerialName("logo_path") val logoPath: String? = null,
    @SerialName("origin_country") val originCountry: String? = null,
)

@Serializable
data class TmdbCredits(
    val cast: List<TmdbCast> = emptyList(),
    val crew: List<TmdbCrew> = emptyList(),
)

@Serializable
data class TmdbCast(
    val id: Long,
    val name: String,
    val character: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    val order: Int = 999,
)

@Serializable
data class TmdbCrew(
    val id: Long,
    val name: String,
    val job: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
)

@Serializable
data class TmdbProvider(
    @SerialName("provider_id") val providerId: Int,
    @SerialName("provider_name") val providerName: String,
    @SerialName("logo_path") val logoPath: String? = null,
    @SerialName("display_priority") val displayPriority: Int = 999,
    @SerialName("display_priorities") val displayPriorities: Map<String, Int> = emptyMap(),
)

@Serializable
data class TmdbProviderList(val results: List<TmdbProvider> = emptyList())

@Serializable
data class TmdbRegionProviders(
    val link: String? = null,
    val flatrate: List<TmdbProvider> = emptyList(),
    val free: List<TmdbProvider> = emptyList(),
    val ads: List<TmdbProvider> = emptyList(),
    val rent: List<TmdbProvider> = emptyList(),
    val buy: List<TmdbProvider> = emptyList(),
)

@Serializable
data class TmdbWatchProviders(val results: Map<String, TmdbRegionProviders> = emptyMap())

@Serializable
data class TmdbExternalIds(
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("tvdb_id") val tvdbId: Long? = null,
)

@Serializable
data class TmdbVideo(
    val key: String,
    val site: String,
    val type: String,
    val official: Boolean = false,
    val name: String? = null,
)

@Serializable
data class TmdbCollectionRef(
    val id: Long,
    val name: String,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
)

@Serializable
data class TmdbCollectionDetails(
    val id: Long,
    val name: String,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val parts: List<TmdbListItem> = emptyList(),
)

@Serializable
data class TmdbVideoList(val results: List<TmdbVideo> = emptyList())

@Serializable
data class TmdbImage(
    @SerialName("file_path") val filePath: String,
    @SerialName("iso_639_1") val language: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
data class TmdbImageList(val logos: List<TmdbImage> = emptyList())

@Serializable
data class TmdbSpokenLanguage(
    @SerialName("iso_639_1") val code: String = "",
    @SerialName("english_name") val englishName: String = "",
    val name: String = "",
)

@Serializable
data class TmdbKeyword(
    val id: Long = 0,
    val name: String = "",
)

@Serializable
data class TmdbKeywordsEnvelope(
    val keywords: List<TmdbKeyword> = emptyList(),
    val results: List<TmdbKeyword> = emptyList(),
)

@Serializable
data class TmdbPersonExternalIds(
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("wikidata_id") val wikidataId: String? = null,
)

@Serializable
data class TmdbPersonImageList(
    val profiles: List<TmdbImage> = emptyList(),
)

@Serializable
data class TmdbTaggedImage(
    @SerialName("file_path") val filePath: String,
    val width: Int = 0,
    val height: Int = 0,
    val media: TmdbListItem? = null,
)

@Serializable
data class TmdbTaggedImagePage(
    val results: List<TmdbTaggedImage> = emptyList(),
)

@Serializable
data class TmdbEpisodeCredits(
    val cast: List<TmdbCast> = emptyList(),
    val crew: List<TmdbCrew> = emptyList(),
    @SerialName("guest_stars") val guestStars: List<TmdbCast> = emptyList(),
)

@Serializable
data class TmdbEpisodeImages(
    val stills: List<TmdbImage> = emptyList(),
)

@Serializable
data class TmdbEpisodeDetails(
    val id: Long,
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("still_path") val stillPath: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    val runtime: Int? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    @SerialName("production_code") val productionCode: String? = null,
    val crew: List<TmdbCrew> = emptyList(),
    @SerialName("guest_stars") val guestStars: List<TmdbCast> = emptyList(),
    val credits: TmdbEpisodeCredits? = null,
    @SerialName("external_ids") val externalIds: TmdbExternalIds? = null,
    val images: TmdbEpisodeImages? = null,
)

@Serializable
data class TmdbSeasonSummary(
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    @SerialName("episode_count") val episodeCount: Int = 0,
    @SerialName("air_date") val airDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
)

@Serializable
data class TmdbEpisodeRef(
    @SerialName("season_number") val seasonNumber: Int,
    @SerialName("episode_number") val episodeNumber: Int,
    val name: String? = null,
    @SerialName("air_date") val airDate: String? = null,
)

/** Detalii film sau serial (append_to_response=credits,watch/providers,recommendations,external_ids,videos). */
@Serializable
data class TmdbTitleDetails(
    val id: Long,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
    @SerialName("production_countries") val productionCountries: List<TmdbTitleCountry> = emptyList(),
    val overview: String? = null,
    val tagline: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("last_air_date") val lastAirDate: String? = null,
    val runtime: Int? = null,
    @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
    @SerialName("number_of_seasons") val numberOfSeasons: Int? = null,
    @SerialName("number_of_episodes") val numberOfEpisodes: Int? = null,
    val status: String? = null,
    val type: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    val genres: List<TmdbGenre> = emptyList(),
    @SerialName("production_companies") val productionCompanies: List<TmdbCompany> = emptyList(),
    val networks: List<TmdbCompany> = emptyList(),
    val seasons: List<TmdbSeasonSummary> = emptyList(),
    @SerialName("next_episode_to_air") val nextEpisodeToAir: TmdbEpisodeRef? = null,
    @SerialName("last_episode_to_air") val lastEpisodeToAir: TmdbEpisodeRef? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("external_ids") val externalIds: TmdbExternalIds? = null,
    @SerialName("created_by") val createdBy: List<TmdbCreator> = emptyList(),
    val credits: TmdbCredits? = null,
    @SerialName("aggregate_credits") val aggregateCredits: TmdbCredits? = null,
    @SerialName("watch/providers") val watchProviders: TmdbWatchProviders? = null,
    val recommendations: TmdbPage<TmdbListItem>? = null,
    val videos: TmdbVideoList? = null,
    val images: TmdbImageList? = null,
    @SerialName("belongs_to_collection") val belongsToCollection: TmdbCollectionRef? = null,
    val budget: Long? = null,
    val revenue: Long? = null,
    @SerialName("spoken_languages") val spokenLanguages: List<TmdbSpokenLanguage> = emptyList(),
    val keywords: TmdbKeywordsEnvelope? = null,
)

@Serializable
data class TmdbCreator(
    val id: Long,
    val name: String,
    @SerialName("profile_path") val profilePath: String? = null,
)

@Serializable
data class TmdbTitleCountry(@SerialName("iso_3166_1") val code: String = "")

@Serializable
data class TmdbEpisode(
    val id: Long,
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("still_path") val stillPath: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    val runtime: Int? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
)

@Serializable
data class TmdbSeasonDetails(
    val id: Long? = null,
    @SerialName("season_number") val seasonNumber: Int,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    val episodes: List<TmdbEpisode> = emptyList(),
)

@Serializable
data class TmdbCombinedCredits(
    val cast: List<TmdbListItem> = emptyList(),
    val crew: List<TmdbListItem> = emptyList(),
)

@Serializable
data class TmdbPersonDetails(
    val id: Long,
    val name: String,
    val biography: String? = null,
    val birthday: String? = null,
    val deathday: String? = null,
    @SerialName("place_of_birth") val placeOfBirth: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null,
    @SerialName("combined_credits") val combinedCredits: TmdbCombinedCredits? = null,
    @SerialName("also_known_as") val alsoKnownAs: List<String> = emptyList(),
    @SerialName("external_ids") val externalIds: TmdbPersonExternalIds? = null,
    val images: TmdbPersonImageList? = null,
)

@Serializable
data class TmdbStudioDetails(
    val id: Long,
    val name: String,
    val description: String? = null,
    val headquarters: String? = null,
    val homepage: String? = null,
    @SerialName("logo_path") val logoPath: String? = null,
    @SerialName("origin_country") val originCountry: String? = null,
)

@Serializable
data class TmdbFindResult(
    @SerialName("movie_results") val movieResults: List<TmdbListItem> = emptyList(),
    @SerialName("tv_results") val tvResults: List<TmdbListItem> = emptyList(),
)
