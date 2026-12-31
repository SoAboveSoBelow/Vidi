package aniyomi.ui.browse.scroller

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import eu.kanade.tachiyomi.ui.player.components.SystemAwakeOverlay
import eu.kanade.tachiyomi.ui.player.mpv.MPVPlayer
import kotlinx.coroutines.flow.collectLatest

// AM (A_CARD_DRAWS_ONLY_ITS_OWN_CHANGES) -->
/**
 * What one card draws of its feed's playback.
 *
 * The feed keeps these in one place for all cards - which has an instance, which
 * has a frame, what shape each is - and a card that reads there is redrawn when
 * any of them changes for any card. Every card on screen was redrawn for each
 * that got an instance, a frame or a shape, in the middle of the scroll that
 * brings all three. Derived, a card hears of a change only when its own answer
 * is another one.
 */
@Stable
class ScrollerCardState internal constructor(playback: ScrollerPlaybackState, cardId: Long) {
    val player: ScrollerPlayer? by derivedStateOf { playback.playerFor(cardId) }
    val hasFrame: Boolean by derivedStateOf { playback.hasFrame(cardId) }
    val aspectRatio: Float? by derivedStateOf { playback.aspectRatios[cardId] }
    val isFullscreen: Boolean by derivedStateOf { playback.fullscreenAnimeId == cardId }
}

@Composable
fun rememberScrollerCardState(playback: ScrollerPlaybackState?, cardId: Long): ScrollerCardState? =
    remember(playback, cardId) { playback?.let { ScrollerCardState(it, cardId) } }

/**
 * How much a card [distance] away from the watched one may load, or null for one
 * too far away to hold an instance.
 *
 * AM (SCROLLER_PRELOAD_TIERS): by how close it is. The ladder is Media3's
 * DefaultPreloadManager guide's: the cards either side of the playing one get a
 * real range load, the ones beyond them only enough to be ready. The card behind
 * is Near as well as the one ahead - it is what a scroll back lands on, and it
 * had been getting the same two seconds as the card two ahead despite being one
 * step away.
 */
fun scrollerLoadTier(distance: Int, window: IntRange): MPVPlayer.CacheTier? = when (distance) {
    !in window -> null
    in -1..1 -> MPVPlayer.CacheTier.Near
    else -> MPVPlayer.CacheTier.Far
}

/**
 * Runs [block] each time the feed is slow enough to start something new, and
 * gives up on it when the feed speeds up again.
 *
 * AM (SCROLLER_SPEED_GATE): the same gate, waited at rather than read by the
 * card, which redrew every card each time it opened or closed.
 */
suspend fun ScrollSpeedTracker.whileSlow(block: suspend () -> Unit) {
    snapshotFlow { isFast }.collectLatest { isFast -> if (!isFast) block() }
}

/**
 * Keeps the screen on while the feed plays. On its own, so that a card starting
 * or stopping redraws this and not the screen the feed is on.
 */
@Composable
fun ScrollerAwakeOverlay(playback: ScrollerPlaybackState?) {
    SystemAwakeOverlay(paused = playback?.isPlayingClip != true)
}
// <-- AM (A_CARD_DRAWS_ONLY_ITS_OWN_CHANGES)
