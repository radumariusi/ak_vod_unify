package ro.ak.vodunify.ui.person

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.PersonCreditGroup
import ro.ak.vodunify.core.catalog.PersonDetails
import ro.ak.vodunify.core.tmdb.TmdbImages
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FilterChip
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.GridFocusScroll
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.PosterCard
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.gridVerticalSpacing
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.rememberRestoringGridState
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.components.rowSpacing
import java.time.LocalDate
import java.time.Period

@Composable
fun PersonScreen(viewModel: PersonViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    when (val s = state) {
        LoadState.Loading -> LoadingPanel(Modifier.fillMaxSize())
        is LoadState.Failed -> ErrorPanel(s.error, onRetry = viewModel::retry)
        is LoadState.Data -> PersonContent(s.value)
    }
}

/**
 * Pagina unei persoane (regizor, scenarist, compozitor, producător, actor): fotografia, datele (născut,
 * vârsta, locul, departamentul), biografia pe scurt (OK o deschide toată) și filmografia ca grilă de postere.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonContent(person: PersonDetails) {
    val spec = layoutSpec()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val groups = remember(person) {
        person.creditGroups.ifEmpty {
            if (person.credits.isEmpty()) emptyList()
            else listOf(PersonCreditGroup("all", "Filme și seriale", person.credits))
        }
    }
    var selectedCategory by rememberSaveable(person.id) { mutableStateOf<String?>(null) }
    val activeGroupId = selectedCategory?.takeIf { id -> groups.any { it.id == id } }
    val visibleGroups = remember(groups, activeGroupId) {
        if (activeGroupId == null) groups else groups.filter { it.id == activeGroupId }
    }
    val totalDistinct = remember(groups) {
        groups.flatMapTo(HashSet()) { g -> g.items.map { it.mediaKey } }.size
    }
    val focus = remember { FocusRequester() }
    val grid = rememberRestoringGridState { cardKey ->
        var idx = 1 // header
        for (group in visibleGroups) {
            if (visibleGroups.size > 1) idx++
            val pos = group.items.indexOfFirst { "person_${group.id}|${it.mediaKey}" == cardKey }
            if (pos >= 0) return@rememberRestoringGridState idx + pos
            idx += group.items.size
        }
        null
    }
    val activeHeader = remember(person.id) { mutableStateOf(false) }
    var headerFocusTick by remember(person.id) { mutableIntStateOf(0) }
    val returning = returningFocus()
    if (spec.isTv) {
        val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
        LaunchedEffect(person.id) {
            if (returning == null) runCatching { focus.requestFocus() }
        }
        LaunchedEffect(headerFocusTick, animate) {
            if (headerFocusTick > 0 && (grid.firstVisibleItemIndex != 0 || grid.firstVisibleItemScrollOffset != 0)) {
                if (animate) grid.animateScrollToItem(0) else grid.scrollToItem(0)
            }
        }
    }

    GridFocusScroll(spec.isTv, suppress = { activeHeader.value && !expanded }) {
        TrackScrollState({ grid.isScrollInProgress }) {
            LazyVerticalGrid(
                state = grid,
                columns = GridCells.Adaptive(spec.gridPosterMinWidth),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = spec.screenPadding, end = spec.screenPadding, top = 8.dp, bottom = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(rowSpacing()),
                verticalArrangement = Arrangement.spacedBy(gridVerticalSpacing()),
            ) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                    val headerFocusMod = if (spec.isTv) {
                        Modifier
                            .onFocusChanged {
                                activeHeader.value = it.hasFocus
                                if (it.hasFocus) headerFocusTick++
                            }
                            .focusGroup()
                    } else {
                        Modifier
                    }
                    val avatarW = if (spec.isTv) 92.dp else 104.dp
                    val avatarH = if (spec.isTv) 138.dp else 156.dp
                    val avatarUrl = remember(person.profileUrl, spec.isTv) {
                        TmdbImages.profileFor(person.profileUrl, isTv = spec.isTv)
                    }
                    Column(Modifier.fillMaxWidth().then(headerFocusMod), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            NetworkImage(
                                avatarUrl,
                                person.name,
                                Modifier.size(avatarW, avatarH).clip(RoundedCornerShape(10.dp)),
                                fallbackText = initials(person.name),
                                targetSize = avatarW to avatarH,
                            )
                        Column(Modifier.widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (person.biography.isNotBlank()) {
                                Text(person.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                personLines(person).forEach {
                                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                // Focusabil: pe TV biografia se deschide toată cu OK, iar sus din postere revine complet la capăt.
                                FocusCard(
                                    onClick = { expanded = !expanded },
                                    focusScale = 1.01f,
                                    modifier = Modifier.focusRequester(focus),
                                ) {
                                    Column(Modifier.padding(10.dp)) {
                                        Text(
                                            person.biography,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            if (expanded) "Mai puțin" else "Citește tot",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.secondary,
                                        )
                                    }
                                }
                            } else {
                                // Chiar fără biografie, antetul rămâne focusabil ca să poți urca din grilă până sus de tot.
                                FocusCard(
                                    onClick = {},
                                    focusScale = 1.01f,
                                    modifier = Modifier.focusRequester(focus),
                                ) {
                                    Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(person.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                        personLines(person).forEach {
                                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    when {
                        groups.size > 1 -> FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(0.dp),
                        ) {
                            FilterChip(
                                selected = activeGroupId == null,
                                onClick = { selectedCategory = null },
                                label = { Text("Toate ($totalDistinct)") },
                            )
                            groups.forEach { group ->
                                FilterChip(
                                    selected = activeGroupId == group.id,
                                    onClick = { selectedCategory = group.id },
                                    label = { Text("${group.label} (${group.items.size})") },
                                )
                            }
                        }
                        groups.size == 1 -> Text(
                            "${groups[0].label} (${groups[0].items.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            visibleGroups.forEach { group ->
                if (visibleGroups.size > 1) {
                    item(key = "section_${group.id}", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                        Text(
                            "${group.label} (${group.items.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                items(group.items, key = { "${group.id}:${it.mediaKey}" }, contentType = { "poster" }) { item ->
                    PosterCard(item, rowKey = "person_${group.id}", fillCell = true)
                }
            }
            item(key = "attribution", span = { GridItemSpan(maxLineSpan) }, contentType = "attribution") { AttributionNote(includeJustWatch = false) }
            }
        }
    }
}

private fun initials(name: String) = name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }

/** „Născut pe 1967-01-30 (vârsta 59)”, locul nașterii, ce face. */
private fun personLines(person: PersonDetails): List<String> {
    val age = runCatching {
        val born = LocalDate.parse(person.birthday)
        val end = person.deathday?.let { LocalDate.parse(it) } ?: LocalDate.now()
        Period.between(born, end).years.takeIf { it in 0..130 }
    }.getOrNull()
    val birth = person.birthday?.let { b ->
        buildString {
            append("Născut(ă) pe ").append(b)
            person.deathday?.let { append(" · decedat(ă) pe ").append(it) }
            age?.let { append(" (vârsta ").append(it).append(")") }
        }
    }
    return listOfNotNull(
        birth,
        person.placeOfBirth?.takeIf { it.isNotBlank() },
        person.department?.let { "Cunoscut(ă) pentru: ${departmentLabel(it)}" },
    )
}

private fun departmentLabel(d: String) = when (d) {
    "Acting" -> "Actorie"
    "Directing" -> "Regie"
    "Writing" -> "Scenariu"
    "Production" -> "Producție"
    "Sound" -> "Muzică/sunet"
    "Camera" -> "Imagine"
    "Editing" -> "Montaj"
    else -> d
}
