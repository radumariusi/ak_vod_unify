package ro.ak.vodunify.ui.discover

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ro.ak.vodunify.core.catalog.CatalogItem
import ro.ak.vodunify.core.catalog.DiscoverKind
import ro.ak.vodunify.core.catalog.Genre
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class DiscoverFeedSnapshot(
    val items: List<CatalogItem> = emptyList(),
    val totalPages: Int = 0,
    val genres: List<Genre> = emptyList(),
)

@Serializable
data class DiscoverSnapshot(
    val all: DiscoverFeedSnapshot? = null,
    val movies: DiscoverFeedSnapshot? = null,
    val shows: DiscoverFeedSnapshot? = null,
) {
    fun feed(kind: DiscoverKind): DiscoverFeedSnapshot? = when (kind) {
        DiscoverKind.ALL -> all
        DiscoverKind.MOVIE -> movies
        DiscoverKind.TV -> shows
    }

    fun withFeed(kind: DiscoverKind, feed: DiscoverFeedSnapshot): DiscoverSnapshot = when (kind) {
        DiscoverKind.ALL -> copy(all = feed)
        DiscoverKind.MOVIE -> copy(movies = feed)
        DiscoverKind.TV -> copy(shows = feed)
    }
}

/** Instantaneul filei Descoperă pe disc: filmele/serialele implicite și genurile apar pe loc după repornire. */
@Singleton
class DiscoverSnapshotStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "discover_snapshot.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private var saveJob: Job? = null
    private var written: DiscoverSnapshot? = null

    @Volatile var memory: DiscoverSnapshot? = null
        private set

    @Volatile private var loaded = false

    suspend fun load(): DiscoverSnapshot? {
        if (loaded) return memory
        val fromDisk = withContext(Dispatchers.IO) {
            runCatching { if (file.exists()) json.decodeFromString(DiscoverSnapshot.serializer(), file.readText()) else null }.getOrNull()
        }
        loaded = true
        if (memory == null) memory = fromDisk
        return memory
    }

    fun saveFeed(kind: DiscoverKind, items: List<CatalogItem>, totalPages: Int) = save { snapshot ->
        val existing = snapshot.feed(kind) ?: DiscoverFeedSnapshot()
        snapshot.withFeed(kind, existing.copy(items = items, totalPages = totalPages))
    }

    fun saveGenres(kind: DiscoverKind, genres: List<Genre>) = save { snapshot ->
        val existing = snapshot.feed(kind) ?: DiscoverFeedSnapshot()
        snapshot.withFeed(kind, existing.copy(genres = genres))
    }

    private fun save(change: (DiscoverSnapshot) -> DiscoverSnapshot) {
        val next = change(memory ?: DiscoverSnapshot())
        if (next == memory) return
        memory = next
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(SAVE_DEBOUNCE_MS)
            writeLock.withLock {
                val latest = memory ?: return@withLock
                if (latest == written) return@withLock
                runCatching {
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(json.encodeToString(DiscoverSnapshot.serializer(), latest))
                    if (tmp.renameTo(file)) written = latest
                }
            }
        }
    }

    private companion object {
        const val SAVE_DEBOUNCE_MS = 250L
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    }
}
