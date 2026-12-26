package ro.ak.vodunify.core.playback

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import ro.ak.vodunify.core.catalog.CatalogRepository
import ro.ak.vodunify.core.catalog.MarketAvailability
import ro.ak.vodunify.core.catalog.ProviderInfo
import ro.ak.vodunify.core.catalog.TitleKind
import ro.ak.vodunify.core.db.AvailabilityDao
import ro.ak.vodunify.core.db.AvailabilityEntity
import ro.ak.vodunify.core.prefs.CatalogSettings
import ro.ak.vodunify.core.prefs.Market
import ro.ak.vodunify.core.tmdb.TmdbClient
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

data class PosterBadgeRequest(
    val kind: TitleKind,
    val titleId: Long?,
    val stage: PosterStage?,
    val activity: PosterActivity?,
    val confirmedService: ServiceBadge? = null,
) {
    fun resolvedStage(total: Int?): PosterStage = stage ?: when {
        activity?.hasActiveResume == true -> PosterStage.IN_PROGRESS
        total != null && total > 0 && (activity?.watchedEpisodes ?: 0) >= total -> PosterStage.WATCHED
        else -> activity?.stage ?: PosterStage.UNWATCHED
    }

    fun lastPackage(stage: PosterStage): String? = when (stage) {
        PosterStage.WATCHED -> activity?.lastWatchedPackage
        PosterStage.IN_PROGRESS -> activity?.lastPlaybackPackage
        PosterStage.UNWATCHED -> null
    }
}

