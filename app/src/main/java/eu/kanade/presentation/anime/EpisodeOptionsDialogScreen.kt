// AY -->
package eu.kanade.presentation.anime

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Input
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.NavigateNext
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cafe.adriel.voyager.core.screen.Screen
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.anime.components.ConfirmQualitySwitchDialog
import eu.kanade.presentation.components.TabbedDialogPaddings
import eu.kanade.presentation.components.encryptionAction
import eu.kanade.presentation.components.encryptionOptionsOf
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.components.QualitySheetHosterContent
import eu.kanade.tachiyomi.ui.player.components.QualitySheetVideoContent
import eu.kanade.tachiyomi.ui.player.components.getChangedAt
import eu.kanade.tachiyomi.ui.player.loader.EpisodeLoader
import eu.kanade.tachiyomi.ui.player.loader.HosterLoader
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.model.Anime
import eu.kanade.tachiyomi.data.media.ResolvedVideoCache
import tachiyomi.domain.episode.interactor.GetEpisode
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import tachiyomi.source.local.isLocal

class EpisodeOptionsDialogScreen(
    private val useExternalDownloader: Boolean,
    private val episodeTitle: String,
    private val episodeId: Long,
    private val animeId: Long,
    private val sourceId: Long,
    // AM (REDOWNLOAD)
    /** Opened on a copy that already exists - see Download.replaceExisting. */
    private val replaceExisting: Boolean = false,
) : Screen {

    @Composable
    override fun Content() {
        val vm = assistedMetroViewModel<EpisodeOptionsDialogViewModel, EpisodeOptionsDialogViewModel.Factory> {
            create(
                episodeId = episodeId,
                animeId = animeId,
                sourceId = sourceId,
                // AM (A_A_A_REPLACEMENT_ASKS_THE_SOURCE)
                replaceExisting = replaceExisting,
            )
        }

        val episode by vm.episode.collectAsState()
        val anime by vm.anime.collectAsState()
        val hosterState by vm.hosterState.collectAsState()
        val hosterExpandedList by vm.hosterExpandedList.collectAsState()
        val selectedHosterVideoIndex by vm.selectedHosterVideoIndex.collectAsState()
        val currentVideo by vm.currentVideo.collectAsState()
        val showAllQualities by vm.showAllQualities.collectAsState()
        // AM (ENCRYPT_ONE)
        val copy by vm.copy.collectAsState()

        EpisodeOptionsDialog(
            // AM (ENCRYPT_ONE)
            copy = copy,
            useExternalDownloader = useExternalDownloader,
            // AM (REDOWNLOAD)
            replaceExisting = replaceExisting,
            episodeTitle = episodeTitle,
            episode = episode,
            anime = anime,
            showAllQualities = showAllQualities,
            resultList = hosterState,
            expandedList = hosterExpandedList,
            currentVideo = currentVideo,
            selectedHosterVideoIndex = selectedHosterVideoIndex,
            onShowAllQualities = vm::onShowAllQualities,
            onClickHoster = vm::onClickHoster,
            onClickVideo = vm::onClickVideo,
            getHosterList = vm::getHosterList,
        )
    }

    companion object {
        var onDismissDialog: () -> Unit = {}
    }
}

