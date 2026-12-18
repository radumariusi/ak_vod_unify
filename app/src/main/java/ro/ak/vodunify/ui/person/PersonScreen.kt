package ro.ak.vodunify.ui.person

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.PersonCreditGroup
import ro.ak.vodunify.core.catalog.PersonDetails
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.tmdb.TmdbImages
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FilterChip
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.animateVerticalToWindow
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.discover.discoverRowWindow
import java.time.LocalDate
import java.time.Period

internal fun personRowTitle(group: PersonCreditGroup): String = "${group.label} (${group.items.size})"

internal fun personReturningGroupIndex(
    visibleGroups: List<PersonCreditGroup>,
    returningCardKey: String?,
): Int? {
    val key = returningCardKey ?: return null
    return visibleGroups.indexOfFirst { group ->
        key.startsWith("${personRowTitle(group)}|")
    }.takeIf { it >= 0 }
}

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
 * vârsta, locul, departamentul), biografia pe scurt (OK o deschide toată) și filmografia pe câte un
 * singur rând orizontal derulabil per categorie, unitar cu restul aplicației.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonContent(person: PersonDetails) {
    val spec = layoutSpec()
    var expanded by rememberSaveable(person.id) { mutableStateOf(false) }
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
    val headerFocus = remember(person.id) { FocusRequester() }
    val listState = rememberLazyListState()
    val returning = returningFocus()
    val returningGroupIdx = remember(returning?.cardKey, visibleGroups) {
        personReturningGroupIndex(visibleGroups, returning?.cardKey)
    }

    var firstLowerIndex by remember(person.id, activeGroupId) { mutableIntStateOf(0) }
    var focusedSection by rememberSaveable(person.id, activeGroupId) { mutableStateOf("header") }

    if (spec.isTv) {
        LaunchedEffect(person.id, returningGroupIdx) {
            val rIdx = returningGroupIdx
            if (rIdx != null && rIdx in visibleGroups.indices) {
                val targetSection = visibleGroups[rIdx].id
                val win = discoverRowWindow(firstLowerIndex, rIdx, visibleRows = 2, totalRows = visibleGroups.size)
                firstLowerIndex = win
                val target = 1 + win
                focusedSection = targetSection
                if (listState.firstVisibleItemIndex != target || listState.firstVisibleItemScrollOffset != 0) {
                    listState.scrollToItem(target)
                }
            } else if (returning == null && listState.firstVisibleItemIndex == 0 && focusedSection == "header") {
                withFrameNanos { }
                runCatching { headerFocus.requestFocus() }
            }
        }
    }

    FixedRowsScroll(spec.isTv) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val rowHeight = if (spec.isTv) (maxHeight / 2).coerceAtLeast(214.dp) else Dp.Unspecified
            val rowMod = if (spec.isTv) Modifier.fillMaxWidth().height(rowHeight).clipToBounds() else Modifier.fillMaxWidth()
            if (spec.isTv) {
                val rowHeightPx = with(LocalDensity.current) { rowHeight.toPx() }
                val animate by UiPrefs.rowAnimation.collectAsStateWithLifecycle()
                LaunchedEffect(focusedSection, visibleGroups, animate) {
                    val target = if (focusedSection == "header") {
                        firstLowerIndex = 0
                        0
                    } else {
                        val pos = visibleGroups.indexOfFirst { it.id == focusedSection }
                        if (pos < 0) return@LaunchedEffect
                        val win = discoverRowWindow(firstLowerIndex, pos, visibleRows = 2, totalRows = visibleGroups.size)
                        firstLowerIndex = win
                        1 + win
                    }
                    if (listState.firstVisibleItemIndex != target || listState.firstVisibleItemScrollOffset != 0) {
                        animateVerticalToWindow(listState, target, rowHeightPx, animate)
                    }
                }
            }

            TrackScrollState({ listState.isScrollInProgress }) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                    contentPadding = PaddingValues(
                        top = if (spec.isTv) 4.dp else 8.dp,
                        bottom = if (spec.isTv) 12.dp else 20.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (spec.isTv) 0.dp else 14.dp),
                ) {
                    item(key = "header", contentType = "header") {
                        val avatarW = if (spec.isTv) spec.posterWidth else 104.dp
                        val avatarH = if (spec.isTv) spec.posterHeight else 156.dp
                        val avatarUrl = remember(person.profileUrl, spec.isTv) {
                            TmdbImages.profileFor(person.profileUrl, isTv = spec.isTv)
                        }
                        val headerFocusMod = if (spec.isTv) {
                            Modifier.onFocusChanged { if (it.hasFocus) focusedSection = "header" }.focusGroup()
                        } else {
                            Modifier
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spec.screenPadding, vertical = if (spec.isTv) 8.dp else 4.dp)
                                .then(headerFocusMod),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                NetworkImage(
                                    avatarUrl,
                                    person.name,
                                    Modifier.size(avatarW, avatarH).clip(RoundedCornerShape(10.dp)),
                                    fallbackText = initials(person.name),
                                    targetSize = avatarW to avatarH,
                                )
                                Column(Modifier.widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(person.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                    personLines(person).forEach {
                                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (person.biography.isNotBlank()) {
                                        FocusCard(
                                            onClick = { expanded = !expanded },
                                            focusScale = 1.01f,
                                            modifier = Modifier.focusRequester(headerFocus),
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
                                        FocusCard(
                                            onClick = {},
                                            focusScale = 1.01f,
                                            modifier = Modifier.focusRequester(headerFocus),
                                        ) {
                                            Text(
                                                "Filmografie",
                                                style = MaterialTheme.typography.labelLarge,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (groups.size > 1) {
                                FlowRow(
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
                            }
                            if (spec.isTv) AttributionNote(includeJustWatch = false)
                        }
                    }

                    itemsIndexed(
                        visibleGroups,
                        key = { _, g -> "group_${g.id}" },
                        contentType = { _, _ -> "person_row" },
                    ) { _, group ->
                        Box(rowMod.personRowFocus(spec.isTv) { focusedSection = group.id }) {
                            TitleRow(
                                title = personRowTitle(group),
                                items = group.items,
                                compactTitle = spec.isTv,
                                showTitleLogoOnFocus = spec.isTv,
                            )
                        }
                    }

                    if (visibleGroups.isEmpty()) {
                        item(key = "empty", contentType = "empty") {
                            Text(
                                "TMDb nu are titluri listate pentru ${person.name}.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = spec.screenPadding),
                            )
                        }
                    }

                    if (!spec.isTv) {
                        item(key = "attribution", contentType = "attribution") {
                            AttributionNote(includeJustWatch = false)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.personRowFocus(isTv: Boolean, onEnter: () -> Unit): Modifier =
    if (!isTv) this else onFocusChanged { if (it.hasFocus) onEnter() }.focusGroup()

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
