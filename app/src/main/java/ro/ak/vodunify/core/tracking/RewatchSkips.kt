package ro.ak.vodunify.core.tracking

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Seriale pentru care utilizatorul a cerut ieșirea din modul Revizionare (cheia titlului → momentul).
 * Dacă utilizatorul urmărește din nou un episod mai târziu (după acel moment), revizionarea redevine activă.
 */
@Singleton
class RewatchSkips @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("rewatch_skips", Context.MODE_PRIVATE)
    private val _all = MutableStateFlow(read())
    val all: StateFlow<Map<String, Long>> = _all.asStateFlow()

    fun skip(mediaKey: String, now: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(mediaKey, now).apply()
        _all.value = _all.value + (mediaKey to now)
    }

    fun clear(mediaKey: String) {
        if (mediaKey !in _all.value) return
        prefs.edit().remove(mediaKey).apply()
        _all.value = _all.value - mediaKey
    }

    private fun read(): Map<String, Long> =
        prefs.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
}
