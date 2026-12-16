package ro.ak.vodunify.ui.home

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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import ro.ak.vodunify.core.catalog.CatalogRow
import ro.ak.vodunify.core.catalog.HomeCatalog
import ro.ak.vodunify.core.catalog.MovieReleaseEvent
import ro.ak.vodunify.core.catalog.TitleReleases
import ro.ak.vodunify.core.catalog.ServiceCatalogStatus
import ro.ak.vodunify.core.catalog.ServiceShelf
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Ce arată Acasă: rândurile din catalog și cele personale, salvate ca să apară pe loc la următoarea deschidere. */
@Serializable
data class HomeSnapshot(
    val catalog: HomeCatalog? = null,
    val personal: PersonalRows? = null,
    val releaseRefresh: HomeReleaseRefresh? = null,
    val catalogSavedAt: Long = 0L,
    val becauseRows: List<CatalogRow> = emptyList(),
)

@Serializable
data class HomeReleaseRefresh(val key: String, val at: Long)

/**
 * Memoria filei Acasă, cât trăiește aplicația și pe disc:
 *  - ultimul ecran Acasă (catalog + rânduri personale), arătat pe loc la deschidere, apoi reîmprospătat în fundal;
 *  - datele de lansare ale titlurilor urmărite, ca o actualizare din AK Scrobbler (un minut nou văzut) să nu
 *    refacă de fiecare dată sute de cereri și decodări TMDb.
 */
