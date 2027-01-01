package ro.ak.vodunify.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ro.ak.vodunify.core.calendar.omdb.OmdbExtras
import ro.ak.vodunify.core.catalog.TitleDetails
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.ImdbChip
import ro.ak.vodunify.ui.components.PosterLabel
import ro.ak.vodunify.ui.components.RatingChip
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val RO_LOCALE = Locale("ro", "RO")
private val RO_FULL_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", RO_LOCALE)

internal fun formatDateRo(iso: String?): String? {
    val raw = iso?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return runCatching { RO_FULL_DATE.format(LocalDate.parse(raw)) }.getOrDefault(raw)
}

internal fun formatVotesCompact(votes: Int): String = when {
    votes >= 1_000_000 -> String.format(RO_LOCALE, "%.1fM", votes / 1_000_000.0).replace(",0M", "M")
    votes >= 1_000 -> String.format(RO_LOCALE, "%.1fk", votes / 1_000.0).replace(",0k", "k")
    else -> votes.toString()
}

internal fun formatMoneyShort(amount: Long?): String? {
    val v = amount?.takeIf { it > 0L } ?: return null
    return when {
        v >= 1_000_000_000L -> String.format(Locale.US, "$%.2fB", v / 1_000_000_000.0)
        v >= 1_000_000L -> String.format(Locale.US, "$%dM", Math.round(v / 1_000_000.0))
        v >= 1_000L -> String.format(Locale.US, "$%dk", Math.round(v / 1_000.0))
        else -> "$$v"
    }
}

internal fun translateShowStatus(status: String?): String? = when (status?.trim()) {
    "Returning Series" -> "În desfășurare"
    "Ended" -> "Încheiat"
    "Canceled" -> "Anulat"
    "In Production" -> "În producție"
    "Planned" -> "Planificat"
    "Pilot" -> "Pilot"
    "Released" -> "Lansat"
    "Post Production" -> "Post-producție"
    "Rumored" -> "Zvonit"
    null, "" -> null
    else -> status
}

internal fun translateShowType(type: String?): String? = when (type?.trim()) {
    "Scripted" -> "Serial de ficțiune"
    "Miniseries" -> "Miniserie"
    "Documentary" -> "Documentar"
    "Reality" -> "Reality"
    "Talk Show" -> "Talk show"
    "News" -> "Știri"
    "Video" -> "Video"
    null, "" -> null
    else -> type
}

