package ro.ak.vodunify.ui.person

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.PersonCreditGroup
import ro.ak.vodunify.core.catalog.PersonDetails
import ro.ak.vodunify.core.catalog.PersonEnrichment
import ro.ak.vodunify.core.catalog.PersonPhoto
import ro.ak.vodunify.core.prefs.UiPrefs
import ro.ak.vodunify.core.tmdb.TmdbImages
import ro.ak.vodunify.ui.components.AttributionNote
import ro.ak.vodunify.ui.components.Button
import ro.ak.vodunify.ui.components.ErrorPanel
import ro.ak.vodunify.ui.components.FilterChip
import ro.ak.vodunify.ui.components.FixedRowsScroll
import ro.ak.vodunify.ui.components.FocusCard
import ro.ak.vodunify.ui.components.LoadState
import ro.ak.vodunify.ui.components.LoadingPanel
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.components.RatingChip
import ro.ak.vodunify.ui.components.TitleRow
import ro.ak.vodunify.ui.components.TrackScrollState
import ro.ak.vodunify.ui.components.animateVerticalToWindow
import ro.ak.vodunify.ui.components.layoutSpec
import ro.ak.vodunify.ui.components.returningFocus
import ro.ak.vodunify.ui.discover.discoverRowWindow
import ro.ak.vodunify.ui.navigation.LocalCatalogActions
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
    val enrichment by viewModel.enrichment.collectAsStateWithLifecycle()
    val galleryPhotos by viewModel.galleryPhotos.collectAsStateWithLifecycle()
    val galleryLoading by viewModel.galleryLoading.collectAsStateWithLifecycle()
    when (val s = state) {
        LoadState.Loading -> LoadingPanel(Modifier.fillMaxSize())
        is LoadState.Failed -> ErrorPanel(s.error, onRetry = viewModel::retry)
        is LoadState.Data -> PersonContent(
            person = s.value,
            enrichment = enrichment,
            galleryPhotos = galleryPhotos,
            galleryLoading = galleryLoading,
        )
    }
}