@AssistedInject
class EpisodeOptionsDialogViewModel(
    @Assisted episodeId: Long,
    @Assisted animeId: Long,
    @Assisted sourceId: Long,
    // AM (A_A_A_REPLACEMENT_ASKS_THE_SOURCE)
    @Assisted replaceExisting: Boolean,
    private val episodeLoader: EpisodeLoader,
    private val hosterLoader: HosterLoader,
    private val sourceManager: SourceManager,
    private val getEpisode: GetEpisode,
    private val getAnime: GetAnime,
    // AM (ENCRYPT_ONE)
    private val downloadManager: DownloadManager,
) : ViewModel() {

    // AM (ENCRYPT_ONE) -->
    /** What there is on the phone of the episode, whatever becomes of its qualities. */
    data class Copy(
        /** Which there are no qualities of. */
        val isLocal: Boolean,
        val isEncrypted: Boolean,
    )

    private val _copy = MutableStateFlow<Copy?>(null)
    val copy = _copy.asStateFlow()

    private fun copyOf(anime: Anime, episode: Episode): Copy? {
        val isThere = if (anime.isLocal()) {
            downloadManager.isLocalEpisodeDownloaded(episode.url)
        } else {
            downloadManager.isEpisodeDownloaded(
                episode.name,
                episode.scanlator,
                episode.url,
                anime.ogTitle,
                anime.source,
            )
        }
        if (!isThere) return null
        return Copy(anime.isLocal(), downloadManager.isEncrypted(anime.source, episode.url))
    }
    // <-- AM (ENCRYPT_ONE)

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(
            episodeId: Long,
            animeId: Long,
            sourceId: Long,
            // AM (A_A_A_REPLACEMENT_ASKS_THE_SOURCE)
            replaceExisting: Boolean,
        ): EpisodeOptionsDialogViewModel
    }

    private val _hosterState = MutableStateFlow<Result<List<HosterState>>?>(null)
    val hosterState = _hosterState.asStateFlow()
    private val _hosterExpandedList = MutableStateFlow<List<Boolean>>(emptyList())
    val hosterExpandedList = _hosterExpandedList.asStateFlow()
    private val _selectedHosterVideoIndex = MutableStateFlow(Pair(-1, -1))
    val selectedHosterVideoIndex = _selectedHosterVideoIndex.asStateFlow()
    private val _currentVideo = MutableStateFlow<Video?>(null)
    val currentVideo = _currentVideo.asStateFlow()

    private val _episode = MutableStateFlow<Episode?>(null)
    val episode = _episode.asStateFlow()
    private val _anime = MutableStateFlow<Anime?>(null)
    val anime = _anime.asStateFlow()

    @Suppress("ktlint:standard:backing-property-naming")
    private val _hosterList = MutableStateFlow<List<Hoster>>(emptyList())

    @Suppress("ktlint:standard:backing-property-naming")
    private val _source = MutableStateFlow<AnimeSource?>(null)

    private val _showAllQualities = MutableStateFlow(false)
    val showAllQualities = _showAllQualities.asStateFlow()

    init {
        val hasFoundPreferredVideo = AtomicBoolean(false)

        viewModelScope.launchIO {
            val episode = getEpisode.await(episodeId)!!
            val anime = getAnime.await(animeId)!!
            val source = sourceManager.getOrStub(sourceId)

            _episode.update { _ -> episode }
            _anime.update { _ -> anime }
            _source.update { _ -> source }

            // AM (ENCRYPT_ONE)
            val copy = withIOContext { copyOf(getAnime.await(episode.animeId) ?: anime, episode) }
            _copy.value = copy
            if (copy?.isLocal == true) return@launchIO

            val hosterListResult = withIOContext {
                try {
                    Result.success(
                        episodeLoader.getHosters(
                            episode = episode,
                            anime = anime,
                            source = source,
                            // AM (A_A_A_REPLACEMENT_ASKS_THE_SOURCE): a hold on
                            // something already downloaded got a one-row list
                            // holding the file on disk - "download:
                            // content://..." - instead of the source's
                            // qualities, so the sheet that exists to offer
                            // another quality offered the one in hand. It now
                            // shows exactly what the same hold shows on an
                            // episode that is not downloaded.
                            ignoreDownloaded = replaceExisting,
                        ),
                    )
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }

            if (hosterListResult.isFailure) {
                _hosterState.update { _ -> Result.failure(hosterListResult.exceptionOrNull()!!) }
                return@launchIO
            }

            val hosterList = hosterListResult.getOrThrow()
            _hosterList.update { _ -> hosterList }
            _hosterExpandedList.update { _ ->
                List(hosterList.size) { true }
            }

            val initialHosterState = hosterList.map { hoster ->
                if (hoster.videoList == null) {
                    HosterState.Loading(hoster.hosterName)
                } else {
                    val videoList = hoster.videoList!!
                    HosterState.Ready(
                        hoster.hosterName,
                        videoList,
                        List(videoList.size) { Video.State.LOAD_VIDEO },
                    )
                }
            }

            _hosterState.update { _ -> Result.success(initialHosterState) }

            try {
                hosterList.mapIndexed { hosterIdx, hoster ->
                    async {
                        val hosterState = episodeLoader.loadHosterVideos(source, hoster)

                        _hosterState.updateAt(hosterIdx, hosterState)

                        if (hosterState is HosterState.Ready) {
                            val prefIndex = hosterState.videoList.indexOfFirst { it.preferred }
                            if (prefIndex != -1) {
                                if (hasFoundPreferredVideo.compareAndSet(false, true)) {
                                    val success =
                                        loadVideo(source, hosterState.videoList[prefIndex], hosterIdx, prefIndex)
                                    if (!success) {
                                        hasFoundPreferredVideo.set(false)
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()

                if (hasFoundPreferredVideo.compareAndSet(false, true)) {
                    if (selectedHosterVideoIndex.value == Pair(-1, -1)) {
                        // AM (ENCRYPT_ONE): the sheet can stay open without qualities.
                        val hosterStateList = hosterState.value?.getOrNull() ?: return@launchIO
                        val (hosterIdx, videoIdx) = hosterLoader.selectBestVideo(hosterStateList)
                        if (hosterIdx == -1) {
                            _hosterState.update { _ ->
                                Result.failure(NoSuchElementException("No available videos"))
                            }
                            return@launchIO
                        }

                        val video = (hosterStateList[hosterIdx] as HosterState.Ready).videoList[videoIdx]

                        loadVideo(source, video, hosterIdx, videoIdx)
                    }
                }
            } catch (e: CancellationException) {
                _hosterState.update { _ ->
                    Result.success(hosterList.map { HosterState.Idle(it.hosterName) })
                }

                throw e
                // AM (ENCRYPT_ONE)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e) { "Error getting links" }
                _hosterState.update { _ -> Result.failure(e) }
            }
        }
    }

    private suspend fun loadVideo(source: AnimeSource, video: Video, hosterIndex: Int, videoIndex: Int): Boolean {
        // AM (ENCRYPT_ONE): another hoster can have failed for all, with the sheet still open.
        val selectedHosterState = _hosterState.value?.getOrNull()?.getOrNull(hosterIndex) as? HosterState.Ready
            ?: return false

        val oldSelectedIndex = _selectedHosterVideoIndex.value
        _selectedHosterVideoIndex.update { _ -> Pair(hosterIndex, videoIndex) }

        _hosterState.updateAt(
            hosterIndex,
            selectedHosterState.getChangedAt(videoIndex, video, Video.State.LOAD_VIDEO),
        )

        // AM (ONE_QUALITY_RESOLUTION): the same resolution the player and the
        // feed use, so a quality resolved here is resolved once for all of them.
        val resolvedVideo = if (selectedHosterState.videoState[videoIndex] != Video.State.READY) {
            hosterLoader.resolveRendition(
                source = source,
                video = video,
                sharedKey = ResolvedVideoCache.key(episode.value?.id, video.videoTitle),
            )
        } else {
            video
        }

        if (resolvedVideo == null || resolvedVideo.videoUrl.isEmpty()) {
            if (currentVideo.value == null) {
                _hosterState.updateAt(
                    hosterIndex,
                    selectedHosterState.getChangedAt(videoIndex, video, Video.State.ERROR),
                )

                val hosterStateList = hosterState.value?.getOrNull() ?: return false

                val (newHosterIdx, newVideoIdx) = hosterLoader.selectBestVideo(hosterStateList)
                if (newHosterIdx == -1) {
                    _hosterState.update { _ ->
                        Result.failure(NoSuchElementException("No available videos"))
                    }
                    return false
                }

                val newVideo = (hosterStateList[newHosterIdx] as HosterState.Ready).videoList[newVideoIdx]

                return loadVideo(source, newVideo, newHosterIdx, newVideoIdx)
            } else {
                _selectedHosterVideoIndex.update { _ -> oldSelectedIndex }
                _hosterState.updateAt(
                    hosterIndex,
                    selectedHosterState.getChangedAt(videoIndex, video, Video.State.ERROR),
                )
                return false
            }
        }

        _hosterState.updateAt(
            hosterIndex,
            selectedHosterState.getChangedAt(videoIndex, resolvedVideo, Video.State.READY),
        )

        // AM (PLAYABLE_ON_THIS_DEVICE) -->
        // The player's rule, for the same reason: what is downloaded here is
        // watched here. Kept in the list resolved, so the sheet and the
        // selection know it from here on, and the selection is asked again -
        // it leaves this one out, or answers with it when nothing else is left.
        if (!hosterLoader.playableHere(source, resolvedVideo)) {
            val hosterStateList = hosterState.value?.getOrNull()
            if (hosterStateList != null) {
                val next = hosterLoader.selectBestVideo(hosterStateList)
                if (next.first != -1 && next != hosterIndex to videoIndex) {
                    if (currentVideo.value != null && next == oldSelectedIndex) {
                        _selectedHosterVideoIndex.update { _ -> oldSelectedIndex }
                        return false
                    }
                    val nextVideo = (hosterStateList[next.first] as HosterState.Ready).videoList[next.second]
                    return loadVideo(source, nextVideo, next.first, next.second)
                }
            }
        }
        // <-- AM (PLAYABLE_ON_THIS_DEVICE)

        _currentVideo.update { _ -> resolvedVideo }

        return true
    }

    private fun <T> MutableStateFlow<Result<List<T>>?>.updateAt(index: Int, newValue: T) {
        this.update { values ->
            values?.getOrNull()?.let {
                Result.success(
                    it.toMutableList().apply {
                        this[index] = newValue
                    },
                )
            } ?: values
        }
    }

    fun onShowAllQualities(value: Boolean) {
        _showAllQualities.update { _ -> value }
    }

    fun onClickHoster(hosterIndex: Int) {
        val hosterState = hosterState.value?.getOrNull()?.getOrNull(hosterIndex) ?: return

        when (hosterState) {
            is HosterState.Ready -> {
                _hosterExpandedList.update { values ->
                    values.toMutableList().apply {
                        this[hosterIndex] = !hosterExpandedList.value[hosterIndex]
                    }
                }
            }
            is HosterState.Error, is HosterState.Idle -> {
                val hosterName = hosterState.name
                _hosterState.updateAt(hosterIndex, HosterState.Loading(hosterName))

                viewModelScope.launchIO {
                    val newHosterState = episodeLoader.loadHosterVideos(
                        _source.value!!,
                        _hosterList.value[hosterIndex],
                    )
                    _hosterState.updateAt(hosterIndex, newHosterState)
                }
            }
            is HosterState.Loading -> {}
        }
    }

    fun onClickVideo(hosterIndex: Int, videoIndex: Int) {
        val video = (_hosterState.value?.getOrNull()?.getOrNull(hosterIndex) as? HosterState.Ready)
            ?.videoList
            ?.getOrNull(videoIndex)
            ?: return

        viewModelScope.launchIO {
            val success = loadVideo(_source.value!!, video, hosterIndex, videoIndex)
            if (success) {
                _showAllQualities.update { _ -> false }
            }
        }
    }

    fun getHosterList(): List<Hoster>? {
        val hosterStateList = hosterState.value?.getOrNull() ?: return null
        return _hosterList.value.mapIndexed { index, h ->
            if (hosterStateList[index] is HosterState.Ready) {
                Hoster(
                    hosterName = h.hosterName,
                    hosterUrl = h.hosterUrl,
                    videoList = (hosterStateList[index] as HosterState.Ready).videoList,
                    internalData = h.internalData,
                    memo = h.memo,
                )
            } else {
                h
            }
        }
    }
}

@Composable
fun EpisodeOptionsDialog(
    // AM (ENCRYPT_ONE)
    copy: EpisodeOptionsDialogViewModel.Copy?,
    useExternalDownloader: Boolean,
    // AM (REDOWNLOAD)
    replaceExisting: Boolean,
    episodeTitle: String,
    episode: Episode?,
    anime: Anime?,
    showAllQualities: Boolean,
    resultList: Result<List<HosterState>>? = null,
    expandedList: List<Boolean>,
    currentVideo: Video?,
    selectedHosterVideoIndex: Pair<Int, Int>,
    onShowAllQualities: (Boolean) -> Unit,
    onClickHoster: (Int) -> Unit,
    onClickVideo: (Int, Int) -> Unit,
    getHosterList: () -> List<Hoster>?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .animateContentSize()
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(vertical = TabbedDialogPaddings.Vertical)
            .windowInsetsPadding(WindowInsets.systemBars),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Text(
            text = episodeTitle,
            modifier = Modifier.padding(horizontal = TabbedDialogPaddings.Horizontal),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            style = MaterialTheme.typography.titleSmall,
        )

        // AM (ENCRYPT_ONE) -->
        val hasFailed = resultList?.isFailure == true
        if (copy?.isLocal != true) {
            val title = if (copy != null && hasFailed) {
                AMMR.strings.am_no_qualities
            } else {
                AYMR.strings.choose_video_quality
            }
            // <-- AM (ENCRYPT_ONE)
            Text(
                text = stringResource(title),
                modifier = Modifier.padding(horizontal = TabbedDialogPaddings.Horizontal),
                fontStyle = FontStyle.Italic,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        val onError: () -> Unit = {
            logcat(LogPriority.ERROR) { "Error getting links" }
            scope.launchUI { context.toast("No available videos") }
            EpisodeOptionsDialogScreen.onDismissDialog()
        }
        // AM (ENCRYPT_ONE)
        if (hasFailed && copy == null) {
            onError()
        }

        // AM (ENCRYPT_ONE) -->
        if (copy != null && episode != null && anime != null && (hasFailed || currentVideo == null)) {
            // No waiting for a source, which may be gone, with what does not take it.
            if (!copy.isLocal && !hasFailed) LoadingScreen()
            CopyOptions(episode, anime, copy)
            // <-- AM (ENCRYPT_ONE)
        } else if (resultList == null || episode == null || anime == null || currentVideo == null) {
            LoadingScreen()
        } else {
            val hosterStateList = resultList.getOrNull()
            if (!hosterStateList.isNullOrEmpty()) {
                VideoList(
                    useExternalDownloader = useExternalDownloader,
                    // AM (REDOWNLOAD)
                    replaceExisting = replaceExisting,
                    episode = episode,
                    anime = anime,
                    showAllQualities = showAllQualities,
                    hosterStateList = hosterStateList,
                    expandedList = expandedList,
                    currentVideo = currentVideo,
                    selectedHosterVideoIndex = selectedHosterVideoIndex,
                    onShowAllQualities = onShowAllQualities,
                    onClickHoster = onClickHoster,
                    onClickVideo = onClickVideo,
                    getHosterList = getHosterList,
                )
                // AM (ENCRYPT_ONE)
                if (copy != null && !showAllQualities) EncryptionRow(episode)
            } else {
                onError()
            }
        }
    }
}

// AM (ENCRYPT_ONE) -->
/** What there is to do with the episode on the phone, for which nothing is asked of its source. */
@Composable
private fun CopyOptions(episode: Episode, anime: Anime, copy: EpisodeOptionsDialogViewModel.Copy) {
    val context = LocalContext.current
    val play: (Boolean) -> Unit = { isExternal ->
        // Finding the file goes on after the sheet and its scope are gone.
        launchUI { MainActivity.startPlayerActivity(context, anime.id, episode.id, isExternal, anime.source) }
        EpisodeOptionsDialogScreen.onDismissDialog()
    }
    Column {
        // Which no other app can open.
        if (!copy.isEncrypted) {
            ClickableRow(
                text = stringResource(AYMR.strings.action_play_externally),
                icon = Icons.Outlined.OpenInNew,
                onClick = { play(true) },
            )
        }
        ClickableRow(
            text = stringResource(AYMR.strings.action_play_internally),
            icon = Icons.Outlined.Input,
            onClick = { play(false) },
        )
        EncryptionRow(episode)
    }
}

@Composable
private fun EncryptionRow(episode: Episode) {
    val encryption = LocalContext.current.appGraph.downloadManager.encryption
    val episodeIds = remember(episode.id) { listOf(episode.id) }
    val options = encryptionOptionsOf(episodeIds) ?: return
    val action = encryptionAction(options) { encryption.apply(episodeIds, it) }
    ClickableRow(
        text = action.title,
        icon = if (options.canEncrypt) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
        onClick = {
            action.onClick()
            EpisodeOptionsDialogScreen.onDismissDialog()
        },
    )
}
// <-- AM (ENCRYPT_ONE)

@Composable
private fun VideoList(
    useExternalDownloader: Boolean,
    // AM (REDOWNLOAD)
    replaceExisting: Boolean,
    episode: Episode,
    anime: Anime,
    showAllQualities: Boolean,
    hosterStateList: List<HosterState>,
    expandedList: List<Boolean>,
    currentVideo: Video,
    selectedHosterVideoIndex: Pair<Int, Int>,
    onShowAllQualities: (Boolean) -> Unit,
    onClickHoster: (Int) -> Unit,
    onClickVideo: (Int, Int) -> Unit,
    getHosterList: () -> List<Hoster>?,
) {
    val context = LocalContext.current
    val downloadManager = remember { context.appGraph.downloadManager }
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val copiedString = stringResource(AYMR.strings.copied_video_link_to_clipboard)

    // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD): what this sheet is
    // offering an alternative TO, read from the record of what is downloaded
    // rather than from the file. Null for a copy recorded before the label was
    // kept, and for every episode this sheet opens on that has no copy at all.
    val downloadedQuality = remember(episode.id, replaceExisting) {
        if (replaceExisting) downloadManager.downloadedQuality(anime.source, episode.url) else null
    }

    // AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE): the download method the
    // pending yes would start with, so one dialog serves both rows. Null while
    // nothing is being asked, which is every episode with no copy to replace.
    var pendingSwitchExternal by remember { mutableStateOf<Boolean?>(null) }

    AnimatedVisibility(
        visible = !showAllQualities,
        enter = slideInHorizontally(),
        exit = slideOutHorizontally(),
    ) {
        Column {
            if (currentVideo.videoUrl.isNotEmpty() && !showAllQualities) {
                ClickableRow(
                    text = currentVideo.videoTitle,
                    icon = null,
                    onClick = { onShowAllQualities(true) },
                    showDropdownArrow = true,
                )

                // AM (A_A_WHAT_QUALITY_IS_ON_DISK_IS_PART_OF_THE_RECORD): which
                // quality the copy on disk is, so the list above is a list of
                // alternatives rather than a list of qualities. One line, and
                // only when there is a copy and a label was recorded for it.
                if (downloadedQuality != null) {
                    Text(
                        text = stringResource(AMMR.strings.am_downloaded_quality, downloadedQuality),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = TabbedDialogPaddings.Horizontal,
                            vertical = MaterialTheme.padding.extraSmall,
                        ),
                    )
                }

                val downloadEpisode: (Boolean) -> Unit = {
                    downloadManager.downloadEpisodes(
                        anime,
                        listOf(episode),
                        true,
                        it,
                        currentVideo,
                        // AM (REDOWNLOAD): opened on a copy that is already
                        // here, so the queue is told to take the episode
                        // anyway and the old copy is given up only once this
                        // one has finished.
                        replaceExisting = replaceExisting,
                    )
                    // AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE): the sheet's
                    // own dismissal, which these rows used to do for themselves
                    // - see QualityOptions. Moved here because a replacement has
                    // to keep the sheet up long enough to ask, and a dialog
                    // composed inside a sheet that has already dismissed itself
                    // is composed and disposed in the same frame.
                    EpisodeOptionsDialogScreen.onDismissDialog()
                }

                // AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE): a replacement is
                // asked about first; an ordinary download is not, because there
                // is nothing to lose and nothing to compare it against.
                val startDownload: (Boolean) -> Unit = { external ->
                    if (replaceExisting) {
                        pendingSwitchExternal = external
                    } else {
                        downloadEpisode(external)
                    }
                }

                QualityOptions(
                    // AM (A_A_AN_EXTERNAL_DOWNLOAD_CANNOT_REPLACE_A_COPY): the
                    // external row is not offered for a replacement - see
                    // QualityOptions, which is where it is left out.
                    showExternalDownload = !replaceExisting,
                    // AM (ENCRYPTED_DOWNLOADS): which no other app can open.
                    showExternalPlayer = !downloadManager.isEncrypted(currentVideo),
                    onDownloadClicked = { startDownload(useExternalDownloader) },
                    onExtDownloadClicked = { startDownload(!useExternalDownloader) },
                    onCopyClicked = {
                        clipboardManager.setText(AnnotatedString(currentVideo.videoUrl))
                        scope.launch {
                            if (currentVideo.usesHttpServer()) {
                                MainActivity.startHttpServerService(context, anime.source)
                            }
                            context.toast(copiedString)
                        }
                    },
                    onExtPlayerClicked = {
                        scope.launch {
                            MainActivity.startPlayerActivity(
                                context,
                                anime.id,
                                episode.id,
                                true,
                                anime.source,
                                currentVideo,
                            )
                        }
                    },
                    onIntPlayerClicked = {
                        scope.launch {
                            MainActivity.startPlayerActivity(
                                context,
                                anime.id,
                                episode.id,
                                false,
                                anime.source,
                                currentVideo,
                                selectedHosterVideoIndex.first,
                                selectedHosterVideoIndex.second,
                                getHosterList(),
                            )
                        }
                    },
                )
            }
        }
    }

    AnimatedVisibility(
        visible = showAllQualities,
        enter = slideInHorizontally(initialOffsetX = { it / 2 }),
        exit = slideOutHorizontally(targetOffsetX = { it / 2 }),
    ) {
        if (showAllQualities) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TabbedDialogPaddings.Horizontal)
                    .heightIn(max = 600.dp),
            ) {
                if (
                    hosterStateList.size == 1 &&
                    hosterStateList.first().name == Hoster.NO_HOSTER_LIST &&
                    hosterStateList.first() is HosterState.Ready
                ) {
                    QualitySheetVideoContent(
                        videoList = (hosterStateList.first() as HosterState.Ready).videoList,
                        videoState = (hosterStateList.first() as HosterState.Ready).videoState,
                        selectedVideoIndex = selectedHosterVideoIndex.second,
                        onClickVideo = onClickVideo,
                    )
                } else {
                    QualitySheetHosterContent(
                        hosterState = hosterStateList,
                        expandedState = expandedList,
                        selectedVideoIndex = selectedHosterVideoIndex,
                        onClickHoster = onClickHoster,
                        onClickVideo = onClickVideo,
                        displayHosters = Pair(false, false),
                    )
                }
            }
        }
    }

    // AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE) -->
    // Outside both halves of the sheet so it survives the slide between them.
    // The only thing a replacement adds to this sheet is this question - what
    // the sheet itself shows and offers is what a hold on a not-downloaded
    // episode shows and offers, which is the point of opening it.
    pendingSwitchExternal?.let { external ->
        ConfirmQualitySwitchDialog(
            replacement = currentVideo.videoTitle,
            current = downloadedQuality,
            onConfirm = {
                pendingSwitchExternal = null
                downloadManager.downloadEpisodes(
                    anime,
                    listOf(episode),
                    true,
                    external,
                    currentVideo,
                    // AM (REDOWNLOAD): the queue is told to take an episode it
                    // already has, and TrashManager.supersede gives the old copy
                    // up only once this one has finished.
                    replaceExisting = true,
                )
                EpisodeOptionsDialogScreen.onDismissDialog()
            },
            // Only the question goes away: the sheet stays where it was, which
            // is where a user who said no is - still choosing.
            onDismissRequest = { pendingSwitchExternal = null },
        )
    }
    // <-- AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE)
}

@Composable
private fun QualityOptions(
    // AM (A_A_AN_EXTERNAL_DOWNLOAD_CANNOT_REPLACE_A_COPY) -->
    /**
     * Whether to offer the external downloader at all.
     *
     * False for a replacement. downloadVideoExternal creates an empty
     * placeholder, hands the url to another app and returns, so the file lands
     * wherever that app puts it and nothing in this one ever fills the
     * placeholder. isDownloadSuccessful then sees a zero-length file, the
     * download goes to ERROR, and the REDOWNLOAD block that supersedes the old
     * copy never runs - correctly, since nothing arrived. The copy in hand is
     * safe either way; what is not safe is the offer, which promises a switch
     * that cannot happen and leaves a stray file somewhere else.
     */
    showExternalDownload: Boolean = true,
    // <-- AM (A_A_AN_EXTERNAL_DOWNLOAD_CANNOT_REPLACE_A_COPY)
    // AM (ENCRYPTED_DOWNLOADS)
    showExternalPlayer: Boolean = true,
    onDownloadClicked: () -> Unit = {},
    onExtDownloadClicked: () -> Unit = {},
    onCopyClicked: () -> Unit = {},
    onExtPlayerClicked: () -> Unit = {},
    onIntPlayerClicked: () -> Unit = {},
) {
    val closeMenu = { EpisodeOptionsDialogScreen.onDismissDialog() }

    Column {
        ClickableRow(
            text = stringResource(MR.strings.copy),
            icon = Icons.Outlined.ContentCopy,
            onClick = { onCopyClicked() },
        )

        // AM (A_A_SWITCHING_QUALITY_IS_CONFIRMED_ONCE): these two no longer
        // close the sheet themselves - their handler does, once it knows
        // whether it is starting a download or asking about one. Every other
        // row here is untouched.
        ClickableRow(
            text = stringResource(AYMR.strings.action_start_download_internally),
            icon = Icons.Outlined.Download,
            onClick = { onDownloadClicked() },
        )

        // AM (A_A_AN_EXTERNAL_DOWNLOAD_CANNOT_REPLACE_A_COPY)
        if (showExternalDownload) {
            ClickableRow(
                text = stringResource(AYMR.strings.action_start_download_externally),
                icon = Icons.Outlined.SystemUpdateAlt,
                onClick = { onExtDownloadClicked() },
            )
        }

        if (showExternalPlayer) {
            ClickableRow(
                text = stringResource(AYMR.strings.action_play_externally),
                icon = Icons.Outlined.OpenInNew,
                onClick = {
                    onExtPlayerClicked()
                    closeMenu()
                },
            )
        }

        ClickableRow(
            text = stringResource(AYMR.strings.action_play_internally),
            icon = Icons.Outlined.Input,
            onClick = {
                onIntPlayerClicked()
                closeMenu()
            },
        )
    }
}

@Composable
private fun ClickableRow(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    showDropdownArrow: Boolean = false,
) {
    Row(
        modifier = Modifier
            .padding(horizontal = TabbedDialogPaddings.Horizontal)
            .clickable(role = Role.DropdownList, onClick = onClick)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var textPadding = MaterialTheme.padding.medium

        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )

            Spacer(Modifier.width(MaterialTheme.padding.small))

            textPadding = MaterialTheme.padding.small
        }
        Text(
            text = text,
            modifier = Modifier.padding(vertical = textPadding),
            style = MaterialTheme.typography.bodyMedium,
        )

        if (showDropdownArrow) {
            Icon(
                imageVector = Icons.Outlined.NavigateNext,
                contentDescription = null,
                modifier = Modifier,
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
// <-- AY
