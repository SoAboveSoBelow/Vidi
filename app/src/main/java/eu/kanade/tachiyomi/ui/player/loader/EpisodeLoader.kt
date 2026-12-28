package eu.kanade.tachiyomi.ui.player.loader

import dev.zacsweers.metro.Inject
import eu.kanade.domain.episode.model.toSEpisode
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Hoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.animesource.online.ParsedAnimeHttpSource
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.player.PlayerViewModel
import eu.kanade.tachiyomi.ui.player.components.HosterState
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.LocalSourceFileSystem

/**
 * Loader used to retrieve the hosters for a given episode.
 */
@Inject
class EpisodeLoader(
    private val downloadManager: DownloadManager,
    private val fileSystem: LocalSourceFileSystem,
) {
    /**
     * Returns a list of hosters of an [episode] based on the type of [source] used.
     *
     * @param episode the episode being parsed.
     * @param anime the anime of the episode.
     * @param source the source of the anime.
     */
    suspend fun getHosters(
        episode: Episode,
        anime: Anime,
        source: AnimeSource,
        // AM (A_A_A_REPLACEMENT_ASKS_THE_SOURCE) -->
        /**
         * Ask the source even though the device already has a copy.
         *
         * A downloaded episode short-circuits to the file on disk, which is
         * right for playing it and wrong for every caller whose whole purpose
         * is to fetch another copy of it. Those callers got a one-hoster list
         * holding the local file, titled `download: content://...` - so the
         * sheet that offers a different quality listed the copy you already
         * have and nothing else, and a replacement download that had to
         * re-resolve its link resolved to the file it was replacing.
         */
        ignoreDownloaded: Boolean = false,
        // <-- AM (A_A_A_REPLACEMENT_ASKS_THE_SOURCE)
        // AM (ENCRYPTED_DOWNLOADS)
        /** Whether to ask for the password of an encrypted copy, for however long that takes. */
        mayAsk: Boolean = true,
    ): List<Hoster> {
        val isDownloaded = !ignoreDownloaded && isDownload(episode, anime)
        return when {
            isDownloaded -> getHostersOnDownloaded(episode, anime, source, mayAsk)
            source is AnimeHttpSource -> getHostersOnHttp(episode, source)
            source is LocalSource -> getHostersOnLocal(episode, mayAsk)
            else -> error("source not supported")
        }
    }

    /**
     * Returns true if the given [episode] is downloaded.
     *
     * @param episode the episode being parsed.
     * @param anime the anime of the episode.
     */
    /*
     * AM (TRASH): skipCache being the default is what lets an episode in the
     * trash still be played from the copy that is still on disk. The cached
     * answer is where trashed downloads are hidden, and this asks the
     * filesystem instead - so the player finds the file, rather than
     * re-fetching something the device already has. Deliberate, and the reason
     * the trash tags directories instead of moving them.
     */
    fun isDownload(episode: Episode, anime: Anime, skipCache: Boolean = true): Boolean {
        return downloadManager.isEpisodeDownloaded(
            episode.name,
            episode.scanlator,
            episode.url,
            // AM (CUSTOM_INFORMATION) -->
            anime.ogTitle,
            // <-- AM (CUSTOM_INFORMATION)
            anime.source,
            skipCache = skipCache,
        )
    }

    private fun checkHasHosters(source: AnimeHttpSource): Boolean {
        var current: Class<in AnimeHttpSource> = source.javaClass
        while (true) {
            if (current == ParsedAnimeHttpSource::class.java ||
                current == AnimeHttpSource::class.java ||
                current == AnimeSource::class.java
            ) {
                return false
            }
            if (current.declaredMethods.any {
                    it.name in
                        listOf("getHosterList", "hosterListRequest", "hosterListParse")
                }
            ) {
                return true
            }
            current = current.superclass ?: return false
        }
    }

    /**
     * Returns a list of hosters when the [episode] is online.
     *
     * @param episode the episode being parsed.
     * @param source the online source of the episode.
     */
    private suspend fun getHostersOnHttp(episode: Episode, source: AnimeHttpSource): List<Hoster> {
        // TODO(16): Remove else block when dropping support for ext lib <1.6
        return withIOContext {
            if (checkHasHosters(source)) {
                source.getHosterList(episode.toSEpisode())
                    .let { source.run { it.sortHosters() } }
            } else {
                source.getVideoList(episode.toSEpisode())
                    .let { source.run { it.sortVideos() } }
                    .toHosterList()
            }
        }
    }

    /**
     * Returns the hoster when the [episode] is downloaded.
     *
     * @param episode the episode being parsed.
     * @param anime the anime of the episode.
     * @param source the source of the anime.
     */
    private suspend fun getHostersOnDownloaded(
        episode: Episode,
        anime: Anime,
        source: AnimeSource,
        mayAsk: Boolean,
    ): List<Hoster> {
        // AM (ENCRYPTED_DOWNLOADS): asks for the password where that is what is missing.
        if (!downloadManager.awaitReadable(source, anime, episode, mayAsk)) throw stillLocked()
        return try {
            val video = downloadManager.buildVideo(source, anime, episode)
            listOf(video).toHosterList()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Could not play the download of ${episode.url}" }
            emptyList()
        }
    }

    /**
     * Returns the hoster when the [episode] is from local source.
     *
     * @param episode the episode being parsed.
     */
    private suspend fun getHostersOnLocal(
        episode: Episode,
        mayAsk: Boolean,
    ): List<Hoster> {
        return try {
            // AM (EXTRA_LOCAL_FOLDERS) -->
            // Was getBaseDirectory()?.findFile(animeDirName), which only ever
            // looked in the configured local source directory. getAnimeDirectory()
            // resolves the entry's url in whichever folder it belongs to, so an
            // entry in a granted folder plays rather than failing to resolve.
            // AM (LOCAL_NESTED_ENTRY_URLS)
            // Split at the LAST separator: an entry inside an app folder has a
            // two-segment url, so everything up to the last '/' is the entry
            // and only the final segment is the file. Splitting at the first
            // asked findFile for a path, which resolves to nothing.
            // AM (ENCRYPT_ONE)
            val url = downloadManager.currentLocalUrlOf(episode.url)
            val animeDirName = url.substringBeforeLast('/')
            val episodeName = url.substringAfterLast('/')
            val videoFile = fileSystem.getAnimeDirectory(animeDirName)
                ?.findFile(episodeName)
            // AM (ENCRYPTED_DOWNLOADS): asks for the password where that is what is missing.
            val videoUri = downloadManager.awaitLocalAddress(videoFile!!, mayAsk) ?: throw stillLocked()
            // <-- AM (EXTRA_LOCAL_FOLDERS)

            val video = Video(
                videoUri.toString(),
                "Local source: ${episode.url}",
            )
            listOf(video).toHosterList()
        } catch (e: Exception) {
            // AM (ENCRYPTED_DOWNLOADS)
            if (e is CancellationException || e is PlayerViewModel.ExceptionWithStringResource) throw e
            logcat(LogPriority.ERROR, e) { "Could not play the local file ${episode.url}" }
            emptyList()
        }
    }

    // AM (ENCRYPTED_DOWNLOADS): which is not there being nothing to play.
    private fun stillLocked() =
        PlayerViewModel.ExceptionWithStringResource("Still encrypted", AMMR.strings.am_vault_still_locked)

    /**
     * Returns a list of videos of a [hoster] based on the type of [source] used.
     * Note that for every type of episode except non-downloaded online, `videoList`
     * will be set to null.
     *
     * @param source the source of the anime.
     * @param hoster the hoster.
     */
    private suspend fun getVideos(source: AnimeSource, hoster: Hoster): List<Video> {
        val videos = when {
            hoster.videoList != null && source is AnimeHttpSource -> hoster.videoList!!.parseVideoUrls(source)
            hoster.videoList != null -> hoster.videoList!!
            source is AnimeHttpSource -> getVideosOnHttp(source, hoster)
            else -> error("source not supported")
        }

        return if (source is AnimeHttpSource) {
            source.run { videos.sortVideos() }
        } else {
            videos
        }
    }

    /**
     * Returns a list of hosters when the [episode] is online.
     *
     * @param source the online source of the episode.
     * @param hoster the hoster.
     */
    private suspend fun getVideosOnHttp(source: AnimeHttpSource, hoster: Hoster): List<Video> {
        return withIOContext {
            source.getVideoList(hoster).parseVideoUrls(source)
        }
    }

    // TODO(1.6): Remove after ext lib bump
    private suspend fun List<Video>.parseVideoUrls(source: AnimeHttpSource): List<Video> {
        return this.map { video ->
            if (video.videoUrl != "null") return@map video

            val newVideoUrl = source.getVideoUrl(video)
            video.copy(videoUrl = newVideoUrl)
        }
    }

    suspend fun loadHosterVideos(source: AnimeSource, hoster: Hoster, force: Boolean = false): HosterState {
        if (!force && hoster.lazy) {
            return HosterState.Idle(hoster.hosterName)
        }

        return try {
            val videos = getVideos(source, hoster)
            HosterState.Ready(hoster.hosterName, videos, List(videos.size) { Video.State.QUEUE })
        } catch (e: Exception) {
            if (e is CancellationException) {
                throw e
            }

            HosterState.Error(hoster.hosterName)
        }
    }
}
