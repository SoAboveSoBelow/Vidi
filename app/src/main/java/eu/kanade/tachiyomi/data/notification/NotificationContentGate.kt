// AM (ADULT_NOTIFICATIONS) -->
package eu.kanade.tachiyomi.data.notification

import animiru.domain.anime.repository.AdultContentRepository
import dev.zacsweers.metro.Inject
import eu.kanade.domain.anime.interactor.IsAdultContent
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop

/**
 * What every notification that names an entry asks before showing it: does
 * "Hide notification content" hide this one. The scope rule itself lives in
 * [SecurityPreferences.hidesNotificationContent]; this joins it to the entry
 * resolver so a notifier asks one question instead of composing the two.
 *
 * Notifications that name no single entry - backup and sync progress, which list
 * whatever titles they are passing through - keep reading the switch alone:
 * there is nothing settled to classify there, so in either scope they hide.
 */
@Inject
class NotificationContentGate(
    private val securityPreferences: SecurityPreferences,
    private val isAdultContent: IsAdultContent,
    adultContentRepository: AdultContentRepository,
) {

    /**
     * Emits after anything changes that can change what [hides] answers: the
     * switch, its scope, a source override, an entry override. Not on collection
     * - only on a change - so a notification already on screen re-checks itself
     * when it could be wrong, and at no other time.
     *
     * A tracker's verdict is not observed: it only changes when a track is bound
     * or refreshed, and the notification posted after that reads it anyway.
     */
    val changes: Flow<Unit> = combine(
        securityPreferences.hideNotificationContent.changes(),
        securityPreferences.hideNotificationContentScope.changes(),
        securityPreferences.adultSourceOverrides.changes(),
        adultContentRepository.overrideChanges(),
    ) { _, _, _, _ -> }
        .drop(1)

    /** For an entry by id. Resolves the entry only when the scope needs it. */
    suspend fun hides(animeId: Long): Boolean {
        return securityPreferences.hidesNotificationContent { isAdultContent.await(animeId) }
    }

    /** For a verdict resolved earlier, by a caller that cannot suspend where it posts. */
    fun hides(isAdult: Boolean): Boolean {
        return securityPreferences.hidesNotificationContent { isAdult }
    }
}
// <-- AM (ADULT_NOTIFICATIONS)
