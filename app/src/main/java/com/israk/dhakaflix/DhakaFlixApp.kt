package com.israk.dhakaflix

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.israk.dhakaflix.data.AppSettings
import com.israk.dhakaflix.data.LibraryRepository
import com.israk.dhakaflix.data.db.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.asCoroutineDispatcher

class DhakaFlixApp : Application(), ImageLoaderFactory {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 1 GB TV sticks and other low-RAM devices: background work is kept gentler there. */
    val lowEnd: Boolean by lazy {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        am.isLowRamDevice || am.memoryClass <= 192 || Runtime.getRuntime().availableProcessors() <= 4 &&
            android.os.Build.VERSION.SDK_INT <= 28
    }

    /**
     * Threads for the long background jobs (library update, TMDB matching, poster scan). They run at
     * background priority, so on a TV stick they only use the CPU the screen isn't using — the D-pad and
     * animations stay smooth while the library fills.
     */
    val background: kotlinx.coroutines.CoroutineDispatcher by lazy {
        val n = if (lowEnd) 2 else 4
        java.util.concurrent.Executors.newFixedThreadPool(n) { r ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                r.run()
            }, "dfx-bg").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    }
    lateinit var http: OkHttpClient
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var db: AppDatabase
        private set
    lateinit var library: LibraryRepository
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        http = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        settings = AppSettings(this)
        db = AppDatabase.create(this)
        library = LibraryRepository(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(http)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.18).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(250L * 1024 * 1024).build() }
        .crossfade(false) // decoding + fading every poster while scrolling stutters on TV sticks
        // half the memory per poster on 1 GB sticks (fewer long garbage-collection pauses while scrolling)
        .allowRgb565(lowEnd)
        .respectCacheHeaders(false)
        .build()

    companion object {
        lateinit var instance: DhakaFlixApp
            private set
    }
}
