package mihon.app.di

import aniyomi.source.js.JsProjectRepository
import android.content.Context
import animiru.domain.player.service.AdvancedPlayerPreferences
import animiru.domain.player.service.AudioPreferences
import animiru.domain.player.service.ControlBindingPreferences
import animiru.domain.player.service.DecoderPreferences
import animiru.domain.player.service.GesturePreferences
import animiru.domain.player.service.PlayerPreferences
import animiru.domain.player.service.SubtitlePreferences
import animiru.feature.cast.CastProxyServerService
import aniyomi.core.common.torrent.TorrentPreferences
import aniyomi.core.common.torrent.TorrentServerApi
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metrox.viewmodel.MetroViewModelFactory
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import eu.kanade.domain.anime.interactor.UpdateAnime
import eu.kanade.domain.anime.interactor.IsAdultContent
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.track.interactor.TrackEpisode
import eu.kanade.domain.connection.SyncPreferences
import eu.kanade.domain.connection.service.ConnectionPreferences
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.track.service.DelayedTrackingUpdateJob
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.cache.CacheEncryption
import eu.kanade.tachiyomi.data.cache.VideoFrameCache
import eu.kanade.tachiyomi.data.coil.DownloadedCover
import eu.kanade.tachiyomi.data.connection.ConnectionManager
import eu.kanade.tachiyomi.data.connection.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connection.syncmiru.SyncDataJob
import eu.kanade.tachiyomi.data.connection.syncmiru.service.GoogleDriveService
import eu.kanade.tachiyomi.data.decoy.DecoySwitch
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.EncryptedDownloadFinder
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.MetadataUpdateJob
import eu.kanade.tachiyomi.data.queue.QueueFillJob
import eu.kanade.tachiyomi.data.notification.NotificationContentGate
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.player.service.HttpServerService
import eu.kanade.tachiyomi.data.torrent.service.TorrentServerService
import eu.kanade.tachiyomi.data.track.TrackerManager
// AM (TRASH)
import eu.kanade.tachiyomi.data.trash.TrashCleanupJob
import eu.kanade.tachiyomi.data.updater.AppUpdateChecker
import eu.kanade.tachiyomi.data.vault.AppPassword
import eu.kanade.tachiyomi.data.vault.PasswordAdvice
import eu.kanade.tachiyomi.data.vault.Vault
import eu.kanade.tachiyomi.data.vault.VaultBackups
import eu.kanade.tachiyomi.data.vault.VaultFiles
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.util.ExtensionInstallActivity
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.network.SourceRequestBudget
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegateImpl
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.player.ExternalIntents
import eu.kanade.tachiyomi.ui.player.PlayerActivity
import eu.kanade.tachiyomi.ui.player.PlayerViewModel
import eu.kanade.tachiyomi.ui.player.loader.EpisodeLoader
import eu.kanade.tachiyomi.ui.player.loader.HosterLoader
import eu.kanade.tachiyomi.ui.player.mpv.MPVPlayer
import eu.kanade.tachiyomi.ui.player.RecentPositionManager
import eu.kanade.tachiyomi.ui.player.domain.BrightnessManager
import eu.kanade.tachiyomi.ui.setting.track.BaseOAuthLoginActivity
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.CrashLogUtil
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.core.metro.IsDebugBuild
import mihon.domain.extension.interactor.GetExtensionStoreCountAsFlow
import mihon.domain.source.interactor.UpdateAnimeFromRemote
import tachiyomi.core.common.cache.CacheFiles
import tachiyomi.core.common.storage.AndroidStorageFolderProvider
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.episode.interactor.GetEpisodesByAnimeId
import tachiyomi.domain.episode.interactor.UpdateEpisode
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.anime.interactor.GetCustomAnimeInfo
import tachiyomi.domain.anime.interactor.GetFavorites
import tachiyomi.domain.anime.interactor.ResetViewerFlags
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.ResetCategoryFlags
import tachiyomi.domain.custombutton.interactor.GetCustomButtons
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.track.interactor.InsertTrack
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.image.LocalEpisodeThumbnailManager

