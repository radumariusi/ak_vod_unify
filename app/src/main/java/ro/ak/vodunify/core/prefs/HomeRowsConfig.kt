package ro.ak.vodunify.core.prefs

import kotlinx.serialization.Serializable
import ro.ak.vodunify.core.playback.StreamingService

@Serializable
data class HomeRowsConfig(
    val order: List<String> = DEFAULT_ORDER,
    val hidden: Set<String> = emptySet(),
    val updatedAt: Long = 0L,
) {
    companion object {
        const val ROW_CONTINUE_MOVIES = "continue_movies"
        const val ROW_CONTINUE_SHOWS = "continue_shows"
        const val ROW_UP_NEXT = "up_next"
        const val ROW_BECAUSE_YOU_WATCHED = "because_you_watched"
        const val ROW_NEW_FROM_LIST = "my_list_new"
        const val ROW_SOON = "soon"
        const val ROW_POPULAR = "popular"
        const val ROW_TRENDING = "trending"

        fun serviceGroupId(serviceId: String) = "service_$serviceId"

        val DEFAULT_ORDER = listOf(
            ROW_CONTINUE_MOVIES,
            ROW_CONTINUE_SHOWS,
            ROW_UP_NEXT,
            ROW_BECAUSE_YOU_WATCHED,
            ROW_NEW_FROM_LIST,
            ROW_SOON,
            ROW_POPULAR,
            ROW_TRENDING,
        )
    }
}

data class HomeRowPrefItem(
    val id: String,
    val label: String,
    val visible: Boolean,
)

fun HomeRowsConfig.resolvedOrder(installedServices: List<StreamingService>): List<String> {
    val base = order.ifEmpty { HomeRowsConfig.DEFAULT_ORDER }
    val serviceIds = installedServices.map { HomeRowsConfig.serviceGroupId(it.id) }
    return (base + serviceIds).distinct()
}

fun HomeRowsConfig.groupForRuntimeRowId(rowId: String): String? = when {
    rowId == "p_continue_movies" -> HomeRowsConfig.ROW_CONTINUE_MOVIES
    rowId == "p_continue_shows" -> HomeRowsConfig.ROW_CONTINUE_SHOWS
    rowId == "p_up_next" -> HomeRowsConfig.ROW_UP_NEXT
    rowId == "because_1" || rowId == "because_2" || rowId.startsWith("because_") -> HomeRowsConfig.ROW_BECAUSE_YOU_WATCHED
    rowId == "p_new_movies" || rowId == "p_new_episodes" -> HomeRowsConfig.ROW_NEW_FROM_LIST
    rowId == "p_soon_movies" || rowId == "p_soon_episodes" -> HomeRowsConfig.ROW_SOON
    rowId == "movies" || rowId == "shows" -> HomeRowsConfig.ROW_POPULAR
    rowId == "trending_movies" || rowId == "trending_shows" -> HomeRowsConfig.ROW_TRENDING
    rowId.startsWith("service_") -> {
        val lastUnderscore = rowId.lastIndexOf('_')
        if (lastUnderscore > "service_".length) {
            rowId.substring(0, lastUnderscore)
        } else if (rowId.length > "service_".length) {
            rowId
        } else {
            null
        }
    }
    else -> null
}

fun HomeRowsConfig.labelForGroup(id: String, servicesById: Map<String, String>): String = when {
    id == HomeRowsConfig.ROW_CONTINUE_MOVIES -> "Continuă vizionarea · Filme"
    id == HomeRowsConfig.ROW_CONTINUE_SHOWS -> "Continuă vizionarea · Seriale"
    id == HomeRowsConfig.ROW_UP_NEXT -> "Următorul episod"
    id == HomeRowsConfig.ROW_BECAUSE_YOU_WATCHED -> "Pentru că ai văzut X"
    id == HomeRowsConfig.ROW_NEW_FROM_LIST -> "Noutăți din Lista mea"
    id == HomeRowsConfig.ROW_SOON -> "În curând"
    id == HomeRowsConfig.ROW_POPULAR -> "Populare"
    id == HomeRowsConfig.ROW_TRENDING -> "În tendințe"
    id.startsWith("service_") -> {
        val svcId = id.removePrefix("service_")
        val name = servicesById[svcId] ?: StreamingService.byId(svcId)?.displayName ?: svcId
        "Pe $name"
    }
    else -> id
}