internal fun formatYearRange(firstDate: String?, lastDate: String?, status: String?): String? {
    val startYear = firstDate?.take(4)?.toIntOrNull() ?: return null
    val ongoing = status == "Returning Series" || status == "In Production"
    val endYear = lastDate?.take(4)?.toIntOrNull()
    return when {
        ongoing -> "$startYear–prezent"
        endYear != null && endYear > startYear -> "$startYear–$endYear"
        else -> startYear.toString()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleMoreDetailsDialog(
    details: TitleDetails,
    omdbExtras: OmdbExtras?,
    liveOmdbExtras: OmdbExtras?,
    onDismiss: () -> Unit,
) {
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(details.item.mediaKey) { runCatching { closeFocus.requestFocus() } }

    val mergedImdbRating = liveOmdbExtras?.imdbRating ?: omdbExtras?.imdbRating
    val mergedImdbVotes = (liveOmdbExtras?.imdbVotes ?: 0).takeIf { it > 0 } ?: omdbExtras?.imdbVotes ?: 0
    val mergedRt = liveOmdbExtras?.rottenTomatoes ?: omdbExtras?.rottenTomatoes
    val mergedMc = liveOmdbExtras?.metacritic ?: omdbExtras?.metacritic
    val mergedRated = liveOmdbExtras?.rated ?: omdbExtras?.rated
    val mergedAwards = liveOmdbExtras?.awards ?: omdbExtras?.awards
    val boxOffice = formatMoneyShort(details.revenue) ?: liveOmdbExtras?.boxOffice ?: omdbExtras?.boxOffice
    val budget = formatMoneyShort(details.budget)

    val crewGroups = remember(details.crew) {
        details.crew.groupBy { it.role.orEmpty() }
            .filterKeys { it.isNotBlank() }
            .map { (role, list) -> role to list.joinToString(", ") { it.name } }
    }

    val facts = remember(details, budget, boxOffice) {
        buildList {
            formatDateRo(details.releaseDate)?.let {
                add((if (details.item.kind == TitleKind.MOVIE) "Data premierei" else "Prima difuzare") to it)
            }
            if (details.item.kind == TitleKind.TV) {
                formatDateRo(details.lastAirDate)?.let { add("Ultima difuzare" to it) }
                translateShowStatus(details.status)?.let { add("Stare" to it) }
                translateShowType(details.showType)?.let { add("Tip" to it) }
                val se = listOfNotNull(
                    details.seasonCount?.let { if (it == 1) "1 sezon" else "$it sezoane" },
                    details.episodeCount?.takeIf { it > 0 }?.let { "$it episoade" },
                ).joinToString(" · ")
                if (se.isNotBlank()) add("Sezoane / Episoade" to se)
            } else {
                translateShowStatus(details.status)?.let { add("Stare" to it) }
            }
            details.runtimeMinutes?.takeIf { it > 0 }?.let { m ->
                val label = if (m >= 60) "${m / 60}h ${m % 60}m ($m min)" else "$m min"
                add((if (details.item.kind == TitleKind.TV) "Durata episod" else "Durata") to label)
            }
            budget?.let { add("Buget" to it) }
            boxOffice?.let { add("Încasări" to it) }
            details.collectionName?.takeIf { it.isNotBlank() }?.let { add("Colecție" to it) }
            details.productionCountries.takeIf { it.isNotEmpty() }?.let { add("Țări de producție" to it.joinToString(", ")) }
            details.spokenLanguages.takeIf { it.isNotEmpty() }?.let { add("Limbi vorbite" to it.joinToString(", ")) }
            details.originalLanguage?.takeIf { it.isNotBlank() }?.let { add("Limba originală" to it) }
            details.networkNames.takeIf { it.isNotEmpty() }?.let { add("Rețele TV" to it.joinToString(", ")) }
            details.studios.takeIf { it.isNotEmpty() }?.let { list ->
                add("Studiouri" to list.take(6).joinToString(", ") { it.name })
            }
            addAll(crewGroups)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .widthIn(max = 980.dp)
                .heightIn(max = 620.dp),
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            details.item.title + (details.item.year?.let { " ($it)" } ?: ""),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        details.originalTitle?.let {
                            Text(
                                "Titlu original: $it",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        details.tagline?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                "„$it”",
                                style = MaterialTheme.typography.bodyMedium,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = onDismiss, modifier = Modifier.focusRequester(closeFocus), compact = true) {
                        Text("Închide")
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    // Evaluări și clasificări
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        details.item.rating?.takeIf { it > 0 }?.let { r ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                RatingChip(r)
                                details.voteCount?.takeIf { it > 0 }?.let { v ->
                                    Text("TMDb · ${formatVotesCompact(v)} voturi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        mergedImdbRating?.takeIf { it > 0 }?.let { r ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                ImdbChip(r)
                                if (mergedImdbVotes > 0) {
                                    Text("IMDb · ${formatVotesCompact(mergedImdbVotes)} voturi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        mergedRt?.let { PosterLabel("Rotten Tomatoes $it%") }
                        mergedMc?.let { PosterLabel("Metacritic $it") }
                        mergedRated?.let { PosterLabel(it) }
                    }

                    // Premii complete
                    mergedAwards?.takeIf { it.isNotBlank() }?.let { awards ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0x22F5C518), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                "🏆 Premii și nominalizări",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFF5C518),
                            )
                            Text(awards, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    // Descriere completă
                    if (details.item.overview.isNotBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Descriere", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(details.item.overview, style = MaterialTheme.typography.bodyMedium)
                        }
                    }

                    // Informații producție
                    if (facts.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Informații producție", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            facts.chunked(2).forEach { pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                    pair.forEach { (label, value) ->
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(value, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    // Teme / Cuvinte-cheie
                    if (details.keywords.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Teme și cuvinte-cheie", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                details.keywords.forEach { kw ->
                                    Box(
                                        Modifier
                                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text(kw, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