@DependencyGraph(
    scope = AppScope::class,
    bindingContainers = [AppBindings::class],
)
interface AppGraph : ViewModelGraph {
    fun inject(app: App)
    fun inject(mainActivity: MainActivity)
    fun inject(playerActivity: PlayerActivity)
    fun inject(webViewActivity: WebViewActivity)
    fun inject(baseOAuthLoginActivity: BaseOAuthLoginActivity)
    fun inject(libraryUpdateJob: LibraryUpdateJob)
    fun inject(metadataUpdateJob: MetadataUpdateJob)
    // AM (PLAYBACK_QUEUE)
    fun inject(queueFillJob: QueueFillJob)
    fun inject(backupRestoreJob: BackupRestoreJob)
    fun inject(backupCreateJob: BackupCreateJob)
    fun inject(delayedTrackingUpdateJob: DelayedTrackingUpdateJob)
    fun inject(downloadJob: DownloadJob)
    // AM (TRASH)
    fun inject(trashCleanupJob: TrashCleanupJob)
    fun inject(notificationReceiver: NotificationReceiver)
    fun inject(notificationReceiver: SecureActivityDelegateImpl)
    fun inject(extensionInstallActivity: ExtensionInstallActivity)

    // AM -->
    fun inject(discordRPCService: DiscordRPCService)
    fun inject(syncDataJob: SyncDataJob)
    fun inject(httpServerService: HttpServerService)
    fun inject(torrentServerService: TorrentServerService)
    fun inject(castProxyServerService: CastProxyServerService)
    // <-- AM

    val context: Context

    val viewModelFactory: MetroViewModelFactory

    val basePreferences: BasePreferences
    val uiPreferences: UiPreferences
    val networkPreferences: NetworkPreferences
    val libraryPreferences: LibraryPreferences
    val sourcePreferences: SourcePreferences
    val trackPreferences: TrackPreferences
    // AM (SCROLLER_MARKS_SEEN)
    val trackEpisode: TrackEpisode
    val backupPreferences: BackupPreferences
    val storagePreferences: StoragePreferences
    val securityPreferences: SecurityPreferences

    // AM (ADULT_NOTIFICATIONS): for the player's holder and service, which are
    // built outside injection.
    val notificationContentGate: NotificationContentGate
    val isAdultContent: IsAdultContent
    val downloadPreferences: DownloadPreferences

    // AM -->
    val playerPreferences: PlayerPreferences
    val gesturePreferences: GesturePreferences
    // AM (CONTROL_BINDINGS)
    val controlBindingPreferences: ControlBindingPreferences

    // AM (A_A_ONE_DISPATCHER_FOR_A_CARD): the control rows, for the feed's
    // expanded view - see ScrollerFullscreenPlayer.
    val getCustomButtons: GetCustomButtons
    val decoderPreferences: DecoderPreferences
    val subtitlePreferences: SubtitlePreferences
    val audioPreferences: AudioPreferences
    val torrentPreferences: TorrentPreferences
    val advancedPlayerPreferences: AdvancedPlayerPreferences
    val connectionPreferences: ConnectionPreferences
    val syncPreferences: SyncPreferences
    // <-- AM

    val crashLogUtil: CrashLogUtil

    val downloadManager: DownloadManager

    val updateChecker: AppUpdateChecker

    val trustExtension: TrustExtension

    val sourceManager: SourceManager

    // AM (JS_PROJECT_SOURCES) -->
    val jsProjectRepository: JsProjectRepository
    // <-- AM (JS_PROJECT_SOURCES)

    val trackerManager: TrackerManager
    val extensionManager: ExtensionManager
    val downloadCache: DownloadCache

    val json: Json
    val networkHelper: NetworkHelper

    // AM (A_BROWSE_HAS_A_REQUEST_BUDGET)
    val sourceRequestBudget: SourceRequestBudget

