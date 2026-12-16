package kurei.plait.app

import android.app.Application
import androidx.room.Room
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kurei.plait.app.data.PlaitRepository
import kurei.plait.app.data.local.PlaitDatabase
import kurei.plait.app.data.remote.OkHttpDownloader
import kurei.plait.app.data.remote.PlaitNetwork
import kurei.plait.app.data.remote.PlaylistFetcher
import kurei.plait.app.data.remote.StreamUrlResolver
import org.schabi.newpipe.extractor.NewPipe

class PlaiTApplication : Application() {
    val settings by lazy { kurei.plait.app.data.AppSettings(this) }

    val streamResolver by lazy { StreamUrlResolver { settings.useLowBitrateAudio() } }

    val database by lazy {
        Room.databaseBuilder(this, PlaitDatabase::class.java, "plait.db")
            .addMigrations(
                PlaitDatabase.MIGRATION_1_2,
                PlaitDatabase.MIGRATION_2_3,
                PlaitDatabase.MIGRATION_3_4,
                PlaitDatabase.MIGRATION_4_5,
                PlaitDatabase.MIGRATION_5_6,
                PlaitDatabase.MIGRATION_6_7,
            )
            .build()
    }

    val fetcher by lazy { PlaylistFetcher() }

    val downloader by lazy { kurei.plait.app.data.remote.TrackDownloader(this, database.dao(), settings) }

    val repository by lazy { PlaitRepository(database, fetcher) }

    val notificationRepo by lazy { kurei.plait.app.data.remote.NotificationRepository.getInstance(this, settings) }

    override fun onCreate() {
        super.onCreate()
        // Initialize the central data counter & network gatekeeper AHEAD OF EVERYTHING
        PlaitNetwork.init(settings)
        // Route all Coil3 image requests through PlaitNetwork.imageClient (gatekeeper + Data Saver)
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .components {
                    add(OkHttpNetworkFetcherFactory(callFactory = { PlaitNetwork.imageClient }))
                }
                .build()
        }
        // Route all NewPipeExtractor requests through PlaitNetwork.client
        NewPipe.init(OkHttpDownloader(PlaitNetwork.client))
    }
}
