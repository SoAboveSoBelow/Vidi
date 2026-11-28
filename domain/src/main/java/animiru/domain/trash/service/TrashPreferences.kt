// AM (TRASH) -->
package animiru.domain.trash.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

@Inject
@SingleIn(AppScope::class)
class TrashPreferences(
    preferenceStore: PreferenceStore,
) {

    val scope: Preference<TrashScope> = preferenceStore.getEnum("trash_scope", TrashScope.Local)

    val retention: Preference<TrashRetention> = preferenceStore.getEnum(
        "trash_retention",
        TrashRetention.OneMonth,
    )
}

/**
 * Which deletions are recoverable.
 *
 * [Local] is the default because of what the two kinds of content cost to get
 * back. A download is a re-download: the source still has it. Local content has
 * no second copy anywhere - deleting it is the only way to lose it, so that is
 * the deletion worth catching, and the one most worth not making the user opt
 * into after the fact.
 */
enum class TrashScope {
    /** Every deletion is recoverable - downloads included. */
    All,

    /** Only local content; a deleted download is gone when it is deleted. */
    Local,

    /** Nothing. Deleting deletes, which is what it did before the trash existed. */
    None,
}

/**
 * How long the trash keeps something before deleting it for real.
 *
 * A short list of fixed durations rather than a typed number, which is what the
 * app offers everywhere else a value comes out of a small set.
 */
enum class TrashRetention(val duration: Duration?) {
    OneMonth(30.days),
    TwoWeeks(14.days),
    OneWeek(7.days),
    FiveDays(5.days),
    ThreeDays(3.days),
    OneDay(1.days),
    EightHours(8.hours),
    TwoHours(2.hours),

    /** Kept until the user deletes it themselves. */
    Never(null),
}
// <-- AM (TRASH)