@Singleton
class HomeSnapshotStore internal constructor(
    private val file: File,
    private val saveDebounceMs: Long,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        file = File(context.filesDir, "home_snapshot.json"),
        saveDebounceMs = SAVE_DEBOUNCE_MS,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private var saveJob: Job? = null
    private var written: HomeSnapshot? = null

    @Volatile var memory: HomeSnapshot? = null
        private set

    @Volatile private var loaded = false

    /** Ultimul ecran Acasă: din memorie sau, la prima deschidere după pornire, de pe disc. */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun load(): HomeSnapshot? {
        if (loaded) return memory
        val fromDisk = withContext(Dispatchers.IO) {
            runCatching {
                if (file.exists()) {
                    file.inputStream().buffered().use { json.decodeFromStream(HomeSnapshot.serializer(), it) }
                } else null
            }.getOrNull()
        }
        loaded = true
        if (memory == null) memory = fromDisk
        return memory
    }

    fun saveCatalog(catalog: HomeCatalog) = save {
        it.copy(catalog = catalog, catalogSavedAt = System.currentTimeMillis())
    }

    fun saveBecauseRows(rows: List<CatalogRow>) = save {
        it.copy(becauseRows = rows)
    }

    fun catalogIsFresh(maxAgeMs: Long): Boolean = memory?.catalogSavedAt?.let {
        it > 0L && System.currentTimeMillis() - it in 0 until maxAgeMs
    } == true

    fun releasesAreFresh(key: String): Boolean = memory?.releaseRefresh?.let {
        it.key == key && System.currentTimeMillis() - it.at in 0 until RELEASES_TTL
    } == true

    fun markReleasesRefreshed(key: String) = save { it.copy(releaseRefresh = HomeReleaseRefresh(key, System.currentTimeMillis())) }

    fun savePersonal(rows: PersonalRows) {
        if (rows.state == PersonalState.LOADING) return
        save { snapshot ->
            val previous = snapshot.personal
            val sameReleases = previous != null && previous.newMovies == rows.newMovies && previous.newEpisodes == rows.newEpisodes &&
                previous.soonMovies == rows.soonMovies && previous.soonEpisodes == rows.soonEpisodes
            snapshot.copy(personal = rows, releaseRefresh = snapshot.releaseRefresh.takeIf { sameReleases })
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun save(change: (HomeSnapshot) -> HomeSnapshot) {
        val next = change(memory ?: HomeSnapshot())
        if (next == memory) return
        memory = next
        saveJob?.cancel()
        saveJob = scope.launch {
            if (saveDebounceMs > 0L) delay(saveDebounceMs)
            writeLock.withLock {
                val latest = memory ?: return@withLock
                if (latest == written) return@withLock
                runCatching {
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    file.parentFile?.mkdirs()
                    tmp.outputStream().buffered().use { json.encodeToStream(HomeSnapshot.serializer(), latest, it) }
                    val moved = tmp.renameTo(file) || run {
                        file.delete()
                        tmp.renameTo(file)
                    }
                    if (moved) written = latest else tmp.delete()
                }
            }
        }
    }

    internal suspend fun awaitPendingSave() {
        saveJob?.join()
    }

    // ---------- Date de lansare, ținute în memorie ----------

    private class Timed<T>(val at: Long, val value: T)

    private val releases = ConcurrentHashMap<String, Timed<TitleReleases?>>()
    private val movieReleases = ConcurrentHashMap<Long, Timed<List<MovieReleaseEvent>?>>()
    @Volatile private var popular: Timed<List<TitleReleases>>? = null
    @Volatile private var popularKey: String? = null
    @Volatile private var packages: Timed<Map<String, String>>? = null

    private fun <T> Timed<T>?.fresh(ttl: Long): Timed<T>? = this?.takeIf { System.currentTimeMillis() - it.at < ttl }

    suspend fun releases(key: String, load: suspend () -> TitleReleases?): TitleReleases? {
        releases[key].fresh(RELEASES_TTL)?.let { return it.value }
        val value = load()
        // null = eroare (rețea): se reîncearcă data viitoare.
        if (value != null) releases[key] = Timed(System.currentTimeMillis(), value)
        return value
    }

    suspend fun movieReleases(id: Long, load: suspend () -> List<MovieReleaseEvent>?): List<MovieReleaseEvent>? {
        movieReleases[id].fresh(RELEASES_TTL)?.let { return it.value }
        val value = load()
        if (value != null) movieReleases[id] = Timed(System.currentTimeMillis(), value)
        return value
    }

    suspend fun popular(key: String, load: suspend () -> List<TitleReleases>): List<TitleReleases> {
        if (popularKey == key) popular.fresh(RELEASES_TTL)?.let { return it.value }
        val value = load()
        // O listă goală e de obicei o eroare de rețea: nu o păstrăm.
        if (value.isNotEmpty()) {
            popular = Timed(System.currentTimeMillis(), value)
            popularKey = key
        }
        return value
    }

    suspend fun packages(load: suspend () -> Map<String, String>): Map<String, String> {
        packages.fresh(PACKAGES_TTL)?.let { return it.value }
        return load().also { packages = Timed(System.currentTimeMillis(), it) }
    }

    /** „Reîncearcă”: totul se cere din nou. */
    fun clearMemo() {
        releases.clear()
        movieReleases.clear()
        popular = null
        packages = null
        if (memory?.releaseRefresh != null) save { it.copy(releaseRefresh = null) }
    }

    private companion object {
        const val SAVE_DEBOUNCE_MS = 800L
        val RELEASES_TTL = TimeUnit.MINUTES.toMillis(45)
        val PACKAGES_TTL = TimeUnit.MINUTES.toMillis(5)
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** O eroare temporară lasă disponibile titlurile deja încărcate pentru aceeași bibliotecă. */
internal fun mergeSavedCatalog(current: HomeCatalog, saved: HomeCatalog?): HomeCatalog {
    if (saved == null) return current
    val oldRows = saved.rows.associateBy { it.id }
    val rows = current.rows.map { row ->
        val cached = oldRows[row.id]?.takeIf { it.items.isNotEmpty() }
        if (row.serviceFallback?.reason == ServiceCatalogStatus.UNAVAILABLE && cached != null) cached else row
    }
    val general = if (rows.none { !it.id.startsWith("service_") } && current.hero.isEmpty()) {
        saved.rows.filter(::isGeneralRow)
    } else emptyList()
    return current.copy(hero = current.hero.ifEmpty { if (general.isNotEmpty()) saved.hero else emptyList() }, rows = general + rows)
}


/** Până când verificăm inventarul, afișăm numai rândurile generale din instantaneu. */
internal fun HomeCatalog.withoutServiceRows(): HomeCatalog =
    copy(rows = rows.filter(::isGeneralRow))

private fun isGeneralRow(row: CatalogRow): Boolean =
    !row.id.startsWith("service_") && row.id != "top_movies"

/** Inventarul local hotărăște ce rânduri de servicii apar. */
internal fun HomeCatalog.withInstalledServices(shelves: List<ServiceShelf>, status: ServiceCatalogStatus): HomeCatalog {
    val saved = rows.associateBy { it.id }
    val services = shelves.map { shelf ->
        val row = saved[shelf.rowId]
        when {
            row == null -> shelf.row(status = status)
            row.items.isNotEmpty() -> shelf.row(row.items)
            row.serviceFallback?.reason == ServiceCatalogStatus.CHECKING -> shelf.row(status = status)
            else -> shelf.row(status = row.serviceFallback?.reason ?: status)
        }
    }
    return copy(rows = rows.filter(::isGeneralRow) + services)
}
