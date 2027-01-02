package app.tv

import android.app.Application
import app.hub.HubSettings
import app.hub.diagnostics.DeviceReport
import app.hub.diagnostics.DiagnosticsUploader
import app.hub.diagnostics.EventLog
import app.hub.image.HubImageLoader
import app.hub.net.NetworkWatch
import app.hub.update.Updater
import app.tv.hub.LoginShare
import app.tv.model.ContentSource
import app.tv.repository.ChannelNumbersFile
import app.tv.repository.ChannelRepository
import app.tv.repository.ListingCache
import app.tv.repository.MyList
import app.tv.repository.OnDemandRepository
import app.tv.repository.SourceCache
import app.tv.repository.WatchProgress
import app.tv.settings.ChannelEditsStore
import app.tv.settings.ChannelSelectionStore
import app.tv.settings.CredentialStore
import app.tv.settings.CustomCategoriesStore
import app.tv.settings.FavoritesStore
import app.tv.settings.ListPositionStore
import app.tv.settings.SectionOrderStore
import app.tv.settings.SourceStore
import app.tv.settings.SubtitleSizeStore
import app.tv.settings.Tuner
import app.tv.source.ondemand.OnDemandSource
import app.tv.source.AddedSources
import app.tv.source.xtream.XtreamApi
import app.tv.source.xtream.XtreamSource
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class TvApp :
    Application(),
    SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        EventLog.init(this, tag = "TV")
        DeviceReport.start(this, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        NetworkWatch.start(this)
        container = AppContainer(this)
    }

    /**
     * Channel logos load through the shared loader (app.hub.image) on the app's own client, without
     * the fade-in: in a long list on the box it would animate every row as it scrolled in.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        HubImageLoader.create(context, { container.http }, crossfade = false)

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        DeviceReport.onTrimMemory(this, level)
    }
}

/** Wires sources to the repository. The only place outside a source that names a source. */
class AppContainer(app: Application) {
    /** Which Media Hub this device uses, saved on it by pairing (no hub is built in). */
    val hubSettings = HubSettings(app)
    val hub = hubSettings.hub()

    /** Shared by the provider API and the player, so both reuse its open connections. */
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "TV/0.1").build())
        }
        .let(hub::configure)
        .build()

    val credentialStore = CredentialStore(app)
    val updater = Updater(
        app,
        http,
        hub,
        updateUrl = "${Updater.GITHUB}/tv/update.json",
        apkPrefix = "tv",
        installedVersion = BuildConfig.VERSION_CODE,
        deviceId = { diagnostics.boxId },
    )
    val diagnostics = DiagnosticsUploader(app, http, hub, BuildConfig.VERSION_NAME)

    init {
        // A device readied for travel at home: pairs itself while the hub's home pairing window is open.
        hubSettings.pairAtHome(http, diagnostics.boxId, diagnostics.boxName)
    }
    val loginShare = LoginShare(http, hub)
    val listPositionStore = ListPositionStore(app)

    /**
     * Settings, HDHomeRun and M3U Playlist (Oct 12). A device from before had the hub's antenna
     * without asking, and keeps it as its tuner.
     */
    val sources = SourceStore(app).also { store ->
        if (store.carriedOver) return@also
        val wasSetUp = credentialStore.load() != null || File(app.filesDir, "listing_cache.json").exists()
        if (store.tuner == null && hub.enabled && wasSetUp) store.tuner = Tuner(hubSettings.homeUrl, throughHub = true)
        store.carriedOver = true
    }

    /** Settings, HDHomeRun's Add: what's at the address typed (AddedSources). */
    suspend fun findTuner(address: String) = AddedSources.findTuner(http, address)

    /** Settings, M3U Playlist's Add: the link, checked (AddedSources). */
    suspend fun checkPlaylist(link: String) = AddedSources.checkPlaylist(http, link)

    /** On Demand: movies and shows, from the Media Hub. */
    val onDemandRepository = OnDemandRepository(OnDemandSource(http, hub), sources)

    /** How big its subtitles are. */
    val subtitleSizeStore = SubtitleSizeStore(app)

    /** What's part way through there; read when On Demand is first opened. */
    val watchProgress by lazy { WatchProgress(File(app.filesDir, "watch_progress.json")) }

    /** The movies and shows on My List. */
    val myList by lazy { MyList(File(app.filesDir, "my_list.json")) }

    // Each source kept while its setting stays the same (a playlist keeps its guide).
    @Volatile private var tunerSource: Pair<Tuner, ContentSource>? = null

    @Volatile private var playlistSource: Pair<String, ContentSource>? = null

    private fun tunerSource(): ContentSource? {
        val tuner = sources.tuner ?: return null
        tunerSource?.takeIf { it.first == tuner }?.let { return it.second }
        return AddedSources.tunerSource(tuner, http, hub, hubSettings.homeUrl).also { tunerSource = tuner to it }
    }

    private fun playlistSource(): ContentSource? {
        val link = sources.playlist ?: return null
        playlistSource?.takeIf { it.first == link }?.let { return it.second }
        return AddedSources.playlistSource(link, http).also { playlistSource = link to it }
    }

    val sectionOrderStore = SectionOrderStore(app)

    val channelRepository = ChannelRepository(
        sources = {
            listOfNotNull(
                credentialStore.load()?.let { XtreamSource(XtreamApi(http, it), it) },
                tunerSource(),
                playlistSource(),
            )
        },
        store = ChannelSelectionStore(app),
        favoritesStore = FavoritesStore(app),
        sectionOrderStore = sectionOrderStore,
        customCategoriesStore = CustomCategoriesStore(app),
        editsStore = ChannelEditsStore(app),
        // A numbers file pushed to this box over adb (repository/ChannelNumbersFile).
        numbersFile = ChannelNumbersFile(
            File(app.getExternalFilesDir(null) ?: app.filesDir, ChannelNumbersFile.NAME),
        ),
        listingCache = ListingCache(File(app.filesDir, "listing_cache.json")),
        sourceCache = SourceCache(app.filesDir),
    )
}
