package eu.kanade.tachiyomi.ui.player.loader

import animiru.domain.player.service.PlayerPreferences
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.media.MediaProxyServer
import eu.kanade.tachiyomi.data.media.PlayableRenditions
import eu.kanade.tachiyomi.data.media.RenditionTimeline
import eu.kanade.tachiyomi.data.media.ResolvedVideoCache
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.ui.player.components.HosterState
import eu.kanade.tachiyomi.ui.player.components.getChangedAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

@Inject
class HosterLoader(
    private val episodeLoader: EpisodeLoader,
    // AM (ADAPTIVE_QUALITY): the quality preference is read here because this
    // is the one selection every surface goes through - see selectBestVideo.
    private val playerPreferences: PlayerPreferences,
    // AM (PLAYABLE_ON_THIS_DEVICE): the client a rendition's tables are read
    // with when its source has none of its own.
    private val networkHelper: NetworkHelper,
) {
    /**
     * Check for the best video from the current hosterState.
     *
     * The first video with the `preferred` attribute is selected, however
     * if no such video is selected the video closest to the viewer's quality
     * preference is selected, and failing that the first video with a non-empty
     * url. If there are no viable videos at all, an error is thrown.
     *
     * AM (ADAPTIVE_QUALITY): the quality tier is new, and it is the reason this
     * is "best" at all rather than "first". Which HOSTER is chosen is untouched
     * in every case - that is failover, it has its own order, and the
     * `preferred` flag is the only thing that speaks to it.
     *
     * Which rendition within that hoster is not the flag's at all. The app
     * cannot see whether the flag came from a choice made in the source's
     * settings or from the extension's own default - nothing distinguishes the
     * two by the time a Video reaches here, and most extensions ship a quality
     * default. Gating on Preference.isSet was an attempt to settle that from
     * the other side, and it still left the common case wrong: the app's own
     * default is Adaptive, Adaptive asked for nothing, and the flag decided.
     *
     * So the split is by question rather than by provenance. Which source to
     * take is the flag's, including the right to cut the walk short. Which
     * rendition of it to play is the preference's, always.
     *
     * AM (PLAYABLE_ON_THIS_DEVICE): every rendition this device is known not
     * to be able to play is left out, so Adaptive's "best there is" is the best
     * this device can show - for a download as much as for playback, since
     * what is downloaded here is watched here. Unless that leaves nothing:
     * then the renditions there are stay in, the lesser wrong being to have
     * what there is.
     *
     * @return the indices of the hoster & video
     */
    fun selectBestVideo(hosterState: List<HosterState>): Pair<Int, Int> {
        val availableHosters = hosterState.withIndex()
            .filter { (_, state) -> state is HosterState.Ready }

        // Declared here rather than beside its own tier: the preferred-hoster
        // branch needs it too, to find the rendition closest to the preference
        // among everything that hoster offers and not just among flagged ones.
        val anyValid: (Pair<Video, Video.State>) -> Boolean = { (v, s) ->
            (v.videoUrl.isNotEmpty() && s == Video.State.READY) || s == Video.State.QUEUE
        }
        // AM (PLAYABLE_ON_THIS_DEVICE) -->
        val excludeUnplayable = availableHosters.any { (_, state) ->
            val hoster = state as HosterState.Ready
            (hoster.videoList zip hoster.videoState).any { anyValid(it) && !PlayableRenditions.isUnplayable(it.first) }
        }
        val firstValid: (Pair<Video, Video.State>) -> Boolean = {
            anyValid(it) && !(excludeUnplayable && PlayableRenditions.isUnplayable(it.first))
        }
        // <-- AM (PLAYABLE_ON_THIS_DEVICE)

        // Check for first preferred
        val isPreferred: (Pair<Video, Video.State>) -> Boolean = { (v, s) ->
            v.preferred && (s == Video.State.READY || s == Video.State.QUEUE) &&
                // AM (PLAYABLE_ON_THIS_DEVICE)
                !(excludeUnplayable && PlayableRenditions.isUnplayable(v))
        }
        val prefHosterIdx = availableHosters.indexOfFirst {
            (it.value as HosterState.Ready).let { hoster ->
                hoster.videoList zip hoster.videoState
            }.any(isPreferred)
        }
        if (prefHosterIdx != -1) {
            val videoList = (availableHosters[prefHosterIdx].value as HosterState.Ready).let { hoster ->
                hoster.videoList zip hoster.videoState
            }
            // AM (ADAPTIVE_QUALITY): the hoster the flag chose, at the quality
            // the preference asks for. They are different questions - which
            // source to take and which rendition of it - and the flag only
            // answers the first.
            val prefVideoIdx = preferredVideoIdx(videoList, firstValid)
                ?: videoList.indexOfFirst(isPreferred)
            return availableHosters[prefHosterIdx].index to prefVideoIdx
        }

        // Check for first video with non-empty url
        val firstAvailableHosterIdx = availableHosters.indexOfFirst {
            (it.value as HosterState.Ready).let { hoster ->
                hoster.videoList zip hoster.videoState
            }.any(firstValid)
        }
        if (firstAvailableHosterIdx != -1) {
            val videoList = (availableHosters[firstAvailableHosterIdx].value as HosterState.Ready).let { hoster ->
                hoster.videoList zip hoster.videoState
            }
            // AM (ADAPTIVE_QUALITY)
            val firstVideoIdx = preferredVideoIdx(videoList, firstValid)
                ?: videoList.indexOfFirst(firstValid)
            return availableHosters[firstAvailableHosterIdx].index to firstVideoIdx
        }

        // No success
        return Pair(-1, -1)
    }

    // AM (ADAPTIVE_QUALITY) -->
    /**
     * The index in [videoList] of the rendition the quality preference asks
     * for, or null where nothing in it is usable.
     *
     * Adaptive asks for the best there is. It used to ask for nothing - no
     * target, fall through to the source's flag - on the grounds that a target
     * is the one thing adaptation is not. That is true of where it ENDS and
     * wrong about where it starts: a viewer on Adaptive with 4K in the list and
     * 1080p playing is not watching adaptation, they are watching the
     * extension's default, and on a surface that does not adapt yet they will
     * watch it forever. So it starts at the top and the timeline brings it down
     * if the connection cannot hold it - which is the direction that costs
     * nothing, since a down-switch appends after what is already loaded and has
     * no deadline to miss.
     *
     * A fixed quality asks for the nearest rendition at or below it, and the
     * lowest there is where a source offers nothing that low. Going over the
     * target is the lesser wrong: it costs bandwidth that was not asked for,
     * where the alternative is refusing to play an episode with one rendition.
     *
     * Best-first is RenditionTimeline.orderedByQuality, the order the quality
     * sheet draws, so "the best there is" is the row sitting at the top of the
     * list the viewer is looking at. Heights are only consulted to match a
     * fixed target against, and a list whose heights cannot be read falls back
     * to that same order rather than to the source's own.
     */
    private fun preferredVideoIdx(
        videoList: List<Pair<Video, Video.State>>,
        usable: (Pair<Video, Video.State>) -> Boolean,
    ): Int? {
        // AM (A_A_ONE_RULE_FOR_WHICH_ONE): through pickRendition, asking for
        // nothing in particular - which is what "the preference decides" is.
        return pickRendition(
            videos = videoList.map { it.first },
            requestedQuality = null,
            usable = { index -> usable(videoList[index]) },
        )?.index
    }

    /**
     * A chosen rendition's index, and whether it is the quality that was asked
     * for rather than the nearest thing to it.
     *
     * [exact] is for a caller with somewhere else to look - a hoster walk that
     * would rather have the asked-for quality from the third hoster than an
     * approximation from the first. A caller with one list to choose from has
     * no use for it: the pick is the answer either way.
     */
    class RenditionPick(val index: Int, val exact: Boolean)

    /**
     * The index in [videos] of the rendition to play or fetch, or null where
     * nothing in it is usable.
     *
     * THE ONE PLACE THIS IS DECIDED. A download used to decide it for itself,
     * by string equality on the label - so "1080p" asked for and "1080p (hls)"
     * offered was a miss, and the miss fell through to best-available. That was
     * a second answer to a question this already answers, which is the problem
     * worth fixing rather than the string compare: two rules drift, and the one
     * that drifts is the one nobody is looking at.
     *
     * [requestedQuality] is a label a caller has already settled on - the
     * quality a download was queued at, read back to re-resolve a dead link.
     * Null means nobody has chosen, and the viewer's preference decides, which
     * is every playing surface. A label that carries no readable height falls
     * back to the preference too, since there is nothing in it to match on.
     *
     * The label is matched first and literally, because a caller that names a
     * rendition exactly as the source spells it means that one. Everything else
     * is RenditionTimeline.pickForTarget - nearest at or below the target, the
     * lowest on offer where a source has nothing that low - so the quality
     * sheet, the HLS master narrowing, the feed, the player and a download all
     * answer with the same rule.
     */
    fun pickRendition(
        videos: List<Video>,
        requestedQuality: String? = null,
        usable: (Int) -> Boolean = { true },
    ): RenditionPick? {
        val usableIndices = videos.indices.filter(usable)
        if (usableIndices.isEmpty()) return null
        // AM (PLAYABLE_ON_THIS_DEVICE): see selectBestVideo - the renditions
        // this device can play, unless there are none.
        val candidates = usableIndices.filterNot { PlayableRenditions.isUnplayable(videos[it]) }
            .ifEmpty { usableIndices }

        val asked = requestedQuality?.let { RenditionTimeline.heightOf(it, null) } ?: qualityTarget()
        // AM (USABLE_QUALITY): nobody asked for a height, so aim at the
        // tallest rendition worth choosing on this device - see
        // PlayableRenditions.ceilingHeight.
        val target = asked ?: PlayableRenditions.ceilingHeight(candidates.map { videos[it] })

        if (requestedQuality != null) {
            candidates.firstOrNull { videos[it].videoTitle == requestedQuality }
                ?.let { return RenditionPick(index = it, exact = true) }
        }

        val pick = RenditionTimeline.pickForTarget(
            items = candidates,
            label = { videos[it].videoTitle },
            resolution = { videos[it].resolution },
            bitrate = { videos[it].bitrate },
            targetHeight = target,
        ) ?: return null

        val chosen = candidates[pick]
        // Exact because the height asked for is the height chosen - which is
        // what pickForTarget returns whenever a source has it, so this is a
        // reading of the answer rather than a second search for it.
        val chosenHeight = RenditionTimeline.heightOf(videos[chosen].videoTitle, videos[chosen].resolution)
        return RenditionPick(index = chosen, exact = asked != null && chosenHeight == asked)
    }

    /**
     * AM (A_A_ONE_RULE_FOR_WHICH_ONE): the one read of the quality preference,
     * and the one write of the target the proxy narrows a master against.
     *
     * The proxy takes no dependencies - nothing in data/media reaches for a
     * preference - so it has to be told. Told from here, because this is where
     * the preference is read to choose a rendition, and a master's variants are
     * the same choice taken one level down.
     */
    private fun qualityTarget(): Int? =
        playerPreferences.videoQuality.get().targetHeight
            .also { MediaProxyServer.qualityTargetHeight = it }
    // <-- AM (ADAPTIVE_QUALITY)

    class EarlyReturnException(
        val video: Video,
        // AM (SCROLLER_QUALITY): which rendition this was, so the early return
        // carries the same answer the ordinary path below does.
        val hosterIndex: Int,
        val videoIndex: Int,
    ) : Exception()

    // AM (SCROLLER_QUALITY) -->
    /**
     * A chosen rendition, and the hoster states it was chosen out of.
     *
     * [selectVideo] built these states on the way to its answer and used to
     * drop them at its return, which is why a surface that resolves through it
     * - the feed, an external player, a download - had a quality but no
     * qualities: nothing downstream could name what else there was. They are
     * the same HosterState list the player keeps, so the same quality sheet
     * draws them.
     *
     * [hosterIndex] and [videoIndex] are where [video] sits in them, which is
     * how a rendition is addressed everywhere else.
     */
    class Selection(
        val video: Video,
        val hosterStates: List<HosterState>,
        val hosterIndex: Int,
        val videoIndex: Int,
    )
    // <-- AM (SCROLLER_QUALITY)

    /**
     * Return the first loaded and valid "best" video, based on the criteria in the function `selectBestVideo` above.
     *
     * @param source The source for the episode
     * @param hosterList the list of hosters
     * @return the video, or null if no valid video was found
     */
    suspend fun getBestVideo(source: AnimeSource, hosterList: List<Hoster>): Video? =
        // AM (SCROLLER_QUALITY): the same walk, asked for less of its answer.
        selectVideo(source, hosterList)?.video

    /** [getBestVideo]'s own answer, with the renditions it chose between. */
    suspend fun selectVideo(source: AnimeSource, hosterList: List<Hoster>): Selection? {
        val hosterStates = MutableList<HosterState>(hosterList.size) { HosterState.Idle("") }

        return try {
            withContext(Dispatchers.IO) {
                hosterList.mapIndexed { hosterIdx, hoster ->
                    async {
                        val hosterState = episodeLoader.loadHosterVideos(source, hoster)
                        hosterStates[hosterIdx] = hosterState

                        if (hosterState is HosterState.Ready) {
                            val flagged = hosterState.videoList.indexOfFirst { it.preferred && !it.initialized }
                            // AM (ADAPTIVE_QUALITY) -->
                            // The flag short-circuits the walk, but it does not
                            // get to pick the rendition once the viewer has set
                            // a quality. This return is why the preference
                            // looked ignored everywhere it mattered: the player
                            // reaches selectBestVideo below and honoured it,
                            // while the feed, a download and an external player
                            // all come through here and took the flagged
                            // rendition before that line was ever reached.
                            //
                            // What the flag is kept for is the latency it was
                            // added for - a hoster that has what the viewer
                            // wants is the one worth waiting for, and the
                            // others are cancelled - so the short-circuit
                            // stands and only the index changes.
                            val wanted = preferredVideoIdx(
                                videoList = hosterState.videoList zip hosterState.videoState,
                                // Nothing here is resolved yet - that is what
                                // this path is about - so an unresolved
                                // rendition counts as usable.
                                usable = { (v, st) ->
                                    (
                                        (v.videoUrl.isNotEmpty() && st == Video.State.READY) ||
                                            st == Video.State.QUEUE ||
                                            !v.initialized
                                        ) &&
                                        // AM (PLAYABLE_ON_THIS_DEVICE): by its
                                        // label, the one thing known before
                                        // it is resolved.
                                        !PlayableRenditions.isUnplayable(v)
                                },
                            )
                            val prefIndex = if (flagged == -1) -1 else wanted ?: flagged
                            // <-- AM (ADAPTIVE_QUALITY)
                            if (prefIndex != -1) {
                                val video = hosterState.videoList[prefIndex]
                                hosterStates[hosterIdx] =
                                    (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                                        prefIndex,
                                        video,
                                        Video.State.LOAD_VIDEO,
                                    )

                                val resolvedVideo = getResolvedVideo(source, video)
                                // AM (PLAYABLE_ON_THIS_DEVICE) -->
                                // Resolved but not playable here: kept, as the
                                // resolved rendition it is, and left to the walk
                                // below - which leaves it out, or plays it when
                                // nothing else can be.
                                if (resolvedVideo?.videoUrl?.isNotEmpty() == true &&
                                    !playableHere(source, resolvedVideo)
                                ) {
                                    hosterStates[hosterIdx] =
                                        (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                                            prefIndex,
                                            resolvedVideo,
                                            Video.State.READY,
                                        )
                                    return@async
                                }
                                // <-- AM (PLAYABLE_ON_THIS_DEVICE)
                                if (resolvedVideo?.videoUrl?.isNotEmpty() == true) {
                                    // AM (SCROLLER_QUALITY): the rendition this
                                    // walk settled on, marked resolved before it
                                    // is handed over. It was left in LOAD_VIDEO
                                    // because the states died at this return and
                                    // nothing ever read them; now a card draws
                                    // them, and the quality it is playing sat in
                                    // the sheet with a spinner beside it that
                                    // could never finish.
                                    hosterStates[hosterIdx] =
                                        (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                                            prefIndex,
                                            resolvedVideo,
                                            Video.State.READY,
                                        )
                                    coroutineContext.cancelChildren()
                                    throw EarlyReturnException(resolvedVideo, hosterIdx, prefIndex)
                                }

                                hosterStates[hosterIdx] =
                                    (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                                        prefIndex,
                                        video,
                                        Video.State.ERROR,
                                    )
                            }
                        }
                    }
                }.awaitAll()

                var (hosterIdx, videoIdx) = selectBestVideo(hosterStates)
                while (hosterIdx != -1) {
                    val hosterState = hosterStates[hosterIdx] as HosterState.Ready
                    val video = hosterState.videoList[videoIdx]
                    hosterStates[hosterIdx] =
                        (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                            videoIdx,
                            video,
                            Video.State.LOAD_VIDEO,
                        )

                    val resolvedVideo = getResolvedVideo(source, video)
                    if (resolvedVideo?.videoUrl?.isNotEmpty() == true) {
                        // AM (SCROLLER_QUALITY): resolved, for the same reason
                        // as the early return above.
                        hosterStates[hosterIdx] =
                            (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                                videoIdx,
                                resolvedVideo,
                                Video.State.READY,
                            )
                        // AM (PLAYABLE_ON_THIS_DEVICE) -->
                        // Its tables say this device cannot play it: asked
                        // again, the selection now knows that and leaves it
                        // out - unless nothing else is left, when it comes
                        // back as the answer and is played.
                        if (!playableHere(source, resolvedVideo)) {
                            val next = selectBestVideo(hosterStates)
                            if (next != hosterIdx to videoIdx) {
                                hosterIdx = next.first
                                videoIdx = next.second
                                continue
                            }
                        }
                        // <-- AM (PLAYABLE_ON_THIS_DEVICE)
                        coroutineContext.cancelChildren()
                        // AM (SCROLLER_QUALITY)
                        return@withContext Selection(
                            video = resolvedVideo,
                            hosterStates = hosterStates.toList(),
                            hosterIndex = hosterIdx,
                            videoIndex = videoIdx,
                        )
                    }

                    hosterStates[hosterIdx] =
                        (hosterStates[hosterIdx] as HosterState.Ready).getChangedAt(
                            videoIdx,
                            video,
                            Video.State.ERROR,
                        )
                    val newResult = selectBestVideo(hosterStates)
                    hosterIdx = newResult.first
                    videoIdx = newResult.second
                }

                coroutineContext.cancelChildren()
                return@withContext null
            }
        } catch (e: EarlyReturnException) {
            // AM (SCROLLER_QUALITY): the states as they stand, which for this
            // path is the one hoster that answered first and whatever the
            // others had reached before they were cancelled - the same
            // part-loaded picture the player's own sheet shows mid-load.
            Selection(
                video = e.video,
                hosterStates = hosterStates.toList(),
                hosterIndex = e.hosterIndex,
                videoIndex = e.videoIndex,
            )
        }
    }

    // AM (ONE_QUALITY_RESOLUTION) -->
    /**
     * Resolves [video] to something playable, through the shared link cache.
     *
     * The single path from "this rendition" to "a url for it", for every
     * surface. There were two: this one, with the cache in front of it and an
     * empty url treated as a failure, and the feed's, which called
     * [getResolvedVideo] bare - so a quality the player or the downloader had
     * already resolved was resolved again for a card, a resolution a card paid
     * for was thrown away, and an extension that answers with an empty url was
     * a failure on one surface and a playable video on the other. One of them
     * was strictly worse; there is now one of them.
     *
     * [sharedKey] is the caller's own identity for (content, quality) - see
     * ResolvedVideoCache.key for the player's and the downloader's, and
     * ClipVideoResolver for a card's, whose transient episodes have no id to
     * key on. Null disables the cache for this call and nothing else.
     */
    suspend fun resolveRendition(source: AnimeSource?, video: Video, sharedKey: String?): Video? {
        ResolvedVideoCache.get(sharedKey)?.let { return it }
        val resolved = getResolvedVideo(source, video) ?: return null
        if (resolved.videoUrl.isEmpty()) return null
        ResolvedVideoCache.put(sharedKey, resolved)
        return resolved
    }
    // <-- AM (ONE_QUALITY_RESOLUTION)

    // AM (PLAYABLE_ON_THIS_DEVICE) -->
    /**
     * Whether this device can play [video], which has been resolved - reading
     * its tables only where its label cannot say. See PlayableRenditions.probe.
     */
    suspend fun playableHere(source: AnimeSource?, video: Video): Boolean = withContext(Dispatchers.IO) {
        val httpSource = source as? AnimeHttpSource
        PlayableRenditions.probe(
            video = video,
            headers = video.headers ?: httpSource?.headers,
            client = httpSource?.client ?: networkHelper.client,
        )
    }
    // <-- AM (PLAYABLE_ON_THIS_DEVICE)

    suspend fun getResolvedVideo(source: AnimeSource?, video: Video): Video? {
        val resolvedVideo = if (source is AnimeHttpSource && !video.initialized) {
            try {
                source.resolveVideo(video)
            } catch (e: Exception) {
                if (e is CancellationException) {
                    throw e
                }

                null
            }
        } else {
            video
        }

        return resolvedVideo?.copy(initialized = true)
    }
}
