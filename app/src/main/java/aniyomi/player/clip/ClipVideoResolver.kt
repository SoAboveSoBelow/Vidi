package aniyomi.player.clip

import android.content.Context
import aniyomi.ui.browse.scroller.ScrollerCardRef
import aniyomi.ui.browse.scroller.ScrollerFeedMedia
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.media.MediaCache
import eu.kanade.tachiyomi.data.media.MediaProxyServer
import eu.kanade.tachiyomi.data.media.ResolvedVideoCache

import eu.kanade.domain.anime.model.toSAnime
import eu.kanade.domain.episode.model.copyFromSEpisode
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.network.SourceRequestBudget
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.loader.EpisodeLoader
import eu.kanade.tachiyomi.ui.player.loader.HosterLoader
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import okhttp3.Headers
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.source.local.LocalSource

// AM (BROWSE_SCROLLER) -->
/**
 * Resolves an entry to the streams that play it.
 *
 * AM (CLIP_PLAYBACK): moved out of the browse feed, which wrote it first. The
 * real player needs the same answer for the same entries - most of all the
 * first branch below, where a listing states its own media and the pair it
 * states is what should be played. The session player resolving those entries
 * its own way is what left it playing a source's pre-muxed convenience file
 * whose audio runs only as long as its video, while the feed played the full
 * track beside the clip.
 *
 * Deliberately writes nothing. [EpisodeLoader] and [HosterLoader] are the
 * app's existing resolution path and are reused as-is, but the episode list
 * comes straight off the source rather than through
 * `UpdateAnimeFromRemote.awaitEpisodesUpdate()`: persisting episode rows for
 * every entry a user flicks past would fill the database with entries they
 * never chose, and the seen/progress rows that follow playback are exactly
 * what a feed must not produce. A transient [Episode] (id -1, never inserted)
 * carries the url the loaders need and nothing else, so "scrolling past
 * something leaves no trace" is structural here rather than a flag that has
 * to be remembered at every write site.
 *
 * Successful results are cached for the lifetime of one scroller, keyed by
 * anime id, so scrolling back up does not re-request. Failures are not cached:
 * see the note in [resolve].
 */
