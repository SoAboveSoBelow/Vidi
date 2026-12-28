// AM (ADULT_NOTIFICATIONS) -->
package eu.kanade.domain.anime.interactor

import animiru.domain.anime.model.AdultContentInput
import animiru.domain.anime.repository.AdultContentRepository
import aniyomi.domain.merge.model.MERGED_SOURCE_ID
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest

/**
 * The one place that decides whether an entry is 18+.
 *
 * An entry inside an 18+ merge is 18+, whatever it would be on its own: the
 * merge is how the user groups it, so marking the merge marks everything in it,
 * including in places that name the child rather than the merge (a download,
 * a library update). Otherwise, first answer wins:
 * 1. the user's override on the entry;
 * 2. the trackers' verdict (AniList isAdult, MAL rx/black, Kitsu R18/not sfw) -
 *    these are per title, which is what makes them worth more than the source;
 * 3. for a merge parent, any child that is 18+ by these same rules;
 * 4. the source: the user's per-source override, else the extension's NSFW flag.
 *
 * Step 4 is a statement about the source, not the title, so on a source that
 * carries both kinds it marks every untracked title 18+. That is the intended
 * failure direction: a safe title's name hidden, never an 18+ one shown. A
 * tracker or an override clears it.
 *
 * Inputs are stored, not this verdict: each has exactly one writer (the override
 * dialog, the track write path, the source dialog, the extension), and
 * this reads them, so a verdict cannot go stale behind any of them.
 */
@Inject
class IsAdultContent(
    private val repository: AdultContentRepository,
    private val extensionManager: ExtensionManager,
    private val securityPreferences: SecurityPreferences,
) {

    suspend fun await(animeId: Long): Boolean {
        return resolve(animeId, useOwnOverride = true) || isInAdultMerge(animeId)
    }

    // AM (QUEUE_STAYS_OPEN) -->
    /** Which of [animeIds] are not 18+, again whenever the user changes an entry's or a source's answer. */
    fun subscribeNotAdult(animeIds: Set<Long>): Flow<Set<Long>> {
        return combine(
            repository.overrideChanges(),
            securityPreferences.adultSourceOverrides.changes(),
        ) { _, _ -> }
            .mapLatest { animeIds.filterNot { await(it) }.toSet() }
    }
    // <-- AM (QUEUE_STAYS_OPEN)

    /** What [await] would answer with no override on the entry itself, for the 18+ toggle. */
    suspend fun automatic(animeId: Long): Boolean {
        return resolve(animeId, useOwnOverride = false) || isInAdultMerge(animeId)
    }

    /**
     * Whether a merge [animeId] belongs to is 18+. One level, by construction: a
     * merge parent is never itself a merge child, and [resolve] on the parent
     * reads its children's own inputs, never their merges, so this cannot recurse.
     */
    private suspend fun isInAdultMerge(animeId: Long): Boolean {
        return repository.getMergeParentIds(animeId).any { resolve(it, useOwnOverride = true) }
    }

    /** Step 4 alone. */
    suspend fun isAdultSource(sourceId: Long): Boolean {
        return securityPreferences.isAdultSource(sourceId, extensionIsNsfw = isNsfwExtension(sourceId))
    }

    /** What [isAdultSource] would answer with no override on the source, for the source dialog. */
    suspend fun isNsfwExtension(sourceId: Long): Boolean {
        // Waits for the extension list to load, rather than reading an empty one
        // at startup and calling every source safe. A source with no installed
        // extension (local, stub, removed) has no flag to go by.
        return extensionManager.installedExtensionsFlow.first()
            .firstOrNull { ext -> ext.sources.any { it.id == sourceId } }
            ?.isNsfw
            ?: false
    }

    private suspend fun resolve(animeId: Long, useOwnOverride: Boolean): Boolean {
        val inputs = repository.getInputs(animeId)
        val own = inputs.firstOrNull { it.animeId == animeId } ?: return false
        if (useOwnOverride) own.override?.let { return it }
        own.trackerVerdict?.let { return it }
        if (own.source == MERGED_SOURCE_ID) {
            return inputs.any { it.animeId != animeId && it.decide() }
        }
        return isAdultSource(own.source)
    }

    private suspend fun AdultContentInput.decide(): Boolean {
        return override ?: trackerVerdict ?: isAdultSource(source)
    }
}
// <-- AM (ADULT_NOTIFICATIONS)