    val getFavorites: GetFavorites
    val getCategories: GetCategories
    val resetViewerFlags: ResetViewerFlags
    val resetCategoryFlags: ResetCategoryFlags
    val addTracks: AddTracks
    val insertTrack: InsertTrack

    val getExtensionStoreCountAsFlow: GetExtensionStoreCountAsFlow

    // AM -->
    val protoBuf: ProtoBuf
    val androidStorageFolderProvider: AndroidStorageFolderProvider
    val connectionManager: ConnectionManager
    val storageManager: StorageManager
    val downloadProvider: DownloadProvider

    // AM (DOWNLOADS_HAVE_THEIR_PICTURES)
    val downloadedCover: DownloadedCover

    // AM (THUMBNAIL_ON_DEMAND)
    val videoFrameCache: VideoFrameCache

    // AM (ENCRYPTED_DOWNLOADS) -->
    val vault: Vault
    val vaultFiles: VaultFiles
    val vaultBackups: VaultBackups
    val appPassword: AppPassword
    val passwordAdvice: PasswordAdvice
    val decoySwitch: DecoySwitch
    val cacheFiles: CacheFiles
    val cacheEncryption: CacheEncryption
    val encryptedDownloadFinder: EncryptedDownloadFinder
    // <-- AM (ENCRYPTED_DOWNLOADS)
    val googleDriveService: GoogleDriveService
    val torrentServerApi: TorrentServerApi
    val getAnime: GetAnime
    // AM (BACKGROUND_SKIP_FIX) -->
    // Exposed for PlayerMediaHolder's constructor defaults - see that class's
    // own AM (BACKGROUND_SKIP_FIX) tag.
    val getEpisode: GetEpisode
    // AM (SCROLLER_WRITES_WATCH_PROGRESS) -->
    val updateEpisode: UpdateEpisode
    val upsertHistory: UpsertHistory
    // <-- AM (SCROLLER_WRITES_WATCH_PROGRESS)
    val coverManager: LocalCoverManager
    val episodeThumbnailManager: LocalEpisodeThumbnailManager
    // <-- AM (BACKGROUND_SKIP_FIX)
    val externalIntents: ExternalIntents
    val brightnessManager: BrightnessManager
    val getCustomAnimeInfo: GetCustomAnimeInfo
    val recentPositionManager: RecentPositionManager
    // AM (SERVICE_OWNED_VIEWMODEL) -->
    // Exposed directly (not via the standard viewModelFactory multibinding dispatch)
    // so PlayerActivity's PlayerMediaHolder reuse-or-construct logic can call
    // create(SavedStateHandle) manually, outside the normal ViewModelProvider/
    // CreationExtras flow - see PlayerMediaHolder's own doc comment for why this
    // ViewModel needs to survive across Activity instances rather than being tied
    // to a single one's ViewModelStore.
    val playerViewModelFactory: PlayerViewModel.Factory
    // <-- AM (SERVICE_OWNED_VIEWMODEL)
    // AM (BROWSE_SCROLLER) -->
    // The browse scroller builds its own mpv instance and resolves its own
    // videos, outside any ViewModel - see ScrollerPlayer's doc comment for why
    // it cannot share the service-owned player.
    val mpvPlayerFactory: MPVPlayer.Factory
    val episodeLoader: EpisodeLoader
    val hosterLoader: HosterLoader
    val updateAnime: UpdateAnime
    // AM (BROWSE_SCROLLER_OPENS_PLAYER): a card expanded to the real player
    // needs a persisted episode for it to play, which is the one thing the
    // feed deliberately never creates while scrolling - see ClipVideoResolver.
    val updateAnimeFromRemote: UpdateAnimeFromRemote
    val getEpisodesByAnimeId: GetEpisodesByAnimeId
    // <-- AM (BROWSE_SCROLLER)
    // <-- AM

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(@Provides context: Context, @Provides @IsDebugBuild isDebugBuild: Boolean): AppGraph
    }
}