class ClipVideoResolver(
    private val episodeLoader: EpisodeLoader,
    private val hosterLoader: HosterLoader,
    // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK)
    private val downloadManager: DownloadManager,
    // AM (A_SPECULATIVE_RESOLVES_YIELD_TO_REAL_ONES): null leaves every resolve
    // unmetered, which is what a caller with no budget to spend passes.
    private val requestBudget: SourceRequestBudget? = null,
) {

    sealed interface Result {
        /**
         * [httpHeaderFields] is mpv's own `http-header-fields` form, built the
         * same way PlayerViewModel.setHttpOptions() builds it. A source that
         * requires a Referer or its own user agent fails the TLS handshake or
         * the first segment fetch without them, so the url alone is not enough
         * to play anything.
         */
        data class Playable(
            val url: String,
            /**
             * A separate audio track, for a source that serves video and
             * audio as different files - Coub's own arrangement.
             */
            val audioUrl: String? = null,
            val httpHeaderFields: String?,
            /** Non-null only for an http source, which is what the cache proxy needs. */
            val httpSource: AnimeHttpSource?,
            val headers: Headers?,
            // AM (SCROLLER_QUALITY) -->
            /**
             * The renditions this was chosen out of, and where in them it sits.
             *
             * Empty for a card the listing stated its media for: that path
             * never visits a hoster, so there is one url by construction and
             * nothing to choose between. Everything else carries what
             * HosterLoader.selectVideo already knew.
             */
            val hosterStates: List<HosterState> = emptyList(),
            val hosterIndex: Int = -1,
            val videoIndex: Int = -1,
            /**
             * The chosen rendition's label, which is the quality half of the
             * cache key - see [cacheKey]. Null where there is only one.
             */
            val quality: String? = null,
            /**
             * What this card is, for the shared link cache - see [sharedKey].
             * The entry always; the episode only where the card carries a real
             * row rather than one made for the feed.
             */
            val cardAnimeId: Long = -1L,
            val cardEpisodeId: Long? = null,
            // <-- AM (SCROLLER_QUALITY)
        ) : Result
        data object Unresolved : Result
    }

    private val cache = LinkedHashMap<Long, Result>()

    fun cached(animeId: Long): Result? = cache[animeId]

    /** Forgets [animeId]'s result, so the next ask resolves it again. */
    fun invalidate(animeId: Long) {
        cache.remove(animeId)
    }

    // AM (A_SPECULATIVE_RESOLVES_YIELD_TO_REAL_ONES) -->

    /**
     * @param speculative true when nothing is waiting on the answer - the feed
     * measuring a card's aspect ratio ahead of time rather than a card being
     * played. A speculative resolve is refused once the source's request budget
     * is half spent, so the half that is left belongs to loads the user is
     * actually waiting for.
     *
     * This is the feed's largest request cost by a distance, and the one the
     * budget did not cover: the geometry pass runs over a window of ten cards
     * (GEOMETRY_BEHIND..GEOMETRY_AHEAD), and a card that the listing does not
     * state media for costs an episode list, a hoster lookup and a video
     * resolution each - two or three source requests per card, against one for
     * ScrollerDetailsFetcher.
     *
     * Checked HERE rather than at the call site because the two free paths
     * below - a cached success, and a source that states its media in the
     * listing - cost no requests at all, and refusing those would spend the
     * budget's protection on work that was never going to touch the network.
     */
    suspend fun resolve(anime: Anime, source: AnimeSource, speculative: Boolean = false): Result =
        resolve(ScrollerCardRef.ofEntry(anime), source, speculative)

    suspend fun resolve(
        card: ScrollerCardRef,
        source: AnimeSource,
        speculative: Boolean = false,
        // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK): the episode row this card
        // plays, where one exists - the card's own, or for a listing card the
        // entry's stored one, which only the caller can read.
        storedEpisode: Episode? = card.episode,
    ): Result {
        val anime = card.anime

        // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK) -->
        // A downloaded episode plays its files, before anything else is asked.
        // The listing's stated urls came first, so a downloaded clip was played
        // from the network like any other and only survived losing it while
        // the feed's cached copy of those bytes did - the player has never
        // done that (see PlayerViewModel.statedStreamsFor). Checked ahead of
        // the cache too, and not cached itself: a card resolved remotely
        // before its download finished must still find the file.
        //
        // On the IO dispatcher, as the remote path below already is: both are
        // storage-framework queries - a binder call per file - and a caller on
        // the main thread blocked on them. The entry feed's geometry pass runs
        // from a LaunchedEffect, and a merge of downloaded clips froze the
        // screen for seconds on open, one card's queries at a time.
        withIOContext {
            // AM (ENCRYPTED_DOWNLOADS): one with a hidden name is not known to be one until then.
            if (!speculative) storedEpisode?.let { downloadManager.awaitLockedCopy(source, anime, it) }
            storedEpisode?.takeIf { episodeLoader.isDownload(it, anime) }?.let { episode ->
                // AM (ENCRYPTED_DOWNLOADS): only a card the user is on asks for the
                // password, not one being got ready for them. Without it the card stays
                // unresolved: streaming instead would play what the user has locked, and
                // never ask.
                if (downloadManager.awaitReadable(source, anime, episode, mayAsk = !speculative)) {
                    downloadedPlayable(anime, episode, source)
                } else {
                    Result.Unresolved
                }
            }
        }?.let { return it }
        // <-- AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK)
        // AM (CLIP_RESOLVE_ONLY_CACHES_SUCCESS) -->
        // Successes only. A failure used to be cached here for the life of
        // the feed, which is the whole reason a card could sit black while
        // the same entry opened in the player played immediately: the player
        // caches no failures at all, and HosterLoader.getBestVideo already
        // walks every hoster and video on each call - so asking again IS the
        // retry, and it is the same retry the player gets. Caching the
        // failure meant the second ask never happened.
        (cache[card.id] as? Result.Playable)?.let { return it }
        // <-- AM (CLIP_RESOLVE_ONLY_CACHES_SUCCESS)

        // A source that states its media in the listing needs none of what
        // follows - no details fetch, no episode list, no hoster, no video
        // list. See ScrollerFeedMedia for why that distinction is the whole
        // difference between a feed that keeps up and one that does not.
        statedBy(card, source)?.let { result ->
            cache[card.id] = result
            return result
        }

        // AM (A_SPECULATIVE_RESOLVES_YIELD_TO_REAL_ONES): past this point the
        // network is involved, so this is where a speculative caller yields.
        // Unresolved rather than an error: the caller wanted a refinement, and
        // not getting one is the same to it as a source that could not answer.
        if (speculative && requestBudget?.tryAcquire(anime.source, SPECULATIVE_PERMITS) == false) {
            return Result.Unresolved
        }

        val result = try {
            withIOContext {
                // AM (ENTRY_SCROLLER) -->
                // An entry card already knows its episode, and it is a real
                // row rather than a transient one: no episode-list request,
                // and - for a downloaded episode - no request at all, since
                // EpisodeLoader answers off disk before it looks at the
                // source. That is the whole of what an episode feed costs a
                // source: one video lookup per card actually reached.
                val episode = card.episode
                    ?: source.getEpisodeList(anime.toSAnime())
                        .firstOrNull()
                        ?.let { Episode.create().copyFromSEpisode(it).copy(animeId = anime.id) }
                    ?: return@withIOContext Result.Unresolved
                // <-- AM (ENTRY_SCROLLER)

                val hosters = episodeLoader.getHosters(
                    episode,
                    anime,
                    source,
                    // AM (ENCRYPTED_DOWNLOADS): a download has asked above.
                    mayAsk = !speculative && anime.source == LocalSource.ID,
                )
                // AM (SCROLLER_QUALITY): the selection rather than just the
                // video, so the card can offer the qualities it was chosen
                // from. The walk is the same one and costs the same requests.
                val selection = hosterLoader.selectVideo(source, hosters)
                    ?: return@withIOContext Result.Unresolved
                val video = selection.video

                // AM (ONE_QUALITY_RESOLUTION)
                val resolved = hosterLoader.resolveRendition(
                    source = source,
                    video = video,
                    sharedKey = sharedKey(anime.id, episode.id, video.videoTitle),
                ) ?: video
                // videoUrl is a non-null String that defaults to empty, and
                // the "null" sentinel is what Video's own factory writes when
                // a source hands it nothing.
                val url = resolved.videoUrl.takeIf { it.isNotEmpty() && it != "null" }
                    ?: return@withIOContext Result.Unresolved

                val httpSource = source as? AnimeHttpSource
                Result.Playable(
                    url = url,
                    httpHeaderFields = httpHeaderFields(resolved, httpSource),
                    httpSource = httpSource,
                    headers = resolved.headers ?: httpSource?.headers,
                    // AM (SCROLLER_QUALITY)
                    hosterStates = selection.hosterStates,
                    hosterIndex = selection.hosterIndex,
                    videoIndex = selection.videoIndex,
                    quality = resolved.videoTitle.takeIf { it.isNotEmpty() },
                    // AM (ONE_QUALITY_RESOLUTION)
                    cardAnimeId = anime.id,
                    cardEpisodeId = episode.id,
                )
            }
        } catch (e: CancellationException) {
            // Scrolled away before this finished. Nothing is cached, so the
            // item resolves again if it comes back on screen.
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e) { "BROWSE_SCROLLER resolve failed for ${anime.title}" }
            Result.Unresolved
        }

        // AM (CLIP_RESOLVE_ONLY_CACHES_SUCCESS)
        if (result is Result.Playable) {
            cache[card.id] = result
            if (cache.size > MAX_CACHED) {
                cache.keys.firstOrNull()?.let { invalidate(it) }
            }
        }
        return result
    }

    // AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK) -->
    /**
     * [episode]'s download as a playable: its video file, and its audio file
     * where it was stored as two streams. Local files, so no http source and
     * no proxy; one rendition, so no quality to switch.
     */
    private fun downloadedPlayable(anime: Anime, episode: Episode, source: AnimeSource): Result.Playable? =
        runCatching {
            Result.Playable(
                url = downloadManager.buildVideo(source, anime, episode).videoUrl,
                audioUrl = downloadManager.buildSeparateAudio(source, anime, episode),
                httpHeaderFields = null,
                httpSource = null,
                headers = null,
                cardAnimeId = anime.id,
                cardEpisodeId = episode.id,
            )
        }.getOrNull()
    // <-- AM (DOWNLOADED_CLIP_PLAYS_FROM_DISK)

    // AM (ONE_QUALITY_RESOLUTION) -->
    /**
     * What a card knows a rendition by, for the shared link cache.
     *
     * The player keys on the episode, which a feed card usually does not have:
     * its episodes are transient objects never written to the database, so for
     * those the entry stands in for the episode. Where a card does carry a real
     * row - an episode feed - its id is used, which is the same key the player
     * and the downloader write under, so a quality resolved in one is free in
     * the other.
     */
    private fun sharedKey(animeId: Long, episodeId: Long?, quality: String): String? =
        ResolvedVideoCache.key(episodeId?.takeIf { it > 0 } ?: -animeId, quality)

    private fun sharedKey(playable: Result.Playable, hosterIndex: Int, videoIndex: Int): String? {
        val ready = playable.hosterStates.getOrNull(hosterIndex) as? HosterState.Ready
        val quality = ready?.videoList?.getOrNull(videoIndex)?.videoTitle ?: return null
        return sharedKey(playable.cardAnimeId, playable.cardEpisodeId, quality)
    }
    // <-- AM (ONE_QUALITY_RESOLUTION)

    // AM (SCROLLER_QUALITY) -->
    /**
     * [playable] played at the rendition at [hosterIndex]/[videoIndex]
     * instead, or null where that rendition cannot be played.
     *
     * An instance method, next to [resolve], because it is the same job: this
     * resolves one rendition's url where that resolves the chosen one's, and
     * both need the hoster loader this already holds.
     *
     * Nothing is written to the resolve cache. A quality picked on a card is
     * the same thing it is in the player - a choice about what is playing now,
     * which the next load of that entry does not inherit.
     */
    suspend fun switched(
        playable: Result.Playable,
        source: AnimeSource,
        hosterIndex: Int,
        videoIndex: Int,
    ): Result.Playable? {
        val ready = playable.hosterStates.getOrNull(hosterIndex) as? HosterState.Ready ?: return null
        val video = ready.videoList.getOrNull(videoIndex) ?: return null
        // AM (ONE_QUALITY_RESOLUTION): the player's resolution, cache and all,
        // under the key a card knows a rendition by.
        val resolved = hosterLoader.resolveRendition(
            source = source,
            video = video,
            sharedKey = sharedKey(playable, hosterIndex, videoIndex),
        ) ?: return null
        // AM (PLAYABLE_ON_THIS_DEVICE): a rendition this device cannot play is
        // one that cannot be played, which is what null already means here.
        if (!hosterLoader.playableHere(source, resolved)) return null
        val url = resolved.videoUrl.takeIf { it != "null" } ?: return null
        val httpSource = playable.httpSource
        return playable.copy(
            url = url,
            httpHeaderFields = httpHeaderFields(resolved, httpSource),
            headers = resolved.headers ?: httpSource?.headers,
            hosterIndex = hosterIndex,
            videoIndex = videoIndex,
            quality = resolved.videoTitle.takeIf { it.isNotEmpty() },
        )
    }
    // <-- AM (SCROLLER_QUALITY)

    companion object {
        /**
         * The streams an entry's own listing states, or null where it states
         * none.
         *
         * Public and free of everything else this class does, because it is
         * the one part the session player needs: it has its own resolution for
         * entries the listing says nothing about, and needs no episode list,
         * hoster or video list for the ones it does.
         */

        fun statedBy(anime: Anime, source: AnimeSource?): Result.Playable? =
            statedBy(ScrollerFeedMedia.from(anime), source)

        // AM (ENTRY_SCROLLER) -->
        /**
         * The same, for a card that may be an episode.
         *
         * The episode's own memo first: a source that states its media per
         * episode states it there, and that is the only statement that can be
         * right for every card in a multi-episode feed. The entry's memo is
         * taken only where the entry IS the clip - see
         * [ScrollerCardRef.mayUseEntryMedia].
         */
        fun statedBy(card: ScrollerCardRef, source: AnimeSource?): Result.Playable? =
            statedBy(card.statedMedia(), source)
        // <-- AM (ENTRY_SCROLLER)

        private fun statedBy(media: ScrollerFeedMedia?, source: AnimeSource?): Result.Playable? {
            val feed = media ?: return null
            val httpSource = source as? AnimeHttpSource
            return Result.Playable(
                url = feed.videoUrl,
                audioUrl = feed.audioUrl,
                httpHeaderFields = httpSource?.let { httpHeaderFields(null, it) },
                httpSource = httpSource,
                headers = httpSource?.headers,
            )
        }

        /**
         * Mirrors PlayerViewModel's own http options: the video's headers if
         * it carries any, otherwise the source's, flattened into the
         * comma-separated form mpv expects with commas inside values escaped.
         */
        fun httpHeaderFields(video: Video?, httpSource: AnimeHttpSource?): String? {
            httpSource ?: return null
            return (video?.headers ?: httpSource.headers)
                .toMultimap()
                .mapValues { it.value.firstOrNull() ?: "" }
                .map { it.key + ": " + it.value.replace(",", "\\,") }
                .joinToString(",")
                .takeIf { it.isNotEmpty() }
        }

        /**
         * Routes [playable]'s video through the app's media cache proxy, so
         * bytes already fetched for an entry are still there the next time
         * anything plays it.
         *
         * The cache key is the entry, shared by every consumer of it: the feed
         * pulls a clip as you scroll past it, and opening that same clip in
         * the player then reads those bytes instead of fetching the file
         * again. That sharing is the whole reason this is one function rather
         * than one per host - the player fetching its own copy under its own
         * key is why opening an entry from the feed buffered as though nothing
         * had ever been fetched.
         *
         * [owner] identifies the consumer, not the content, so two hosts
         * holding the same entry open do not drop each other's registration.
         */
        fun cacheableUrl(
            context: Context,
            retainMaxBytes: Long,
            animeId: Long,
            playable: Result.Playable,
            owner: String,
            // AM (ONE_ADAPTIVE_TIMELINE): true for a registration that exists
            // only to read a rendition's tables, which must yield to what is
            // playing - the same flag the player's index reads carry.
            throttled: Boolean = false,
        ): String = proxied(
            context,
            retainMaxBytes,
            playable,
            playable.url,
            // AM (SCROLLER_QUALITY)
            cacheKey(animeId, playable.quality),
            owner,
            throttled,
        )

        // AM (A_PAIRS_AUDIO_IS_CACHED_TOO) -->
        /**
         * Routes [playable]'s separate audio through the same cache, or null
         * where it has none.
         *
         * Every host used to hand the audio url to mpv as it came, so the half
         * of a pair that runs the length of the entry was the half with no
         * cache: fetched cold on every play however recently the feed had
         * pulled it, read again from the network on every replay or seek, and
         * invisible to the proxy's rate limiter, which was left to share the
         * connection out against a video that was usually already held whole.
         *
         * Its own content key, so its bytes are not mistaken for the video's -
         * except for a same-file pair, where they ARE the video's and sharing
         * the key reads one copy for both instances instead of fetching two.
         * Its own owner as well: an owner holds one registration at a time and
         * replaces it on the next, so registering the audio under the video's
         * owner would drop the video's mapping, and mpv reopens that url on
         * every seek and reconnect. [audioOwner] is how a host releases it.
         */
        fun cacheableAudioUrl(
            context: Context,
            retainMaxBytes: Long,
            animeId: Long,
            playable: Result.Playable,
            owner: String,
        ): String? {
            val audioUrl = playable.audioUrl ?: return null
            val key = audioCacheKey(animeId, playable) ?: return null
            return proxied(context, retainMaxBytes, playable, audioUrl, key, audioOwner(owner))
        }

        /** The proxy owner a pair's audio is registered under, given its video's. */
        fun audioOwner(owner: String) = "$owner-audio"

        /**
         * The content key of [playable]'s separate audio stream, or null where
         * it has none: the video's own key for a same-file pair, otherwise one
         * of its own. Public so a download of the entry reads and fills the
         * same bytes as every host that plays it.
         */
        fun audioCacheKey(animeId: Long, playable: Result.Playable): String? {
            val audioUrl = playable.audioUrl ?: return null
            // AM (SCROLLER_QUALITY): the video's key carries the rendition, so
            // a same-file pair follows it; a separate audio file is the same
            // file whatever the video rendition is, so it does not.
            return if (audioUrl == playable.url) {
                cacheKey(animeId, playable.quality)
            } else {
                "${cacheKey(animeId)}-audio"
            }
        }
        // <-- AM (A_PAIRS_AUDIO_IS_CACHED_TOO)

        private fun proxied(
            context: Context,
            retainMaxBytes: Long,
            playable: Result.Playable,
            url: String,
            cacheKey: String,
            owner: String,
            // AM (ONE_ADAPTIVE_TIMELINE)
            throttled: Boolean = false,
        ): String {
            val httpSource = playable.httpSource ?: return url
            if (!url.startsWith("http")) return url
            if (url.contains("127.0.0.1") || url.contains("localhost")) return url

            // Whether anything is retained at all is the "Episode cache limit"
            // preference's decision, not any one host's.
            MediaProxyServer.attachCache(MediaCache.get(context, retainMaxBytes > 0, retainMaxBytes))

            return MediaProxyServer.proxyUrlFor(
                url = url,
                headers = playable.headers ?: httpSource.headers,
                httpClient = httpSource.client,
                cacheKey = cacheKey,
                owner = owner,
                // AM (ONE_ADAPTIVE_TIMELINE)
                throttled = throttled,
            )?.second ?: url
        }

        /** The entry's content key, which every host of it shares. */
        /**
         * The content key an entry's clip is cached under.
         *
         * AM (SCROLLER_QUALITY): the rendition is part of it. It was the entry
         * alone, which was true while a card had exactly one rendition for the
         * life of the feed - and the moment a card can be switched it stops
         * being true in the worst way: the new url would register under the key
         * the old rendition's bytes are already held at, and the proxy would
         * serve those bytes as this file's. A stated pair keeps the bare key,
         * because it has no rendition to name and the player and the downloader
         * read its bytes by that key.
         */
        fun cacheKey(animeId: Long, quality: String? = null): String {
            val base = "scroller-a$animeId"
            val safe = quality?.filter { it.isLetterOrDigit() }?.take(MAX_QUALITY_KEY_LENGTH)
            return if (safe.isNullOrEmpty()) base else "$base-q$safe"
        }

        /** As MediaProxyServer's own key does, so the two read alike. */
        private const val MAX_QUALITY_KEY_LENGTH = 24

        // AM (PRELOAD_PROGRESSIVE_FILES) -->
        /**
         * Warms the opening bytes of [playable]'s files under the keys every
         * host of the entry reads them by, so the load that follows starts from
         * disk. Blocking: call it from an IO context. Silent on failure, like
         * every warm.
         */
        fun warm(context: Context, retainMaxBytes: Long, animeId: Long, playable: Result.Playable) {
            val httpSource = playable.httpSource ?: return
            MediaProxyServer.attachCache(MediaCache.get(context, retainMaxBytes > 0, retainMaxBytes))
            val headers = playable.headers ?: httpSource.headers
            // AM (SCROLLER_QUALITY)
            val videoKey = cacheKey(animeId, playable.quality)
            MediaProxyServer.warmFileHead(playable.url, headers, httpSource.client, videoKey)
            val audioUrl = playable.audioUrl ?: return
            val audioKey = audioCacheKey(animeId, playable)?.takeIf { it != videoKey } ?: return
            MediaProxyServer.warmFileHead(audioUrl, headers, httpSource.client, audioKey)
        }
        // <-- AM (PRELOAD_PROGRESSIVE_FILES)

        /**
         * Generous enough that scrolling back through what was just watched is
         * free, bounded so a long session does not hold every url it ever saw.
         */
        private const val MAX_CACHED = 128

        // AM (A_SPECULATIVE_RESOLVES_YIELD_TO_REAL_ONES): the ceiling a
        // speculative resolve measures itself against, below
        // SourceRequestBudget's own. Expressed as a smaller permit count rather
        // than a separate window, so the reserve is simply the difference: once
        // a source's window holds this many requests from any consumer,
        // speculative work stops and whatever remains of the real ceiling is
        // there for a listing load or a card the user opened.
        private const val SPECULATIVE_PERMITS = SourceRequestBudget.DEFAULT_PERMITS / 2
    }
}
// <-- AM (BROWSE_SCROLLER)
