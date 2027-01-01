package ro.ak.vodunify.ui.person

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import kotlin.math.abs
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ro.ak.vodunify.core.catalog.PersonPhoto
import ro.ak.vodunify.ui.components.NetworkImage
import ro.ak.vodunify.ui.components.OutlinedButton
import ro.ak.vodunify.ui.theme.FocusBorder

/** Indexul real circular dintr-o listă de lungime [count] (sigur pentru valori negative și zero). */
internal fun loopRealIndex(virtualIndex: Int, count: Int): Int {
    if (count <= 0) return 0
    return Math.floorMod(virtualIndex, count)
}

/** Poziția virtuală de start, aliniată exact pe indexul real 0 (cea mai recentă poză). */
internal fun startVirtualIndex(count: Int): Int {
    if (count <= 1) return 0
    val mid = Int.MAX_VALUE / 2
    return mid - (mid % count)
}

/** Eticheta afișată sub poză (ex. „2025 · 60 ani”, „2014 · John Wick”, „Portret”). */
internal fun formatPhotoCaption(photo: PersonPhoto, birthYear: Int?): String {
    val year = photo.year
    return when {
        year != null && photo.source == "tmdb_tagged" ->
            listOfNotNull(year.toString(), photo.caption?.takeIf { it.isNotBlank() }).joinToString(" · ")
        year != null && birthYear != null && year >= birthYear ->
            "$year · ${year - birthYear} ani"
        year != null -> year.toString()
        else -> photo.caption?.takeIf { it.isNotBlank() } ?: "Portret"
    }
}

@Composable
internal fun PersonPhotoGalleryDialog(
    personName: String,
    birthDate: String?,
    photos: List<PersonPhoto>,
    loadingMore: Boolean,
    onDismiss: () -> Unit,
) {
    val birthYear = remember(birthDate) { birthDate?.take(4)?.toIntOrNull() }
    val count = photos.size
    val loopEnabled = count > 1
    var selectedVirtual by remember(count) { mutableIntStateOf(startVirtualIndex(count)) }
    var zoomed by remember { mutableStateOf(false) }
    val currentReal = if (count == 0) 0 else loopRealIndex(selectedVirtual, count)
    val currentPhoto = photos.getOrNull(currentReal)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (selectedVirtual - 2).coerceAtLeast(0))
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    LaunchedEffect(selectedVirtual, count) {
        if (count > 0 && loopEnabled) {
            val target = (selectedVirtual - 2).coerceAtLeast(0)
            if (abs(listState.firstVisibleItemIndex - target) > 6) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
        }
    }

    BackHandler(enabled = true) {
        if (zoomed) zoomed = false else onDismiss()
    }

    Dialog(
        onDismissRequest = { if (zoomed) zoomed = false else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = Color(0xF50B0E14),
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .focusable()
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionRight -> {
                            if (loopEnabled) selectedVirtual++
                            true
                        }
                        Key.DirectionLeft -> {
                            if (loopEnabled) selectedVirtual--
                            true
                        }
                        Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                            if (currentPhoto != null) zoomed = !zoomed
                            true
                        }
                        Key.Back, Key.Escape -> {
                            if (zoomed) zoomed = false else onDismiss()
                            true
                        }
                        else -> false
                    }
                },
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Antet
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            personName,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (currentPhoto != null) {
                                Text(
                                    "${currentReal + 1} / $count · ${formatPhotoCaption(currentPhoto, birthYear)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(0xFFD0D6E0),
                                )
                                val sourceLabel = when (currentPhoto.source) {
                                    "commons" -> "Wikimedia Commons"
                                    "tmdb_tagged" -> "Cadru film/serial"
                                    else -> "TMDb"
                                }
                                Text(
                                    "· $sourceLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF8E97A8),
                                )
                            }
                            if (loadingMore) {
                                CircularProgressIndicator(
                                    Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                                Text(
                                    "Caut poze din arhivă…",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF8E97A8),
                                )
                            }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.onKeyEvent { e ->
                            if (e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown) {
                                runCatching { focusRequester.requestFocus() }
                                true
                            } else {
                                false
                            }
                        },
                    ) {
                        if (currentPhoto != null) {
                            OutlinedButton(
                                onClick = { zoomed = !zoomed },
                                compact = true,
                            ) {
                                Text(if (zoomed) "Vezi rândul" else "Mărește")
                            }
                        }
                        OutlinedButton(onClick = onDismiss, compact = true) {
                            Text("Închide")
                        }
                    }
                }

                if (photos.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("Nu există fotografii disponibile.", color = Color(0xFF9AA3B2))
                    }
                } else if (zoomed && currentPhoto != null) {
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clickable { zoomed = false },
                        contentAlignment = Alignment.Center,
                    ) {
                        NetworkImage(
                            url = currentPhoto.fullUrl,
                            contentDescription = personName,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Fit,
                            placeholderColor = Color.Transparent,
                            allowRgb565 = false,
                        )
                    }
                    Text(
                        formatPhotoCaption(currentPhoto, birthYear),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    // Previzualizare mare a pozei selectate
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (currentPhoto != null) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable { zoomed = true },
                            ) {
                                NetworkImage(
                                    url = currentPhoto.fullUrl,
                                    contentDescription = personName,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp)),
                                    contentScale = ContentScale.Fit,
                                    placeholderColor = Color.Transparent,
                                    allowRgb565 = false,
                                )
                                Text(
                                    formatPhotoCaption(currentPhoto, birthYear),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }
                        }
                    }

                    // Rând orizontal infinit cu loop (circular)
                    val virtualCount = if (loopEnabled) Int.MAX_VALUE else count
                    LazyRow(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(count = virtualCount, key = { it }) { vIndex ->
                            val rIndex = loopRealIndex(vIndex, count)
                            val photo = photos[rIndex]
                            val isSelected = if (loopEnabled) vIndex == selectedVirtual else rIndex == currentReal
                            val thumbW by animateDpAsState(if (isSelected) 110.dp else 88.dp, tween(130), label = "thumbW")
                            val thumbH by animateDpAsState(if (isSelected) 146.dp else 118.dp, tween(130), label = "thumbH")
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(thumbW)
                                    .clickable {
                                        if (isSelected) zoomed = true else selectedVirtual = vIndex
                                    },
                            ) {
                                Box(
                                    Modifier
                                        .size(thumbW, thumbH)
                                        .clip(RoundedCornerShape(8.dp))
                                        .then(
                                            if (isSelected) Modifier.border(3.dp, FocusBorder, RoundedCornerShape(8.dp))
                                            else Modifier,
                                        )
                                        .background(Color(0xFF1C212C)),
                                ) {
                                    NetworkImage(
                                        url = photo.thumbUrl,
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop,
                                        targetSize = thumbW to thumbH,
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    photo.year?.toString() ?: "Portret",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) Color.White else Color(0xFF9AA3B2),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }

                    Text(
                        "◀ ▶ navigare circulară · OK mărește · Înapoi închide",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF8E97A8),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
