package ro.ak.vodunify.ui.discover

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ro.ak.vodunify.core.catalog.Genre
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DiscoverNavigator @Inject constructor() {
    private val _pendingGenre = MutableStateFlow<Genre?>(null)
    val pendingGenre: StateFlow<Genre?> = _pendingGenre.asStateFlow()

    fun openGenre(genre: Genre) {
        _pendingGenre.value = genre
    }

    fun consumeGenre(): Genre? = synchronized(this) {
        _pendingGenre.value.also { if (it != null) _pendingGenre.value = null }
    }
}
