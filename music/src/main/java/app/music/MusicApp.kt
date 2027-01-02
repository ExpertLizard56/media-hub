package app.music

import android.app.Application
import android.content.Context
import app.hub.HubSettings
import app.hub.diagnostics.DeviceReport
import app.hub.diagnostics.DiagnosticsUploader
import app.hub.diagnostics.EventLog
import app.hub.image.HubImageLoader
import app.hub.net.NetworkWatch
import app.hub.update.Updater
import app.music.download.DownloadStore
import app.music.player.PlayerConnection
import app.music.player.QueueMemory
import app.music.repository.LibraryRepository
import app.music.repository.SmartShuffle
import app.music.settings.CollectionStore
import app.music.settings.ListeningHistory
import app.music.source.hub.HubFetches
import app.music.source.hub.HubLibrarySource
import app.music.source.hub.HubWaveforms
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** The one place the app's parts are made and wired together. */
class AppContainer(context: Context) {
    /** Which Media Hub this device uses, saved on it by pairing (no hub is built in). */
    val hubSettings = HubSettings(context)
    val hub = hubSettings.hub()

    val http: OkHttpClient = hub.configure(
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("User-Agent", "Music/${BuildConfig.VERSION_NAME}").build(),
                )
            },
    ).build()

    val library = LibraryRepository(listOf(HubLibrarySource(hub, http)), context.filesDir)
    val collection = CollectionStore(context.filesDir)

    /** What's been heard and skipped, for the smart shuffle; on the phone only, never shown. */
    val history = ListeningHistory(context.filesDir)
    val downloads = DownloadStore(context.filesDir, http)
    val waves = HubWaveforms(http, context.filesDir)

    /** New music from Usenet, through the hub (NZBgeek and TorBox). */
    val fetches = HubFetches(hub, http)

    /** This phone's log, to the hub (diagnostics/<id>/), so problems on it can be seen from the PC. */
    val diagnostics = DiagnosticsUploader(context, http, hub, BuildConfig.VERSION_NAME, nameSuffix = " (Music)")

    init {
        // A device readied for travel at home: pairs itself while the hub's home pairing window is open.
        hubSettings.pairAtHome(http, diagnostics.boxId, diagnostics.boxName)
    }
    val player = PlayerConnection(context, QueueMemory(context)).apply {
        resolve = library::track
        localFile = downloads::localFile
        shuffleStart = { tracks ->
            val liked = collection.state.value.liked.toHashSet()
            SmartShuffle.first(tracks.map { it.id }, history::entry, { it in liked })
        }
    }
    val updater = Updater(
        context,
        http,
        hub,
        updateUrl = "${Updater.GITHUB}/music/update.json",
        apkPrefix = "music",
        installedVersion = BuildConfig.VERSION_CODE,
        deviceId = { diagnostics.boxId },
    )
}

class MusicApp :
    Application(),
    SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        EventLog.init(this, tag = "Music")
        // The phone, its network and sound outputs, past exits and crashes: the same report as the TV boxes'.
        DeviceReport.start(this, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        NetworkWatch.start(this)
        container = AppContainer(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        DeviceReport.onTrimMemory(this, level)
    }

    /** Covers load over the app's own client, so they come from the hub away from home too. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = HubImageLoader.create(
        context,
        { container.http },
    )
}