@Singleton
class PosterBadges internal constructor(
    private val catalog: CatalogRepository,
    private val availabilityDao: AvailabilityDao,
    private val profileAppsProvider: () -> Map<TargetApp, InstalledApp>,
    private val launchableAppsProvider: () -> List<Pair<String, String>>,
    private val profileVersionProvider: () -> Int,
) {
    @Inject
    constructor(
        catalog: CatalogRepository,
        resolver: TargetResolver,
        availabilityDao: AvailabilityDao,
    ) : this(
        catalog = catalog,
        availabilityDao = availabilityDao,
        profileAppsProvider = { resolver.profileApps() },
        launchableAppsProvider = { resolver.launchableApps() },
        profileVersionProvider = { resolver.profileVersion.value },
    )
    private data class CachedAvailability(val value: List<MarketAvailability>, val at: Long)
    private data class CachedEpisodeTotal(val count: Int, val at: Long)
    private data class Apps(
        val installed: Map<TargetApp, InstalledApp>,
        val labels: Map<String, String>,
        val at: Long,
        val registryVersion: Int,
        val profileVersion: Int,
    )

    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedAvailability>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAvailability>?) = size > 600
        },
    )
    private val episodeTotals = Collections.synchronizedMap(
        object : LinkedHashMap<Long, CachedEpisodeTotal>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedEpisodeTotal>?) = size > 300
        },
    )
    private val titleLocks = Array(16) { Mutex() }
    private val gate = Semaphore(4)
    private val appsLock = Mutex()
    private val availabilityLock = Mutex()
    @Volatile private var apps: Apps? = null
    @Volatile private var availabilityWarmed = false

    private fun Apps.isCurrent() =
        System.currentTimeMillis() - at < APPS_TTL_MS &&
            registryVersion == AppRegistry.version.value &&
            profileVersion == profileVersionProvider()

    private suspend fun installed() = appsLock.withLock {
        apps?.takeIf { it.isCurrent() } ?: withContext(Dispatchers.IO) {
            Apps(
                profileAppsProvider(),
                launchableAppsProvider().toMap(),
                System.currentTimeMillis(),
                AppRegistry.version.value,
                profileVersionProvider(),
            )
        }.also { apps = it }
    }

    /** Preîncarcă lista aplicațiilor instalate și disponibilitatea recentă din Room în timpul ecranului de pornire. */
    suspend fun warmInstalled() {
        installed()
        warmAvailability()
    }

    /** Pre-hidratează cache-ul de disponibilitate în memorie din cele mai recente înregistrări Room (idempotent). */
    suspend fun warmAvailability() {
        if (availabilityWarmed) return
        availabilityLock.withLock {
            if (availabilityWarmed) return
            val rows = try {
                withContext(Dispatchers.IO) { availabilityDao.recent(400) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
            val grouped = LinkedHashMap<String, MutableList<AvailabilityEntity>>()
            for (entity in rows) {
                val normalizedKey = normalizeAvailabilityKey(entity.mediaKey) ?: continue
                grouped.getOrPut(normalizedKey) { mutableListOf() }.add(entity)
            }
            for ((normalizedKey, entities) in grouped) {
                val markets = entities.mapNotNull { e ->
                    val market = Market.entries.firstOrNull { it.code == e.market } ?: return@mapNotNull null
                    MarketAvailability(
                        market = market,
                        link = e.link,
                        flatrate = decodeProviders(e.flatrate),
                        free = decodeProviders(e.free),
                        rent = emptyList(),
                        buy = emptyList(),
                    )
                }
                if (markets.isEmpty()) continue
                val maxAt = entities.maxOf { it.updatedAt }
                synchronized(cache) {
                    if (cache[normalizedKey] == null) {
                        cache[normalizedKey] = CachedAvailability(markets, maxAt)
                    }
                }
            }
            availabilityWarmed = true
        }
    }

    @VisibleForTesting
    internal fun peekCachedAvailability(kind: TitleKind, id: Long): List<MarketAvailability>? =
        cache["${kind.path}:$id"]?.value

    private fun key(request: PosterBadgeRequest) = request.titleId?.let { "${request.kind.path}:$it" }

    fun peek(request: PosterBadgeRequest, playback: PlaybackSettings, prefs: PosterBadgeSettings): List<PosterBadge>? {
        val stage = request.resolvedStage(request.titleId?.takeIf { request.kind == TitleKind.TV }?.let(::peekEpisodeTotal))
        val policy = prefs.policy(stage)
        val installed = apps?.takeIf { it.isCurrent() }
        if (installed == null) {
            return request.confirmedService?.takeIf { policy.mode == PosterBadgeMode.FIRST }?.let {
                PosterBadgeRules.select(policy, prefs.serviceOrder, listOf(it), null, null)
            }
        }
        val last = lastBadge(request.lastPackage(stage), installed)
        val cached = key(request)?.let(cache::get)
        if (cached == null && request.titleId != null && request.confirmedService == null && !canSkipAvailability(policy, last)) return null
        return select(policy, last, playback, prefs, installed, cached?.value.orEmpty(), request.confirmedService)
    }

    suspend fun badges(request: PosterBadgeRequest, playback: PlaybackSettings, prefs: PosterBadgeSettings): List<PosterBadge> {
        val id = request.titleId
        val key = key(request)
        val lock = key?.let { titleLocks[(it.hashCode() and Int.MAX_VALUE) % titleLocks.size] }
        val activity = request.activity
        val total = if (id != null && request.stage == null && activity?.watchedEpisodes != null && !activity.hasActiveResume && request.kind == TitleKind.TV) {
            episodeTotal(id)
        } else null
        val stage = request.resolvedStage(total)
        val policy = prefs.policy(stage)
        if (policy.mode == PosterBadgeMode.NONE) return emptyList()
        val installed = installed()
        val last = lastBadge(request.lastPackage(stage), installed)
        if (id == null || key == null || lock == null || !catalog.isConfigured || canSkipAvailability(policy, last)) {
            return select(policy, last, playback, prefs, installed, emptyList(), request.confirmedService)
        }
        val availability = lock.withLock {
            val previous = cache[key]
            if (previous != null && System.currentTimeMillis() - previous.at < AVAILABILITY_TTL_MS) {
                return@withLock previous.value
            }
            cachedRequest { catalog.watchAvailability(request.kind, id) }?.also {
                cache[key] = CachedAvailability(it, System.currentTimeMillis())
            } ?: previous?.value.orEmpty()
        }
        return select(policy, last, playback, prefs, installed, availability, request.confirmedService)
    }

    fun peekEpisodeTotal(id: Long): Int? = episodeTotals[id]?.count

    suspend fun episodeTotal(id: Long): Int? {
        if (!catalog.isConfigured) return null
        val key = "${TitleKind.TV.path}:$id"
        return titleLocks[(key.hashCode() and Int.MAX_VALUE) % titleLocks.size].withLock {
            val cached = episodeTotals[id]
            if (cached != null && System.currentTimeMillis() - cached.at < TmdbClient.DEFAULT_TTL) {
                return@withLock cached.count
            }
            cachedRequest {
                catalog.basic(TitleKind.TV, id, CatalogSettings()).episodeCount?.also {
                    episodeTotals[id] = CachedEpisodeTotal(it, System.currentTimeMillis())
                }
            } ?: cached?.count
        }
    }

    private suspend fun <T> cachedRequest(load: suspend () -> T): T? = try {
        gate.withPermit { load() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun canSkipAvailability(policy: PosterBadgePolicy, last: PosterBadge?): Boolean =
        policy.mode == PosterBadgeMode.NONE ||
            (policy.mode == PosterBadgeMode.FIRST && policy.priorities.firstOrNull() == BadgePriority.LAST_APP && last != null)

    private fun lastBadge(pkg: String?, apps: Apps): PosterBadge? {
        if (pkg.isNullOrBlank()) return null
        val app = apps.installed.values.firstOrNull { it.packageName == pkg }
        val target = app?.app ?: TargetApp.byPackage(pkg)
        val service = target?.let { a -> StreamingService.active.firstOrNull { it.appId == a.id } }
        val label = app?.label ?: apps.labels[pkg] ?: target?.displayName ?: pkg
        return PosterBadge(pkg, label, service?.id)
    }

    private fun select(
        policy: PosterBadgePolicy,
        last: PosterBadge?,
        playback: PlaybackSettings,
        prefs: PosterBadgeSettings,
        apps: Apps,
        availability: List<MarketAvailability>,
        confirmedService: ServiceBadge?,
    ): List<PosterBadge> {
        val services = availability.flatMap { region ->
            (region.flatrate + region.free).mapNotNull { provider ->
                val service = StreamingService.fromProvider(provider.id, provider.name) ?: return@mapNotNull null
                if (playback.marketOf(service) != region.market) return@mapNotNull null
                val app = TargetApp.byId(service.appId)?.let(apps.installed::get) ?: return@mapNotNull null
                ServiceBadge(PosterBadge(app.packageName, "${service.displayName} (${region.market.code})", service.id), region.market)
            }.distinctBy { it.serviceId }
        }
        val default = playback.defaultPlayerApp?.takeIf { it.isPlayer && it in apps.installed }
        val playerApp = default ?: TargetApp.players.firstOrNull { it in apps.installed }
        val player = playerApp?.let(apps.installed::get)?.let { PosterBadge(it.packageName, it.label) }
        return PosterBadgeRules.select(policy, prefs.serviceOrder, listOfNotNull(confirmedService) + services, last, player)
    }

    private companion object {
        const val APPS_TTL_MS = 60_000L
        const val AVAILABILITY_TTL_MS = 15 * 60_000L

        fun decodeProviders(encoded: String): List<ProviderInfo> {
            if (encoded.isBlank()) return emptyList()
            return encoded.split('|').mapNotNull { token ->
                val sep = token.indexOf(':')
                if (sep <= 0 || sep >= token.lastIndex) return@mapNotNull null
                val id = token.substring(0, sep).trim().toIntOrNull() ?: return@mapNotNull null
                val name = token.substring(sep + 1).trim()
                if (name.isEmpty()) return@mapNotNull null
                ProviderInfo(id = id, name = name, logoUrl = null)
            }
        }
    }
}

internal fun normalizeAvailabilityKey(mediaKey: String): String? {
    val (prefix, rawId) = when {
        mediaKey.startsWith("movie:tmdb:") -> "movie:" to mediaKey.removePrefix("movie:tmdb:")
        mediaKey.startsWith("tv:tmdb:") -> "tv:" to mediaKey.removePrefix("tv:tmdb:")
        else -> return null
    }
    if (rawId.isEmpty() || !rawId.all(Char::isDigit)) return null
    val id = rawId.toLongOrNull() ?: return null
    return "$prefix$id"
}
