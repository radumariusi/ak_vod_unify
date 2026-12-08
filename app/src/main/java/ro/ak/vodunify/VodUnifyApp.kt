package ro.ak.vodunify

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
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

    override fun onCreate() {
        super.onCreate()
        ro.ak.vodunify.core.diagnostics.AppDiagLog.installCrashHandler(this)
        ro.ak.vodunify.core.diagnostics.AppDiagLog.add("AK VOD Unify pornit (${BuildConfig.VERSION_NAME})")
        // Aplicațiile și serviciile adăugate / eliminate de tine (citite sincron de liste).
        AppRegistry.init(this)
        // Setările de interfață (derulare Acasă, aspect Lista mea).
        ro.ak.vodunify.core.prefs.UiPrefs.init(this)
        val startup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Amânăm lucrările de fundal neesențiale ca pornirea inițială (Acasă + Splash + imagini) să rămână fluentă.
        startup.launch {
            delay(STARTUP_SERVICES_DELAY_MS)
            // Calendar: notificarea zilnică și canalul „Azi apare”, după ce ecranul Acasă e gata.
            runCatching { CalendarWork.start(this@VodUnifyApp) }
            runCatching { publisher.get() }
            runCatching { driveSync.get().startAutoSync() }
        }
        startup.launch {
            delay(STARTUP_MAINTENANCE_DELAY_MS)
            runCatching { HistoryImportRepository.resumeIfPending(this@VodUnifyApp) }
            runCatching { WebViewCleanup.pruneBeforeInit(this@VodUnifyApp) }
            runCatching { cleanTempFiles() }
            runCatching { compactVodDbOnce() }
            runCatching { tmdbCache.get().prune(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(14)) }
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
        runCatching { sqlite.query("PRAGMA wal_checkpoint(TRUNCATE)").close() }
        sqlite.execSQL("VACUUM")
        prefs.edit().putBoolean(KEY_VACUUM_V9, true).apply()
    }

    override fun newImageLoader(): ImageLoader {
        val isTv = packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        return ImageLoader.Builder(this)
            .okHttpClient { okHttp.get() }
            .allowRgb565(true)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(if (isTv) 0.20 else 0.22)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "image_cache"))
                    .maxSizeBytes(96L * 1024 * 1024)
                    .build()
            }
            .crossfade(if (isTv) 0 else 150)
            .respectCacheHeaders(false)
            .build()
    }

    private companion object {
        const val KEY_VACUUM_V9 = "vacuum_v9"
        const val STARTUP_SERVICES_DELAY_MS = 3_000L
        const val STARTUP_MAINTENANCE_DELAY_MS = 8_000L
    }
}
