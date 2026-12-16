package ro.ak.vodunify

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import ro.ak.vodimport.WebViewCleanup
import ro.ak.vodunify.core.calendar.android.CalendarWork
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.VodDatabase
import ro.ak.vodunify.core.imports.HistoryImportRepository
import ro.ak.vodunify.core.playback.AppRegistry
import ro.ak.vodunify.core.publish.PublishRepository
import ro.ak.vodunify.core.sync.DriveSyncRepository
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class VodUnifyApp : Application(), ImageLoaderFactory {
    /** Pornit odată cu aplicația: ascultă sincronizările ca să verifice și (automat) să publice progresul. */
    @Inject lateinit var publisher: Lazy<PublishRepository>
    @Inject lateinit var okHttp: Lazy<OkHttpClient>
    @Inject lateinit var db: Lazy<VodDatabase>
    @Inject lateinit var tmdbCache: Lazy<TmdbCacheDao>
    @Inject lateinit var driveSync: Lazy<DriveSyncRepository>
    @Volatile private var createdImageLoader: ImageLoader? = null

    override fun onCreate() {
        super.onCreate()
        if (!isMainAppProcess(currentProcessName(), packageName)) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                runCatching { WebViewCleanup.pruneBeforeInit(this@VodUnifyApp) }
            }
            return
        }
        ro.ak.vodunify.core.diagnostics.AppDiagLog.installCrashHandler(this)
        ro.ak.vodunify.core.diagnostics.AppDiagLog.add("AK VOD Unify pornit (${BuildConfig.VERSION_NAME})")
        // Aplicațiile și serviciile adăugate / eliminate de tine (citite sincron de liste).
        AppRegistry.init(this)
        // Setările de interfață (derulare, calendar, iconițe pe postere).
        ro.ak.vodunify.core.prefs.UiPrefs.init(this)
        val startup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Amânăm lucrările de fundal neesențiale după Splash și primele secunde de navigare, ca interfața să fie 100% fluidă.
        startup.launch {
            delay(STARTUP_SERVICES_DELAY_MS)
            runCatching { CalendarWork.start(this@VodUnifyApp) }
            runCatching { publisher.get() }
            runCatching { driveSync.get().startAutoSync() }
        }
        startup.launch {
            delay(STARTUP_MAINTENANCE_DELAY_MS)
            runCatching { HistoryImportRepository.resumeIfPending(this@VodUnifyApp) }
            runCatching { cleanTempFiles() }
            runCatching { compactVodDbOnce() }
            runCatching { pruneTmdbCacheIfDue() }
        }
    }

    private fun cleanTempFiles() {
        File(cacheDir, "updates").takeIf { it.exists() }?.deleteRecursively()
        File(cacheDir, "companions").takeIf { it.exists() }?.deleteRecursively()
        val staleBefore = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        File(filesDir, "netflix_activity").listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < staleBefore) f.delete()
        }
    }

    private fun compactVodDbOnce() {
        val prefs = getSharedPreferences("vod_db_maint", Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_VACUUM_V9, false)) return
        val sqlite = db.get().openHelper.writableDatabase
        if (sqlite.inTransaction()) return
        runCatching { sqlite.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() } }
        sqlite.execSQL("VACUUM")
        prefs.edit().putBoolean(KEY_VACUUM_V9, true).apply()
    }

    private suspend fun pruneTmdbCacheIfDue() {
        val prefs = getSharedPreferences("vod_db_maint", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_TMDB_PRUNE_AT, 0L)
        if (now - last in 0 until TimeUnit.HOURS.toMillis(24)) return
        tmdbCache.get().prune(now - TimeUnit.DAYS.toMillis(14))
        prefs.edit().putLong(KEY_LAST_TMDB_PRUNE_AT, now).apply()
    }

    override fun newImageLoader(): ImageLoader {
        val isTv = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        return ImageLoader.Builder(this)
            .okHttpClient {
                okHttp.get().newBuilder()
                    .cache(null)
                    .dispatcher(
                        okhttp3.Dispatcher().apply {
                            maxRequests = if (isTv) 16 else 32
                            maxRequestsPerHost = if (isTv) 4 else 8
                        },
                    )
                    .build()
            }
            .bitmapFactoryMaxParallelism(if (isTv) 2 else 4)
            .allowRgb565(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .networkCachePolicy(CachePolicy.ENABLED)
            .memoryCache {
                MemoryCache.Builder(this)
                    .apply {
                        if (isTv) {
                            val memClassMb = (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.memoryClass ?: 256
                            maxSizeBytes(tvCoilMemoryCacheBytes(memClassMb))
                        } else {
                            maxSizePercent(0.20)
                        }
                        strongReferencesEnabled(true)
                    }
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache"))
                    .maxSizeBytes(if (isTv) 128L * 1024 * 1024 else 256L * 1024 * 1024)
                    .build()
            }
            .crossfade(if (isTv) 0 else 150)
            .respectCacheHeaders(false)
            .build()
            .also { createdImageLoader = it }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                runCatching { createdImageLoader?.memoryCache?.clear() }
                ro.ak.vodunify.ui.components.clearAppIconCache()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                runCatching { createdImageLoader?.memoryCache?.trimMemory(level) }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { createdImageLoader?.memoryCache?.clear() }
        ro.ak.vodunify.ui.components.clearAppIconCache()
    }

    private fun currentProcessName(): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return Application.getProcessName()
        return runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n') }.getOrNull()
    }

    private companion object {
        const val KEY_VACUUM_V9 = "vacuum_v9"
        const val KEY_LAST_TMDB_PRUNE_AT = "last_tmdb_prune_at"
        const val STARTUP_SERVICES_DELAY_MS = 35_000L
        const val STARTUP_MAINTENANCE_DELAY_MS = 60_000L
    }
}

internal fun isMainAppProcess(processName: String?, packageName: String): Boolean =
    processName.isNullOrBlank() || processName == packageName

internal fun tvCoilMemoryCacheBytes(memoryClassMb: Int): Int {
    val raw = (memoryClassMb.toLong().coerceAtLeast(0L) * 1024L * 1024L * 18L) / 100L
    return raw.coerceIn(32L * 1024L * 1024L, 72L * 1024L * 1024L).toInt()
}
