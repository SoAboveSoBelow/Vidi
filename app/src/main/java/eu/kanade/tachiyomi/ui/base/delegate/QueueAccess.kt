// AM (QUEUE_STAYS_OPEN) -->
package eu.kanade.tachiyomi.ui.base.delegate

import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.ui.player.PlayerMediaHolder
import eu.kanade.tachiyomi.ui.player.PlayerViewModel
import eu.kanade.tachiyomi.ui.player.SessionKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Whether a locked app may show what it is showing: the player, and nothing else.
 *
 * Everything the player can go to by itself is in its queue, so the queue needs no
 * list of what is allowed. An 18+ entry in it is hidden there, and asked about before
 * it plays - see PlayerViewModel.changeEpisode. What takes the user out of the queue is the player no longer
 * covering the app - minimised, closed, or left for an entry - whichever control
 * did it, and that is the one thing asked here.
 */
internal class QueueAccess(private val preferences: SecurityPreferences) {

    val isOpen: Boolean
        get() = allows(PlayerMediaHolder.current) && PlayerMediaHolder.current?.isDummyPipActive == false

    /** [isOpen], as it changes. */
    val changes: Flow<Boolean> = combine(
        PlayerMediaHolder.playbackRequestFlow,
        PlayerMediaHolder.currentFlow.flatMapLatest { holder ->
            if (holder == null) {
                flowOf(Unit)
            } else {
                combine(
                    holder.isDummyPipActiveFlow,
                    holder.viewModelFlow.flatMapLatest { viewModel ->
                        viewModel?.stateData?.map { viewModel.isPlayingAdult() }?.distinctUntilChanged()
                            ?: flowOf(true)
                    },
                ) { _, _ -> }
            }
        },
        preferences.keepQueueOpen.changes(),
        preferences.lockAdultQueue.changes(),
    ) { _, _, _, _ -> }
        .map { isOpen }
        .distinctUntilChanged()

    /**
     * Puts the player back over the app after the user declined to unlock, and says
     * whether it could: there may be no session, or one that is locked itself.
     */
    fun returnToPlayer(): Boolean {
        val holder = PlayerMediaHolder.current
        if (!allows(holder)) return false
        holder?.isDummyPipActive = false
        return true
    }

    private fun allows(holder: PlayerMediaHolder?): Boolean {
        if (!preferences.keepQueueOpen.get()) return false
        if (PlayerMediaHolder.playbackRequestFlow.value == null) return false
        val viewModel = holder?.takeIf { it.hasAdoptedPlayer }?.viewModel ?: return false
        return !preferences.lockAdultQueue.get() || !viewModel.isPlayingAdult()
    }

    private fun PlayerViewModel.isPlayingAdult(): Boolean {
        // A file opened from another app is no entry, so nothing says it is 18+.
        if (settledSessionKey is SessionKey.External) return false
        val state = stateData.value
        return state.currentEpisode?.let(state::isAdult) ?: true
    }
}
// <-- AM (QUEUE_STAYS_OPEN)
