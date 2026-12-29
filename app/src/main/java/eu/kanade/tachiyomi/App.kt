package eu.kanade.tachiyomi

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.webkit.WebView
import androidx.core.content.ContextCompat
// AM (A_A_WEBVIEW_LOGIN_OUTLIVES_THE_PROCESS)
import android.webkit.CookieManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import animiru.domain.player.model.QueueCleaning
import animiru.domain.player.service.PlayerPreferences
import aniyomi.domain.queue.repository.QueueRepository
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.util.DebugLogger
import dev.mihon.injekt.patchInjekt
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.createGraphFactory
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connection.SyncPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.tachiyomi.crash.CrashActivity
import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import eu.kanade.tachiyomi.data.cache.BackgroundCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.coil.AnimeCoverKeyer
import eu.kanade.tachiyomi.data.coil.AnimeImageFetcher
import eu.kanade.tachiyomi.data.coil.AnimeKeyer
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.EncryptedPictureFetcher
import eu.kanade.tachiyomi.data.coil.VideoFrameFetcher
import eu.kanade.tachiyomi.data.connection.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connection.syncmiru.SyncDataJob
import eu.kanade.tachiyomi.data.media.PlaybackPace
import eu.kanade.tachiyomi.data.media.PlaybackViewport
import eu.kanade.tachiyomi.data.notification.NotificationContentRefresher
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.ProcessName
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import okio.Path.Companion.toOkioPath
import logcat.LogcatLogger
import mihon.app.di.AppGraph
import mihon.app.di.injekt.MetroInteropModule
import mihon.core.metro.GraphProvider
import mihon.core.migration.Migration
import mihon.core.migration.Migrator
import org.conscrypt.Conscrypt
import tachiyomi.cast.CastManager
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.CustomAnimeInfoHolder
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.WidgetManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import java.security.Security

class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory, GraphProvider<AppGraph> {

    // AM (DUMMY_PASSWORD) -->
    @Volatile
    private var currentGraph: AppGraph? = null

    override val graph: AppGraph
        get() = currentGraph ?: synchronized(this) { currentGraph ?: createGraph().also { currentGraph = it } }

    private fun createGraph(): AppGraph =
        createGraphFactory<AppGraph.Factory>().create(context = this, isDebugBuild = isDebugBuildType)

    /** For what goes by the settings of [graph], for as long as that is the one. */
    private var graphScope = MainScope()
    // <-- AM (DUMMY_PASSWORD)

    @Inject private lateinit var preferenceStore: PreferenceStore

    @Inject private lateinit var basePreferences: BasePreferences

    @Inject private lateinit var networkPreferences: NetworkPreferences

    @Inject private lateinit var uiPreferences: UiPreferences

    // AM (PLAYBACK_QUEUE): playerPreferences is already injected below, for
    // the cast setup.
    @Inject private lateinit var queueRepository: QueueRepository

    @Inject private lateinit var coverCache: CoverCache

    @Inject private lateinit var networkHelper: NetworkHelper

    @Inject private lateinit var sourceManager: SourceManager

    @Inject private lateinit var widgetManager: WidgetManager

    // AM (ADULT_NOTIFICATIONS)
    @Inject private lateinit var notificationContentRefresher: NotificationContentRefresher

    @Inject private lateinit var injektMetroInteropModule: MetroInteropModule

    @Inject private lateinit var migrations: Set<Migration>

    // AM -->
    @Inject private lateinit var backgroundCache: BackgroundCache
    // <-- AM

    // AM (SYNC) -->
    @Inject private lateinit var syncPreferences: SyncPreferences
    // <-- AM (SYNC)

    // AM (CAST) -->
    @Inject private lateinit var castManager: CastManager

    @Inject private lateinit var playerPreferences: PlayerPreferences
    // <-- AM (CAST)

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()

