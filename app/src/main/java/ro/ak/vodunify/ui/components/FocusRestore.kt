package ro.ak.vodunify.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavBackStackEntry
import kotlinx.coroutines.delay

/**
 * Întoarcerea din fișă: cardul de pe care ai deschis-o primește din nou focusul (ca în AK VOD Hub),
 * în loc să pornești D-pad-ul de la începutul ecranului.
 */
@Stable
class FocusRestore {
    data class Position(val entry: String, val cardKey: String, val homeRow: String?)

    private val positions = LinkedHashMap<String, Position>()
    private var activeEntry: String? = null

    var pending: Position? by mutableStateOf(null)
        private set

    fun remember(entry: String, cardKey: String, homeRow: String?) {
        positions.remove(entry)
        positions[entry] = Position(entry, cardKey, homeRow)
        if (positions.size > 64) positions.remove(positions.keys.first())
    }

    fun show(entry: String?) {
        if (entry == activeEntry) return
        activeEntry = entry
        pending = entry?.let(positions::get)
    }

    fun consume(position: Position) {
        if (pending != position || positions[position.entry] != position) return
        pending = null
    }

    fun clear(entry: String) {
        positions.remove(entry)
        if (pending?.entry == entry) pending = null
    }
}

val LocalFocusRestore = staticCompositionLocalOf { FocusRestore() }
internal val LocalHomeRowKey = staticCompositionLocalOf<String?> { null }

@Composable
internal fun focusEntryId(): String? = (LocalLifecycleOwner.current as? NavBackStackEntry)?.id

@Composable
internal fun returningFocus(): FocusRestore.Position? =
    LocalFocusRestore.current.pending?.takeIf { it.entry == focusEntryId() }

@Composable
internal fun clearReturningFocus(): () -> Unit {
    val store = LocalFocusRestore.current
    val entry = focusEntryId()
    return { entry?.let(store::clear) }
}

/** Folosit și de cardurile Calendar și de categoriile din Setări. */
@Composable
internal fun Modifier.restoreCardFocus(cardKey: String?): Modifier {
    val entry = focusEntryId()
    if (cardKey == null || entry == null || !layoutSpec().isTv) return this
    val restore = LocalFocusRestore.current
    val row = LocalHomeRowKey.current
    val position by remember(restore, entry, cardKey, row) {
        derivedStateOf {
            restore.pending?.takeIf { it.entry == entry && it.cardKey == cardKey && it.homeRow == row }
        }
    }
    val requester = remember { FocusRequester() }
    if (position != null) {
        LaunchedEffect(position) {
            val target = position ?: return@LaunchedEffect
            repeat(4) {
                withFrameNanos { }
                if (restore.pending != target) return@LaunchedEffect
                runCatching { requester.requestFocus() }
            }
        }
    }
    return focusRequester(requester).onFocusChanged { state ->
        if (state.isFocused) {
            position?.let(restore::consume)
            if (restore.pending?.entry != entry) restore.remember(entry, cardKey, row)
        }
    }
}

/** Remontează cardul când rândul s-a reordonat sau posterul se află în afara ecranului. */
@Composable
internal fun <T> rememberRestoringRowState(rowKey: String, items: List<T>, key: (T) -> String): LazyListState {
    val state = rememberLazyListState()
    val homeRow = LocalHomeRowKey.current
    val position = returningFocus()?.takeIf { it.homeRow == homeRow }
    val prefix = "$rowKey|"
    val target = position?.cardKey?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)
    val index = if (target == null) -1 else items.indexOfFirst { key(it) == target }
    LaunchedEffect(position, index) {
        if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
    }
    return state
}

/**
 * După întoarcerea pe ecranul de origine, dacă acel card a dispărut, renunțăm după câteva secunde,
 * ca să nu „furăm” focusul mai târziu.
 */
@Composable
internal fun rememberRestoringGridState(findIndex: (cardKey: String) -> Int?): LazyGridState {
    val state = rememberLazyGridState()
    val target = returningFocus()
    LaunchedEffect(target) {
        val key = target?.cardKey ?: return@LaunchedEffect
        val index = findIndex(key) ?: return@LaunchedEffect
        if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == index }) {
            state.scrollToItem(index)
        }
    }
    return state
}

/**
 * Păstrăm ultima poziție focalizată a fiecărei file pe toată durata sesiunii (se resetează la Back
 * sau la repornirea aplicației). Nu o mai ștergem după 5 secunde.
 */
@Composable
fun ExpireFocusRestore(restore: FocusRestore) {
    // Păstrat pentru compatibilitate; curățarea se face doar la Back (TabBackToStart) sau la repornire.
}
