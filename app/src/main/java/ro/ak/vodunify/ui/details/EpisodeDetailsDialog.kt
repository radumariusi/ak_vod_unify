package ro.ak.vodunify.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ro.ak.vodunify.core.catalog.Episode
import ro.ak.vodunify.core.catalog.EpisodeDetails
import ro.ak.vodunify.core.catalog.PersonSummary
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.ImdbChip
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.PosterLabel
import ro.ak.vodunify.ui.components.RatingChip
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeDetailsDialog(
    showTitle: String,
    episode: Episode,
    loadState: LoadState<EpisodeDetails>,
    watched: Boolean,
    canMark: Boolean,
    onPlay: () -> Unit,
    onToggleWatched: () -> Unit,
    onOpenPerson: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(episode.season, episode.number) { runCatching { playFocus.requestFocus() } }
    val code = remember(episode.season, episode.number) {
        "S%02dE%02d".format(Locale.US, episode.season, episode.number)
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
                .fillMaxWidth(0.88f)
                .widthIn(max = 1020.dp)
                .heightIn(max = 640.dp),
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val data = (loadState as? LoadState.Data)?.value
                val stillUrl = data?.stillUrl ?: episode.stillUrl
                val title = data?.name ?: episode.name
                val airDate = formatDateRo(data?.airDate ?: episode.airDate)
                val runtime = data?.runtimeMinutes ?: episode.runtimeMinutes

                // Antet cu cadru 16:9 + titlu + butoane rapide
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        Modifier
                            .width(220.dp)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp)),
                    ) {
                        NetworkImage(
                            url = stillUrl,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            fallbackText = code,
                            contentScale = ContentScale.Crop,
                            targetSize = 220.dp to 124.dp,
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            showTitle,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "$code · $title",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            (data?.imdbRating ?: episode.imdbRating)?.takeIf { it > 0 }?.let { r ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    ImdbChip(r)
                                    val votes = data?.imdbVotes ?: 0
                                    if (votes > 0) {
                                        Text(
                                            "${formatVotesCompact(votes)} voturi",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            (data?.tmdbRating ?: episode.rating)?.takeIf { it > 0 }?.let { r ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    RatingChip(r)
                                    data?.tmdbVotes?.takeIf { it > 0 }?.let { votes ->
                                        Text(
                                            "${formatVotesCompact(votes)} voturi",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            data?.rated?.let { PosterLabel(it) }
                            val meta = listOfNotNull(
                                airDate,
                                runtime?.takeIf { it > 0 }?.let { "$it min" },
                                data?.productionCode?.let { "Cod: $it" },
                            ).joinToString(" · ")
                            if (meta.isNotBlank()) {
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onPlay, modifier = Modifier.focusRequester(playFocus), compact = true) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("Redă")
                            }
                            if (canMark) {
                                OutlinedButton(onClick = onToggleWatched, active = watched, compact = true) {
                                    Text(if (watched) "✓ Văzut" else "Marchează văzut")
                                }
                            }
                            OutlinedButton(onClick = onDismiss, compact = true) {
                                Text("Închide")
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                when (loadState) {
                    LoadState.Loading -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        LoadingPanel()
                    }
                    is LoadState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (episode.overview.isNotBlank()) {
                            Text(episode.overview, style = MaterialTheme.typography.bodyMedium)
                        }
                        ErrorPanel(loadState.error, onRetry = null)
                    }
                    is LoadState.Data -> {
                        val d = loadState.value
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            if (d.overview.isNotBlank()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Descriere", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(d.overview, style = MaterialTheme.typography.bodyMedium)
                                }
                            }

                            if (d.directors.isNotEmpty() || d.writers.isNotEmpty() || d.otherCrew.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Echipa episodului", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        (d.directors + d.writers + d.otherCrew).forEach { member ->
                                            val label = listOfNotNull(member.role?.takeIf { it.isNotBlank() }, member.name).joinToString(": ")
                                            FocusCard(
                                                onClick = { if (member.id > 0L) onOpenPerson(member.id) },
                                                focusScale = 1.02f,
                                                shape = RoundedCornerShape(8.dp),
                                            ) {
                                                Box(
                                                    Modifier
                                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                                ) {
                                                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (d.guestStars.isNotEmpty()) {
                                EpisodePeopleRow("Actori invitați", d.guestStars, onOpenPerson)
                            }

                            val extraCast = remember(d.cast, d.guestStars) {
                                val guestIds = d.guestStars.mapTo(HashSet()) { it.id }
                                d.cast.filterNot { it.id in guestIds }
                            }
                            if (extraCast.isNotEmpty()) {
                                EpisodePeopleRow("Distribuție", extraCast, onOpenPerson)
                            }

                            if (d.stills.size > 1) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Imagini din episod", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    LazyRow(
                                        contentPadding = PaddingValues(vertical = 2.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        items(d.stills, key = { it }) { url ->
                                            NetworkImage(
                                                url = url,
                                                contentDescription = null,
                                                modifier = Modifier
                                                    .width(208.dp)
                                                    .aspectRatio(16f / 9f)
                                                    .clip(RoundedCornerShape(8.dp)),
                                                contentScale = ContentScale.Crop,
                                                targetSize = 208.dp to 117.dp,
                                            )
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
}

@Composable
private fun EpisodePeopleRow(
    title: String,
    people: List<PersonSummary>,
    onOpenPerson: (Long) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        LazyRow(
            contentPadding = PaddingValues(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(people, key = { "${it.id}_${it.role.orEmpty()}" }) { person ->
                FocusCard(
                    onClick = { if (person.id > 0L) onOpenPerson(person.id) },
                    focusScale = 1.03f,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.width(96.dp),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        NetworkImage(
                            url = person.profileUrl,
                            contentDescription = person.name,
                            modifier = Modifier
                                .size(84.dp, 112.dp)
                                .clip(RoundedCornerShape(6.dp)),
                            fallbackText = person.name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) },
                            contentScale = ContentScale.Crop,
                            targetSize = 84.dp to 112.dp,
                        )
                        Text(
                            person.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        person.role?.takeIf { it.isNotBlank() }?.let { role ->
                            Text(
                                role,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}