        // Must run before the graph is built, since injecting dependencies initializes WebView and the
        // suffix can't be set once a provider exists in the process. Secondary processes die otherwise.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val process = getProcessName()
            if (packageName != process) WebView.setDataDirectorySuffix(process)
        }

        // AM (USABLE_QUALITY) -->
        PlaybackViewport.install(this)
        PlaybackPace.install(this)
        // <-- AM (USABLE_QUALITY)
        // AM (DUMMY_PASSWORD)
        installGraph()
        // AM (DUMMY_PASSWORD): before anything looks at whether Vidi is locked.
        if (packageName == ProcessName.current()) graph.decoySwitch.onProcessStart()

        GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)

        // TLS 1.3 support for Android < 10
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        setupNotificationChannels()

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        // AM (LOCK_FOLLOWS_USE) -->
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        // <-- AM (LOCK_FOLLOWS_USE)

        // AM (WEBVIEW_CACHE_TRIM)
        ProcessLifecycleOwner.get().lifecycleScope.launchIO { trimWebViewCacheIfOversized() }

        // AM (DUMMY_PASSWORD)
        followSettings()

        if (!LogcatLogger.isInstalled) {
            val minLogPriority = when {
                networkPreferences.verboseLogging.get() -> LogPriority.VERBOSE
                BuildConfig.DEBUG -> LogPriority.DEBUG
                else -> LogPriority.INFO
            }
            LogcatLogger.install()
            LogcatLogger.loggers += AndroidLogcatLogger(minLogPriority)
        }

        initializeMigrator()
    }

    // AM (DUMMY_PASSWORD) -->
    /** Puts [graph] where the parts of Vidi that are not given what they need go to look for it. */
    private fun installGraph() {
        graph.inject(this)
        // AM (CUSTOM_INFORMATION)
        CustomAnimeInfoHolder.init(graph.getCustomAnimeInfo)
        setupInjekt()
    }

    /**
     * Has everything be made anew, from the settings and library that [Decoy] says by now. In
     * the same process, as starting another takes seconds. On the main thread, with nothing
     * on screen or playing that is to be used after.
     */
    @OptIn(DelicateCoilApi::class)
    fun startOver() {
        graphScope.cancel()
        graphScope = MainScope()
        graph.videoFrameCache.close()
        currentGraph = createGraph()
        installGraph()
        // It is made of parts of the last one, and holds the pictures it showed.
        val images = SingletonImageLoader.get(this)
        SingletonImageLoader.reset()
        images.memoryCache?.clear()
        followSettings()
        initializeMigrator()
    }

    private fun followSettings() {
        val scope = graphScope
        // <-- AM (DUMMY_PASSWORD)

        // AM (ENCRYPTED_CACHE)
        graph.cacheEncryption.start()

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode.changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    notify(
                        Notifications.ID_INCOGNITO_MODE,
                        Notifications.CHANNEL_INCOGNITO_MODE,
                    ) {
                        setContentTitle(stringResource(MR.strings.pref_incognito_mode))
                        setContentText(stringResource(MR.strings.notification_incognito_text))
                        setSmallIcon(R.drawable.ic_glasses_24dp)
                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        // AM (PLAYBACK_QUEUE) -->
        // "Clear on close" means clear on the next fresh start. There is no
        // close to hook: the process can be killed at any time, so the only
        // reliable signal that the user has finished with a queue is the app
        // starting again with no session behind it - which is exactly here,
        // in a process that has just been created.
        if (playerPreferences.queueCleaning.get() == QueueCleaning.CLEAR_ON_CLOSE) {
            scope.launchIO { queueRepository.clear() }
        }
        // <-- AM (PLAYBACK_QUEUE)

        setAppCompatDelegateThemeMode(uiPreferences.themeMode.get())

        // Updates widget update
        widgetManager.init(scope)

        // AM (ADULT_NOTIFICATIONS): notifications already posted follow the setting.
        notificationContentRefresher.init(scope)

        // AM (SYNC) -->
        startSyncJob(syncPreferences.getSyncTriggerOptions().syncOnAppStart)
        // <-- AM (SYNC)

        // AM --> (CAST)
        if (playerPreferences.enableCast.get()) {
            castManager.initialize(this)
        }
        // <-- AM (CAST)
    }

    private fun setupInjekt() {
        patchInjekt()
        Injekt.addSingleton<Application>(this)
        Injekt.addSingleton<Context>(this)
        Injekt.importModule(injektMetroInteropModule)
    }

    private fun initializeMigrator() {
        val preference = preferenceStore.getInt(Preference.appStateKey("last_version_code"), 0)
        logcat {
            "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE} with ${migrations.size} migration(s)"
        }
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            // AM (DUMMY_PASSWORD): these are for the real settings, and wait until those are used.
            migrations = if (Decoy.isActive(this)) emptyList() else migrations.toList(),
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    // AM (WEBVIEW_CACHE_TRIM) -->
    /**
     * Deletes the WebView HTTP cache when it has grown past [WEBVIEW_CACHE_LIMIT_BYTES].
     *
     * The Cloudflare bypass drives a real WebView, which keeps its own HTTP cache
     * in cacheDir/WebView and manages it to its own ideas of size - hundreds of
     * megabytes in practice. Nothing in the app touched it except the manual
     * button in Advanced settings, so it only ever grew.
     *
     * At startup rather than continuously, and all-or-nothing rather than an LRU
     * trim: the directory is WebView's own private format and picking files out
     * of it is not something to do behind its back. Before any WebView exists in
     * the process is the one moment deleting it is simply a cold cache, so a
     * session keeps whatever working set it builds and only a later launch pays
     * for the reset. The threshold means an ordinary session never pays at all.
     */
    private fun trimWebViewCacheIfOversized() {
        try {
            val dir = cacheDir.resolve(WEBVIEW_CACHE_DIR)
            if (!dir.isDirectory) return
            val size = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            // AM (ENCRYPTED_CACHE): WebView's cannot be, so it is not kept.
            if (size < WEBVIEW_CACHE_LIMIT_BYTES && !graph.cacheFiles.isOn) return
            logcat(LogPriority.INFO) { "WEBVIEW_CACHE_TRIM clearing ${size / 1024 / 1024}MB" }
            dir.deleteRecursively()
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "WEBVIEW_CACHE_TRIM failed" }
        }
    }
    // <-- AM (WEBVIEW_CACHE_TRIM)

    private val imageDiskCache by lazy {
        DiskCache.Builder()
            // AM (ENCRYPTED_CACHE)
            .fileSystem(graph.cacheFiles.disposableFileSystem)
            .directory(cacheDir.resolve(IMAGE_DISK_CACHE_DIR).toOkioPath())
            .maxSizeBytes(IMAGE_DISK_CACHE_BYTES)
            .build()
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(this).apply {
            val callFactoryLazy = lazy { networkHelper.client }
            // AM (ENCRYPT_ONE)
            val vaultFilesLazy = lazy { graph.vaultFiles }
            // AM (THUMBNAIL_ON_DEMAND) -->
            val downloadProviderLazy = lazy { graph.downloadProvider }
            val videoFrameFactory = VideoFrameFetcher.Factory(
                frameCacheLazy = lazy { graph.videoFrameCache },
                downloadProviderLazy = downloadProviderLazy,
                // AM (ENCRYPTED_DOWNLOADS)
                vaultFilesLazy = vaultFilesLazy,
            )
            // <-- AM (THUMBNAIL_ON_DEMAND)
            // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
            val downloadedCoverLazy = lazy { graph.downloadedCover }
            components {
                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Fetcher.Factory
                add(BufferedSourceFetcher.Factory())
                add(
                    AnimeImageFetcher.AnimeCoverFactory(
                        callFactoryLazy,
                        coverCache,
                        graph.cacheFiles,
                        sourceManager,
                        videoFrameFactory,
                        // AM (ENCRYPT_ONE)
                        vaultFilesLazy,
                        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                        downloadedCoverLazy,
                    ),
                )
                add(
                    AnimeImageFetcher.AnimeFactory(
                        callFactoryLazy,
                        coverCache,
                        graph.cacheFiles,
                        backgroundCache,
                        sourceManager,
                        videoFrameFactory,
                        // AM (ENCRYPT_ONE)
                        vaultFilesLazy,
                        // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
                        downloadProviderLazy,
                        downloadedCoverLazy,
                    ),
                )
                // AM (THUMBNAIL_ON_DEMAND)
                add(videoFrameFactory)
                // AM (ENCRYPT_ONE)
                add(EncryptedPictureFetcher.Factory(vaultFilesLazy))
                // Keyer
                add(AnimeCoverKeyer(coverCache))
                add(AnimeKeyer())
            }

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(context)
                    .build(),
            )

            // AM (COIL_DISK_CACHE_BOUNDED) -->
            // There was no diskCache() call here at all, so Coil fell back to its
            // own default singleton cache - cacheDir/image_cache, sized at 2% of
            // the volume. That is a ceiling of several gigabytes on a large phone,
            // chosen by Coil with no idea what this app stores, and nothing in the
            // app was aware the directory existed.
            //
            // Library covers are moved out into CoverCache by AnimeImageFetcher,
            // so what accumulates here is everything else: browse and search
            // results, episode thumbnails, backgrounds, tracker and Discord
            // artwork. That is genuinely a cache - re-fetchable, worth keeping,
            // worth bounding - so it gets a fixed size rather than a share of
            // whatever free space happens to exist.
            // AM (DUMMY_PASSWORD): the same one for the next loader, see startOver.
            diskCache(imageDiskCache)
            // <-- AM (COIL_DISK_CACHE_BOUNDED)

            // AM (ENCRYPTED_CACHE): for the files whose path is all that is known of them.
            fileSystem(graph.cacheFiles.fileSystem)

            crossfade((300 * this@App.animatorDurationScale).toInt())
            allowRgb565(DeviceUtil.isLowRamDevice(this@App))
            if (networkPreferences.verboseLogging.get()) logger(DebugLogger())

            // Coil spawns a new thread for every image load by default
            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(8))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(3))
        }
            .build()
    }

    override fun onStart(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStart()
        // AM (ENCRYPTED_DOWNLOADS): once the lock has decided, which this goes by.
        graph.vault.resume()
        // AM (ENCRYPTED_BACKUPS)
        graph.vaultBackups.start()
        // AM (DISCORD_RPC) -->
        DiscordRPCService.start(applicationContext)
        // <-- AM (DISCORD_RPC)
        // AM (SYNC) -->
        startSyncJob(syncPreferences.getSyncTriggerOptions().syncOnAppResume)
        // <-- AM (SYNC)
    }

    override fun onStop(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStopped()
        // AM (ENCRYPTED_DOWNLOADS)
        graph.vault.pause()
        // AM (A_A_WEBVIEW_LOGIN_OUTLIVES_THE_PROCESS) -->
        // Cookies are the app's only record of being signed in to a source -
        // AndroidCookieJar is a thin wrapper over the WebView's own store, so
        // this is one set of cookies shared by the WebView and OkHttp - and
        // nothing ever asked for them to be written to disk. CookieManager
        // keeps them in memory and persists on a schedule of its own, so a
        // process killed in the background before that happened came back
        // signed out of whatever had just been signed into. Here because this
        // is the last point the app is told about before it can be killed.
        runCatching { CookieManager.getInstance().flush() }
        // <-- AM (A_A_WEBVIEW_LOGIN_OUTLIVES_THE_PROCESS)
        // AM (DISCORD_RPC) -->
        DiscordRPCService.stop(applicationContext, 10000L)
        // <-- AM (DISCORD_RPC)
        // AM (SYNC) -->
        startSyncJob(syncPreferences.getSyncTriggerOptions().syncOnAppStart)
        // <-- AM (SYNC)
    }

    override fun getPackageName(): String {
        try {
            // Override the value passed as X-Requested-With in WebView requests
            val stackTrace = Thread.currentThread().stackTrace
            val isChromiumCall = stackTrace.any { trace ->
                trace.className.lowercase() in setOf("org.chromium.base.buildinfo", "org.chromium.base.apkinfo") &&
                    trace.methodName.lowercase() in setOf("getall", "getpackagename", "<init>")
            }

            if (isChromiumCall) return WebViewUtil.spoofedPackageName(applicationContext)
        } catch (_: Exception) {
        }

        return super.getPackageName()
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    // AM (LOCK_FOLLOWS_USE) -->
    // Registered for the life of the process: the app lock is timed from the
    // phone's screen going off while something plays in the background.
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> SecureActivityDelegate.onScreenOff()
                Intent.ACTION_SCREEN_ON -> SecureActivityDelegate.onScreenOn()
            }
        }
    }
    // <-- AM (LOCK_FOLLOWS_USE)

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            basePreferences.incognitoMode.set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }

    // AM (SYNC) -->
    private fun startSyncJob(syncTriggerOption: Boolean) {
        if (syncPreferences.isSyncEnabled() && syncTriggerOption) {
            SyncDataJob.startNow(this@App.applicationContext.workManager)
        }
    }
    // <-- AM (SYNC)
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"

// AM (COIL_DISK_CACHE_BOUNDED) -->
/** Coil's on-disk image cache - the directory name Coil itself defaults to. */
private const val IMAGE_DISK_CACHE_DIR = "image_cache"

/**
 * Fixed rather than a share of the volume: this holds thumbnails and artwork, and
 * what makes it useful is covering a browsing session, not scaling with the size
 * of the phone.
 */
private const val IMAGE_DISK_CACHE_BYTES = 192L * 1024 * 1024
// <-- AM (COIL_DISK_CACHE_BOUNDED)

// AM (WEBVIEW_CACHE_TRIM) -->
/** WebView's own HTTP cache, named by the platform. */
private const val WEBVIEW_CACHE_DIR = "WebView"

/** Above this at startup, the WebView cache is discarded rather than trimmed. */
private const val WEBVIEW_CACHE_LIMIT_BYTES = 64L * 1024 * 1024
// <-- AM (WEBVIEW_CACHE_TRIM)
