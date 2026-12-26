package ro.ak.vodunify.core.playback

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import ro.ak.vodunify.core.device.DeviceInfo
import ro.ak.vodunify.core.sync.SyncedServiceProfileStore
import javax.inject.Inject
import javax.inject.Singleton

/** O aplicație-țintă găsită pe dispozitiv. */
data class InstalledApp(val app: TargetApp, val packageName: String, val label: String)

/** Ținta finală validată: intentul acceptat de aplicația instalată și cât de precis e. */
data class ResolvedLaunch(
    val installed: InstalledApp,
    val precision: LinkPrecision,
    val intent: Intent,
)

/**
 * Detectează aplicațiile instalate (PackageManager + `<queries>` din manifest) și alege cea mai
 * precisă țintă pe care aplicația o acceptă cu adevărat: episod → titlu/serial → căutare → pornire.
 */
@Singleton
class TargetResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val syncedProfile: SyncedServiceProfileStore,
) {
    private val pm: PackageManager get() = context.packageManager
    private val isTv: Boolean by lazy { DeviceInfo.isTv(context) }

    val profileVersion: StateFlow<Int> get() = syncedProfile.version

    /**
     * Aplicațiile instalate local îmbinate cu profilul de servicii sincronizat de pe TV (când e activ pe telefon).
     * Folosit pentru etichete, rafturile de streaming din Acasă și Calendar.
     */
    fun profileApps(includeServicesWithoutLauncher: Boolean = false): Map<TargetApp, InstalledApp> =
        syncedProfile.effectiveApps(installedApps(includeServicesWithoutLauncher))

    private data class CachedInstalled(
        val at: Long,
        val registryVersion: Int,
        val launchableOnly: Map<TargetApp, InstalledApp>,
        val allApps: Map<TargetApp, InstalledApp>,
    )

    private data class CachedLaunchables(val at: Long, val items: List<Pair<String, String>>)

    private val cacheLock = Any()
    @Volatile private var cachedInstalled: CachedInstalled? = null
    @Volatile private var cachedLaunchables: CachedLaunchables? = null

    fun invalidateCache() {
        cachedInstalled = null
        cachedLaunchables = null
    }

    /** Aplicațiile cunoscute instalate acum. Cu cache scurt ca pornirea și cardurile să nu repete IPC-ul. */
    fun installedApps(includeServicesWithoutLauncher: Boolean = false): Map<TargetApp, InstalledApp> {
        AppRegistry.init(context)
        val regVer = AppRegistry.version.value
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = cachedInstalled
        if (cached != null && cached.registryVersion == regVer && now - cached.at < CACHE_TTL_MS) {
            return if (includeServicesWithoutLauncher) cached.allApps else cached.launchableOnly
        }
        synchronized(cacheLock) {
            val again = cachedInstalled
            val t = android.os.SystemClock.elapsedRealtime()
            if (again != null && again.registryVersion == regVer && t - again.at < CACHE_TTL_MS) {
                return if (includeServicesWithoutLauncher) again.allApps else again.launchableOnly
            }
            val (launchableOnly, allApps) = computeInstalledAppsBundle()
            val entry = CachedInstalled(t, regVer, launchableOnly, allApps)
            cachedInstalled = entry
            return if (includeServicesWithoutLauncher) entry.allApps else entry.launchableOnly
        }
    }

    private fun computeInstalledAppsBundle(): Pair<Map<TargetApp, InstalledApp>, Map<TargetApp, InstalledApp>> {
        val launchIntentCache = HashMap<String, Boolean>()
        val appInfoCache = HashMap<String, android.content.pm.ApplicationInfo?>()
        val labelCache = HashMap<String, String?>()

        fun hasLaunchIntent(pkg: String): Boolean =
            launchIntentCache[pkg] ?: (launchIntent(pkg) != null).also { launchIntentCache[pkg] = it }

        fun appInfo(pkg: String): android.content.pm.ApplicationInfo? {
            if (appInfoCache.containsKey(pkg)) return appInfoCache[pkg]
            return runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull().also { appInfoCache[pkg] = it }
        }

        fun officialPackageExists(app: TargetApp, pkg: String): Boolean =
            app.role == AppRole.OFFICIAL && (appInfo(pkg)?.enabled == true)

        fun cachedLabel(pkg: String): String? {
            if (labelCache.containsKey(pkg)) return labelCache[pkg]
            val info = appInfo(pkg) ?: return null.also { labelCache[pkg] = null }
            return runCatching { pm.getApplicationLabel(info).toString() }.getOrNull().also { labelCache[pkg] = it }
        }

        val launchables by lazy { launcherActivities().filter { it.first != context.packageName } }
        val active = TargetApp.active
        fun byLabel(label: String): TargetApp? =
            active.maxByOrNull { it.labelScore(label) }?.takeIf { it.matchesLabel(label) }

        fun buildMap(includeServicesWithoutLauncher: Boolean): Map<TargetApp, InstalledApp> {
            val result = LinkedHashMap<TargetApp, InstalledApp>()
            val claimed = HashSet<String>()
            fun take(app: TargetApp, pkg: String) {
                result[app] = InstalledApp(app, pkg, cachedLabel(pkg) ?: app.displayName)
                claimed += pkg
            }
            fun canUseOfficial(app: TargetApp, pkg: String): Boolean =
                includeServicesWithoutLauncher && officialPackageExists(app, pkg)

            // 1. Aplicația aleasă de tine pentru o intrare (Setări → Aplicații și servicii).
            active.forEach { app ->
                AppRegistry.packageFor(app)
                    ?.takeIf { hasLaunchIntent(it) || canUseOfficial(app, it) }
                    ?.let { take(app, it) }
            }
            // 2. Pachetele cunoscute.
            active.filter { it !in result }.forEach { app ->
                val packages = app.packages.filterNot { it in claimed }
                val pkg = packages.firstOrNull { hasLaunchIntent(it) }
                    ?: packages.firstOrNull { canUseOfficial(app, it) }
                pkg?.let { take(app, it) }
            }
            // 3. Numele din launcher: fiecare aplicație instalată merge la intrarea care i se potrivește cel mai bine
            //    (ex. „Nuvio RS” la Nuvio RS, nu la Nuvio).
            if (active.any { it !in result }) {
                launchables.filter { it.first !in claimed }.forEach { (pkg, label) ->
                    val best = TargetApp.byPackage(pkg) ?: byLabel(label)
                        ?: cachedLabel(pkg)?.takeIf { it != label }?.let(::byLabel)
                    if (best != null && best in active && best !in result) take(best, pkg)
                }
            }
            return result
        }

        return buildMap(includeServicesWithoutLauncher = false) to buildMap(includeServicesWithoutLauncher = true)
    }

    /** Toate aplicațiile din launcher (pachet, nume), ca să alegi una când adaugi o aplicație. */
    fun launchableApps(): List<Pair<String, String>> =
        launcherActivities().filter { it.first != context.packageName }.sortedBy { it.second.lowercase() }

    /** Cea mai precisă țintă validată; null doar dacă aplicația nu mai poate fi pornită deloc. */
    fun resolve(installed: InstalledApp, request: PlaybackRequest, directUrl: String? = null): ResolvedLaunch? {
        if (!directUrl.isNullOrBlank() && installed.app.role == AppRole.OFFICIAL) {
            val directIntent = Intent(Intent.ACTION_VIEW, Uri.parse(directUrl))
                .setPackage(installed.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (accepts(directIntent)) {
                val prec = if (request.type == PlaybackRequest.Type.MOVIE) LinkPrecision.TITLE else LinkPrecision.SERIES
                return ResolvedLaunch(installed, prec, directIntent)
            }
        }
        for (c in LinkBuilder.candidates(installed.app, request)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(c.uri))
                .setPackage(installed.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (accepts(intent)) return ResolvedLaunch(installed, c.precision, intent)
        }
        // Căutarea în aplicație (ex. AK VoD Hub, multe playere IPTV): titlul ajunge direct în ecranul de căutare.
        val search = Intent(Intent.ACTION_SEARCH)
            .setPackage(installed.packageName)
            .putExtra(SearchManager.QUERY, request.title)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (installed.app.role != AppRole.OFFICIAL && accepts(search)) return ResolvedLaunch(installed, LinkPrecision.SEARCH, search)
        return launchIntent(installed.packageName)?.let { ResolvedLaunch(installed, LinkPrecision.APP, it) }
    }

    /**
     * Pentru jurnal: până unde duce Unify în fiecare aplicație instalată (link direct, pagina titlului,
     * căutare, doar aplicația), cu un film și un episod de probă. Plus toate aplicațiile din launcher
     * (pachet + nume), ca să recunoaștem și playerele noi.
     */
    fun linkReport(): List<String> {
        val movie = PlaybackRequest(PlaybackRequest.Type.MOVIE, 840430, "tt14849194", "The Holdovers", 2023, runtimeMinutes = 133)
        val episode = PlaybackRequest(
            PlaybackRequest.Type.EPISODE, 108978, "tt9288030", "Reacher", 2022, season = 1, episode = 1,
            episodeTitle = "Welcome to Margrave", runtimeMinutes = 50,
        )
        val installed = installedApps(includeServicesWithoutLauncher = true)
        val lines = installed.values.map { a ->
            fun how(r: PlaybackRequest) = runCatching { resolve(a, r) }.getOrNull()?.let { res ->
                res.precision.label + (res.intent.data?.let { " ($it)" } ?: if (res.intent.action == Intent.ACTION_SEARCH) " (căutare în aplicație)" else "")
            } ?: "nu pornește"
            "${a.app.displayName} [${a.packageName}] · film: ${how(movie)} · episod: ${how(episode)}"
        }
        val known = installed.values.map { it.packageName }.toSet()
        val others = launchableApps().filter { it.first !in known }.map { (pkg, label) -> "$label [$pkg]" }
        return lines + listOf("Alte aplicații din launcher (${others.size}): ${others.joinToString(" | ")}")
    }

    /** Pornește ținta; dacă linkul e refuzat la execuție, cade pe simpla pornire a aplicației. */
    fun launch(target: ResolvedLaunch): Boolean {
        prepareScrobbler(target.installed.packageName)
        if (tryStart(target.intent)) return true
        return launchIntent(target.installed.packageName)?.let(::tryStart) ?: false
    }

    /** Link către magazin pentru o aplicație neinstalată (null dacă nu există magazin). */
    fun storeIntent(app: TargetApp): Intent? {
        val pkg = app.packages.firstOrNull() ?: return null
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (accepts(market)) return market
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return web.takeIf { accepts(it) }
    }

    fun tryStart(intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun launchApp(packageName: String): Boolean {
        prepareScrobbler(packageName)
        return launchIntent(packageName)?.let(::tryStart) ?: false
    }

    /**
     * Apple TV își arată titlul către AK Scrobbler doar dacă modul cititor de ecran e deja pornit
     * când se deschide. Îi cerem Scrobbler-ului să-l pornească acum (doar pentru Apple TV; în rest
     * modul rămâne oprit, altfel Netflix, Peacock & co. citesc cu voce butoanele).
     */
    private fun prepareScrobbler(packageName: String) {
        // Prime Video & co. desenează chenarul verde dacă pornesc cu modul vorbitor: îl oprim înainte.
        val endpoint = when {
            packageName.startsWith("com.apple.atve.") -> "arm_reader"
            QUIET_PREFIXES.any { packageName.startsWith(it) } -> "quiet_reader"
            else -> return
        }
        for (auth in listOf("ro.ak.vodscrobbler.diag", "ro.ak.vodscrobbler.debug.diag")) {
            val uri = Uri.parse("content://$auth/$endpoint?pkg=${Uri.encode(packageName)}")
            val armed = runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { c -> c.moveToFirst() && c.getString(0) == "1" }
            }.getOrNull() ?: continue
            // Timp ca sistemul să anunțe noua stare înainte să pornească Apple TV.
            if (armed) runCatching { Thread.sleep(ARM_SETTLE_MS) }
            return
        }
    }

    private fun launchIntent(pkg: String): Intent? {
        val leanback = runCatching { pm.getLeanbackLaunchIntentForPackage(pkg) }.getOrNull()
        val normal = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
        return (if (isTv) leanback ?: normal else normal ?: leanback)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun accepts(intent: Intent): Boolean = query(intent).isNotEmpty()

    private fun query(intent: Intent): List<ResolveInfo> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
    }.getOrDefault(emptyList())

    /** (pachet, nume) pentru toate aplicațiile din launcher (telefon + TV). */
    private fun launcherActivities(): List<Pair<String, String>> {
        val now = android.os.SystemClock.elapsedRealtime()
        cachedLaunchables?.takeIf { now - it.at < CACHE_TTL_MS }?.let { return it.items }
        return listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
            .flatMap { cat -> query(Intent(Intent.ACTION_MAIN).addCategory(cat)) }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .also { cachedLaunchables = CachedLaunchables(now, it) }
    }

    private companion object {
        const val ARM_SETTLE_MS = 400L

        /** La fel ca ScreenState.QUIET_PREFIXES din AK Scrobbler. */
        val QUIET_PREFIXES = listOf(
            "com.amazon.amazonvideo", "com.amazon.avod", "com.amazon.firebat", "com.netflix.", "com.disney.",
            "com.wbd.", "com.hbo.", "com.skyshowtime.",
        )

        private const val CACHE_TTL_MS = 15_000L
    }
}
