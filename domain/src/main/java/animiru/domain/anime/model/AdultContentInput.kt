// AM (ADULT_NOTIFICATIONS) -->
package animiru.domain.anime.model

/**
 * What can be known about one entry row's 18+ status, before deciding: the
 * user's own override, the trackers' verdict and the source. Decided in
 * IsAdultContent, in that order of precedence.
 *
 * [trackerVerdict] combines every tracker bound to the row: true if any says
 * 18+, false if at least one answered and none said so, null if none answered.
 */
data class AdultContentInput(
    val animeId: Long,
    val source: Long,
    val override: Boolean?,
    val trackerVerdict: Boolean?,
)
// <-- AM (ADULT_NOTIFICATIONS)