/**
 * Pagina unei persoane (regizor, scenarist, compozitor, producător, actor): fotografia (clicabilă → galerie
 * circulară de poze pe ani), datele (născut, vârsta, locul, departamentul, statistici carieră), biografia
 * pe scurt (OK o deschide toată) și filmografia pe câte un singur rând orizontal derulabil per categorie.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonContent(
    person: PersonDetails,
    enrichment: PersonEnrichment? = null,
    galleryPhotos: List<PersonPhoto> = person.photos,
    galleryLoading: Boolean = false,
) {
    val spec = layoutSpec()
    var expanded by rememberSaveable(person.id) { mutableStateOf(false) }
    var showGallery by rememberSaveable(person.id) { mutableStateOf(false) }
    var showDetailsDialog by rememberSaveable(person.id) { mutableStateOf(false) }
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
                                FocusCard(
                                    onClick = { if (galleryPhotos.isNotEmpty()) showGallery = true },
                                    focusScale = 1.03f,
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Box(Modifier.size(avatarW, avatarH).clip(RoundedCornerShape(10.dp))) {
                                        NetworkImage(
                                            avatarUrl,
                                            person.name,
                                            Modifier.fillMaxSize(),
                                            fallbackText = initials(person.name),
                                            targetSize = avatarW to avatarH,
                                        )
                                        if (galleryPhotos.isNotEmpty()) {
                                            Box(
                                                Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .padding(6.dp)
                                                    .background(Color(0xBB0B0E14), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            ) {
                                                Text(
                                                    if (galleryPhotos.size > 1) "${galleryPhotos.size} poze" else "Poză",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = Color.White,
                                                )
                                            }
                                        }
                                    }
                                }
                                Column(Modifier.widthIn(max = 820.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(person.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                    personLines(person, enrichment).forEach {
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
                                    val hasExtraDetails = person.biography.isNotBlank() ||
                                        person.alsoKnownAs.isNotEmpty() ||
                                        enrichment?.awards?.isNotEmpty() == true ||
                                        enrichment?.heightCm != null ||
                                        person.credits.isNotEmpty()
                                    if (hasExtraDetails) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(
                                                onClick = { showDetailsDialog = true },
                                                compact = true,
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            ) {
                                                Text("Detalii & Premii", style = MaterialTheme.typography.labelMedium)
                                            }
                                            if (galleryPhotos.isNotEmpty()) {
                                                OutlinedButton(
                                                    onClick = { showGallery = true },
                                                    compact = true,
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                                ) {
                                                    Text(
                                                        if (galleryPhotos.size > 1) "Galerie (${galleryPhotos.size})" else "Galerie",
                                                        style = MaterialTheme.typography.labelMedium,
                                                    )
                                                }
                                            }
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
    if (showGallery && galleryPhotos.isNotEmpty()) {
        PersonPhotoGalleryDialog(
            personName = person.name,
            birthDate = person.birthday,
            photos = galleryPhotos,
            loadingMore = galleryLoading,
            onDismiss = { showGallery = false },
        )
    }
    if (showDetailsDialog) {
        PersonMoreDetailsDialog(
            person = person,
            enrichment = enrichment,
            onDismiss = { showDetailsDialog = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonMoreDetailsDialog(
    person: PersonDetails,
    enrichment: PersonEnrichment?,
    onDismiss: () -> Unit,
) {
    val actions = LocalCatalogActions.current
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(person.id) { runCatching { closeFocus.requestFocus() } }
    val topTitles = remember(person.credits) {
        person.credits
            .filter { (it.rating ?: 0.0) > 0.0 && (it.voteCount ?: 0) >= 20 }
            .sortedByDescending { it.rating ?: 0.0 }
            .ifEmpty { person.credits.filter { (it.rating ?: 0.0) > 0.0 }.sortedByDescending { it.rating ?: 0.0 } }
            .take(5)
    }
    val careerYears = remember(person.credits) { careerYearRange(person.credits) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .widthIn(max = 920.dp)
                .heightIn(max = 600.dp),
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(person.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Button(onClick = onDismiss, modifier = Modifier.focusRequester(closeFocus), compact = true) {
                        Text("Închide")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(
                    Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    personLines(person, enrichment).forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (person.alsoKnownAs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Alte nume", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(person.alsoKnownAs.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    careerYears?.let { range ->
                        Text(
                            "Carieră: $range · ${person.movies.size} filme · ${person.shows.size} seriale",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    enrichment?.awards?.takeIf { it.isNotEmpty() }?.let { awards ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0x22F5C518), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "🏆 Premii și distincții",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFF5C518),
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                awards.forEach { award ->
                                    Box(
                                        Modifier
                                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Text(award, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                    if (topTitles.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Cele mai apreciate titluri", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            topTitles.forEach { title ->
                                FocusCard(
                                    onClick = {
                                        onDismiss()
                                        actions.openTitle(title.kind, title.id)
                                    },
                                    focusScale = 1.01f,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            listOfNotNull(title.title, title.year?.toString()?.let { "($it)" }).joinToString(" "),
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        title.rating?.let { RatingChip(it) }
                                    }
                                }
                            }
                        }
                    }
                    if (person.biography.isNotBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Biografie", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(person.biography, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

private fun careerYearRange(credits: List<CatalogItem>): String? {
    val years = credits.mapNotNull { it.year }.filter { it in 1900..LocalDate.now().year + 2 }
    if (years.isEmpty()) return null
    val min = years.min()
    val max = years.max()
    return if (min == max) "$min" else "$min–$max"
}

private fun Modifier.personRowFocus(isTv: Boolean, onEnter: () -> Unit): Modifier =
    if (!isTv) this else onFocusChanged { if (it.hasFocus) onEnter() }.focusGroup()

private fun initials(name: String) = name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }

/** „Născut pe 1967-01-30 (vârsta 59)”, locul nașterii, ce face, statistici carieră. */
private fun personLines(person: PersonDetails, enrichment: PersonEnrichment? = null): List<String> {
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
    val extraBio = listOfNotNull(
        person.placeOfBirth?.takeIf { it.isNotBlank() },
        enrichment?.nationality?.takeIf { it.isNotBlank() },
        enrichment?.heightCm?.let { "Înălțime: $it cm" },
    ).joinToString(" · ").takeIf { it.isNotBlank() }
    val career = listOfNotNull(
        person.movies.size.takeIf { it > 0 }?.let { if (it == 1) "1 film" else "$it filme" },
        person.shows.size.takeIf { it > 0 }?.let { if (it == 1) "1 serial" else "$it seriale" },
        careerYearRange(person.credits)?.let { "Activ: $it" },
    ).joinToString(" · ").takeIf { it.isNotBlank() }
    return listOfNotNull(
        birth,
        extraBio,
        person.department?.let { "Cunoscut(ă) pentru: ${departmentLabel(it)}" },
        career,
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
