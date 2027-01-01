package ro.ak.vodunify.core.catalog

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import ro.ak.vodunify.core.net.readResponse
import java.net.URLEncoder
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Îmbogățește profilul unei persoane cu date din Wikidata (înălțime, cetățenie, premii)
 * și fotografii datate pe ani din Wikimedia Commons (cele mai recente primele).
 */
@Singleton
class PersonMediaEnricher @Inject constructor(
    private val http: OkHttpClient,
    private val json: Json,
) {
    private val cache = ConcurrentHashMap<Long, PersonEnrichment>()

    suspend fun enrich(person: PersonDetails): PersonEnrichment = withContext(Dispatchers.IO) {
        cache[person.id]?.let { return@withContext it }
        val birthYear = person.birthday?.take(4)?.toIntOrNull()
        val result = try {
            val qid = person.wikidataId?.takeIf { it.startsWith("Q") }
                ?: searchWikidataEntity(person.name)
            if (qid == null) {
                PersonEnrichment()
            } else {
                val claimsBody = httpGet("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$qid&props=claims&format=json")
                val parsedClaims = claimsBody?.let { parseWikidataPersonClaims(json, it, qid) }
                if (parsedClaims == null) {
                    PersonEnrichment()
                } else {
                    val labelIds = (parsedClaims.citizenshipIds + parsedClaims.awardIds).distinct()
                    val labels = if (labelIds.isNotEmpty()) {
                        val idsParam = labelIds.joinToString("|")
                        val labelsBody = httpGet("https://www.wikidata.org/w/api.php?action=wbgetentities&ids=$idsParam&props=labels&languages=ro|en&format=json")
                        labelsBody?.let { parseWikidataLabels(json, it) }.orEmpty()
                    } else {
                        emptyMap()
                    }
                    val nationality = parsedClaims.citizenshipIds.mapNotNull { labels[it] }.distinct().take(2).joinToString(", ").takeIf { it.isNotBlank() }
                    val awards = parsedClaims.awardIds.mapNotNull { labels[it] }.distinct().take(10)
                    val datedPhotos = parsedClaims.commonsCategory?.takeIf { it.isNotBlank() }?.let { category ->
                        fetchCommonsDatedPhotos(category, birthYear)
                    }.orEmpty()
                    PersonEnrichment(
                        heightCm = parsedClaims.heightCm,
                        nationality = nationality,
                        awards = awards,
                        datedPhotos = datedPhotos,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            PersonEnrichment()
        }
        cache[person.id] = result
        result
    }

    private suspend fun searchWikidataEntity(name: String): String? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val body = httpGet("https://www.wikidata.org/w/api.php?action=wbsearchentities&search=$encoded&language=en&format=json&limit=3")
            ?: return null
        return parseWikidataPersonSearchId(json, body, clean)
    }

    private suspend fun fetchCommonsDatedPhotos(category: String, birthYear: Int?): List<PersonPhoto> {
        val normalized = category.trim().removePrefix("Category:").replace(' ', '_')
        if (normalized.isBlank()) return emptyList()
        val encoded = URLEncoder.encode("Category:$normalized", "UTF-8")
        val url = "https://commons.wikimedia.org/w/api.php?action=query&generator=categorymembers" +
            "&gcmtitle=$encoded&gcmtype=file&gcmlimit=50&prop=imageinfo" +
            "&iiprop=url|extmetadata|size|mime&iiurlwidth=600&format=json"
        val body = httpGet(url) ?: return emptyList()
        return parseCommonsDatedPhotos(json, body, birthYear, LocalDate.now().year)
    }

    private suspend fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(req).readResponse { response ->
            if (!response.isSuccessful) null else response.body?.string()
        }
    }.getOrNull()

    companion object {
        const val USER_AGENT = "AK-VOD-Unify/1.0 (https://github.com/radumariusi/ak_vod_unify)"
        private const val MAX_COMMONS_PHOTOS = 24
        private const val MAX_PER_YEAR = 2

        private val EXCLUDED_FILENAME_TOKENS = listOf(
            "signature", "autograph", "logo", "walk_of_fame", "walk of fame",
            "grave", "plaque", "handprint", "footprint", "monument",
            "statue", "poster", "book", "cover", "wax_figure", "wax figure",
            "caricature", "drawing", "painting", "diagram", "map", "chart",
        )
        private val ALLOWED_MIMES = setOf("image/jpeg", "image/png", "image/webp")
        private val ROLE_KEYWORDS = listOf("actor", "actress", "director", "filmmaker", "producer", "screenwriter", "comedian", "entertainer")
        private val YEAR_REGEX = Regex("""(?<!\d)(19\d{2}|20\d{2})(?!\d)""")
        private val HTML_TAG_REGEX = Regex("<[^>]*>")

        internal data class ParsedWikidataPerson(
            val commonsCategory: String? = null,
            val heightCm: Int? = null,
            val citizenshipIds: List<String> = emptyList(),
            val awardIds: List<String> = emptyList(),
        )

        internal fun parseWikidataPersonSearchId(json: Json, body: String, expectedName: String): String? = runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val results = root["search"]?.jsonArray ?: return null
            results.firstNotNullOfOrNull { item ->
                val obj = item.jsonObject
                val label = obj["label"]?.jsonPrimitive?.content.orEmpty()
                val desc = obj["description"]?.jsonPrimitive?.content.orEmpty().lowercase(Locale.US)
                val id = obj["id"]?.jsonPrimitive?.content ?: return@firstNotNullOfOrNull null
                val nameMatch = label.equals(expectedName, ignoreCase = true) ||
                    expectedName.lowercase(Locale.US) in label.lowercase(Locale.US)
                val roleMatch = ROLE_KEYWORDS.any { it in desc }
                if (nameMatch && roleMatch) id else null
            }
        }.getOrNull()

        internal fun parseWikidataPersonClaims(json: Json, body: String, qid: String): ParsedWikidataPerson? = runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val claims = root["entities"]?.jsonObject?.get(qid)?.jsonObject?.get("claims")?.jsonObject
                ?: return ParsedWikidataPerson()

            fun firstStringClaim(prop: String): String? =
                claims[prop]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("mainsnak")?.jsonObject
                    ?.get("datavalue")?.jsonObject
                    ?.get("value")?.jsonPrimitive?.content

            fun entityIds(prop: String, limit: Int): List<String> =
                claims[prop]?.jsonArray.orEmpty().mapNotNull { entry ->
                    entry.jsonObject["mainsnak"]?.jsonObject
                        ?.get("datavalue")?.jsonObject
                        ?.get("value")?.jsonObject
                        ?.get("id")?.jsonPrimitive?.content
                }.distinct().take(limit)

            val heightCm = parseHeightCm(claims["P2048"]?.jsonArray)
            ParsedWikidataPerson(
                commonsCategory = firstStringClaim("P373")?.trim()?.takeIf { it.isNotBlank() },
                heightCm = heightCm,
                citizenshipIds = entityIds("P27", 2),
                awardIds = entityIds("P166", 10),
            )
        }.getOrNull()

        private fun parseHeightCm(claimArray: JsonArray?): Int? {
            val valueObj = claimArray?.firstOrNull()?.jsonObject
                ?.get("mainsnak")?.jsonObject
                ?.get("datavalue")?.jsonObject
                ?.get("value")?.jsonObject ?: return null
            val amountStr = valueObj["amount"]?.jsonPrimitive?.content?.removePrefix("+") ?: return null
            val amount = amountStr.toDoubleOrNull() ?: return null
            val unit = valueObj["unit"]?.jsonPrimitive?.content.orEmpty()
            val cm = when {
                unit.endsWith("Q11573") -> amount * 100.0 // metri -> cm
                unit.endsWith("Q174728") -> amount // centimetri
                unit.endsWith("Q218593") -> amount * 2.54 // inchi -> cm
                unit.endsWith("Q3710") -> amount * 30.48 // feet -> cm
                amount in 1.0..2.3 -> amount * 100.0
                else -> amount
            }
            return cm.roundToInt().takeIf { it in 100..230 }
        }

        internal fun parseWikidataLabels(json: Json, body: String): Map<String, String> = runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val entities = root["entities"]?.jsonObject ?: return emptyMap()
            buildMap {
                for ((id, raw) in entities) {
                    val labels = (raw as? JsonObject)?.get("labels")?.jsonObject ?: continue
                    val text = labels["ro"]?.jsonObject?.get("value")?.jsonPrimitive?.content
                        ?: labels["en"]?.jsonObject?.get("value")?.jsonPrimitive?.content
                    if (!text.isNullOrBlank()) put(id, text.replaceFirstChar { it.uppercase() })
                }
            }
        }.getOrDefault(emptyMap())

        internal fun isValidCommonsPhoto(title: String, mime: String?, width: Int, height: Int): Boolean {
            if (mime == null || mime.lowercase(Locale.US) !in ALLOWED_MIMES) return false
            if (width < 300 || height < 300) return false
            if (width.toFloat() / height.toFloat() > 1.85f) return false
            val lower = title.lowercase(Locale.US)
            return EXCLUDED_FILENAME_TOKENS.none { it in lower }
        }

        internal fun extractPhotoYear(
            dateTimeOriginal: String?,
            fileName: String?,
            description: String?,
            birthYear: Int?,
            currentYear: Int = LocalDate.now().year,
        ): Int? {
            val minYear = maxOf(1920, birthYear ?: 1920)
            fun findValid(text: String?): Int? {
                val clean = text?.replace(HTML_TAG_REGEX, " ") ?: return null
                return YEAR_REGEX.findAll(clean)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                    .firstOrNull { it in minYear..currentYear }
            }
            return findValid(dateTimeOriginal)
                ?: findValid(fileName)
                ?: findValid(description)
        }

        internal fun parseCommonsDatedPhotos(
            json: Json,
            body: String,
            birthYear: Int?,
            currentYear: Int = LocalDate.now().year,
        ): List<PersonPhoto> = runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val pages = root["query"]?.jsonObject?.get("pages")?.jsonObject ?: return emptyList()
            data class Candidate(val photo: PersonPhoto, val width: Int, val height: Int) {
                val aspectPenalty: Float get() = abs((width.toFloat() / height.toFloat()) - 0.78f)
                val area: Int get() = width * height
            }

            val candidates = pages.values.mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val title = obj["title"]?.jsonPrimitive?.content.orEmpty()
                val info = obj["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@mapNotNull null
                val mime = info["mime"]?.jsonPrimitive?.content
                val width = info["width"]?.jsonPrimitive?.intOrNull ?: 0
                val height = info["height"]?.jsonPrimitive?.intOrNull ?: 0
                if (!isValidCommonsPhoto(title, mime, width, height)) return@mapNotNull null
                val ext = info["extmetadata"]?.jsonObject
                val dateOriginal = ext?.get("DateTimeOriginal")?.jsonObject?.get("value")?.jsonPrimitive?.content
                val desc = ext?.get("ImageDescription")?.jsonObject?.get("value")?.jsonPrimitive?.content
                val year = extractPhotoYear(dateOriginal, title, desc, birthYear, currentYear) ?: return@mapNotNull null
                val thumbUrl = info["thumburl"]?.jsonPrimitive?.content ?: info["url"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val fullUrl = info["url"]?.jsonPrimitive?.content ?: thumbUrl
                Candidate(
                    photo = PersonPhoto(
                        thumbUrl = thumbUrl,
                        fullUrl = fullUrl,
                        year = year,
                        caption = "Wikimedia Commons",
                        source = "commons",
                    ),
                    width = width,
                    height = height,
                )
            }

            candidates
                .groupBy { it.photo.year!! }
                .toSortedMap(compareByDescending { it })
                .values
                .flatMap { list ->
                    list.sortedWith(compareBy<Candidate> { it.aspectPenalty }.thenByDescending { it.area })
                        .take(MAX_PER_YEAR)
                }
                .map { it.photo }
                .take(MAX_COMMONS_PHOTOS)
        }.getOrDefault(emptyList())
    }
}

/**
 * Combină pozele datate din Wikimedia Commons (cele mai recente primele), cadrele datate din filme/seriale
 * (doar dacă actorul are < 6 poze Commons) și portretele HD din TMDb. Elimină duplicatele după URL.
 */
fun mergePersonPhotos(
    commonsDated: List<PersonPhoto>,
    tmdbProfiles: List<PersonPhoto>,
    tmdbTagged: List<PersonPhoto> = emptyList(),
): List<PersonPhoto> {
    val datedCommons = commonsDated.sortedByDescending { it.year ?: Int.MIN_VALUE }
    val combined = buildList {
        addAll(datedCommons)
        if (datedCommons.size < 6) {
            addAll(tmdbTagged.sortedByDescending { it.year ?: Int.MIN_VALUE })
        }
        addAll(tmdbProfiles)
    }
    return combined.distinctBy { it.thumbUrl }
}
