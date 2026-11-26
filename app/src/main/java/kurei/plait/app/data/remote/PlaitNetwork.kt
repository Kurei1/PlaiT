package kurei.plait.app.data.remote

import kurei.plait.app.data.AppSettings
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class DataLimitExceededException : IOException("Mobile data limit reached")

/**
 * Central network gatekeeper initialized FIRST in [kurei.plait.app.PlaiTApplication.onCreate].
 * Every HTTP client in the app (Coil3 images, NewPipeExtractor, TrackDownloader, SearchEngine,
 * NotificationRepository, PlaitUpdateManager, CoverCalibrator, shortlink resolver) routes through
 * this shared [OkHttpClient] so the data counter & limiter stay ahead of everything.
 */
object PlaitNetwork {
    @Volatile
    private var appSettings: AppSettings? = null

    fun init(settings: AppSettings) {
        appSettings = settings
        settings.syncTrafficStatsNow()
    }

    fun isLimitBlocked(): Boolean {
        val s = appSettings ?: return false
        s.syncTrafficStatsNow()
        return s.isLimitBlocked()
    }

    fun syncNow() {
        appSettings?.syncTrafficStatsNow()
    }

    private val gatekeeperInterceptor = Interceptor { chain ->
        val s = appSettings
        s?.syncTrafficStatsNow()
        if (s != null && s.isLimitBlocked()) {
            throw DataLimitExceededException()
        }
        try {
            val response: Response = chain.proceed(chain.request())
            s?.syncTrafficStatsNow()
            response
        } finally {
            s?.syncTrafficStatsNow()
        }
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(gatekeeperInterceptor)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val imageDataSaverInterceptor = Interceptor { chain ->
        val s = appSettings
        if (s != null && s.useCacheOnlyImages()) {
            throw IOException("Data Saver: cache-only images enabled")
        }
        var req = chain.request()
        if (s != null && s.useLighterThumbnails()) {
            val orig = req.url.toString()
            val lighter = orig
                .replace("/maxresdefault.jpg", "/mqdefault.jpg")
                .replace("/sddefault.jpg", "/mqdefault.jpg")
                .replace("/hqdefault.jpg", "/mqdefault.jpg")
                .replace("-t500x500.", "-large.")
                .replace("-original.", "-large.")
            if (lighter != orig) {
                req = req.newBuilder().url(lighter).build()
            }
        }
        chain.proceed(req)
    }

    /** Dedicated OkHttpClient for Coil3 image loading (inherits gatekeeper + applies Data Saver image rules). */
    val imageClient: OkHttpClient by lazy {
        client.newBuilder()
            .addInterceptor(imageDataSaverInterceptor)
            .build()
    }

    val noRedirectClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }
}
