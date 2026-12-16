package ro.ak.vodunify.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import ro.ak.vodunify.core.db.DiskTmdbCacheDao
import ro.ak.vodunify.core.db.TmdbCacheDao
import ro.ak.vodunify.core.db.VodDatabase
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun okHttp(@ApplicationContext context: Context): OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "http_cache"), 12L * 1024L * 1024L))
        .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
        .dispatcher(Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        })
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    @Provides
    @Singleton
    fun json(): Json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): VodDatabase =
        Room.databaseBuilder(context, VodDatabase::class.java, "vod.db")
            .addMigrations(*ro.ak.vodunify.core.db.ALL_MIGRATIONS)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onOpen(db: SupportSQLiteDatabase) {
                    super.onOpen(db)
                    runCatching { db.query("PRAGMA cache_size = -1024").use { it.moveToFirst() } }
                    runCatching { db.query("PRAGMA wal_autocheckpoint = 200").use { it.moveToFirst() } }
                }
            })
            .fallbackToDestructiveMigration()
            .build()

    @Provides fun mediaDao(db: VodDatabase) = db.mediaDao()
    @Provides fun trackingDao(db: VodDatabase) = db.trackingDao()
    @Provides fun publishDao(db: VodDatabase) = db.publishDao()
    @Provides fun availabilityDao(db: VodDatabase) = db.availabilityDao()

    @Provides
    @Singleton
    fun tmdbCacheDao(@ApplicationContext context: Context): TmdbCacheDao = DiskTmdbCacheDao(context)
}
