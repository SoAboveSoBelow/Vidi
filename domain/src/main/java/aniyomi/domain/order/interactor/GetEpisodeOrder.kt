// AM (CUSTOM_EPISODE_ORDER) -->
package aniyomi.domain.order.interactor

import aniyomi.domain.episode.repository.EpisodeNameRepository
import aniyomi.domain.merge.interactor.GetMergedEpisodeList
import aniyomi.domain.merge.model.MERGED_SOURCE_ID
import aniyomi.domain.merge.model.MERGE_DEFAULT_SEASON_NUMBER
import aniyomi.domain.merge.model.MergeChildOrdering
import aniyomi.domain.merge.repository.MergeChildRepository
import aniyomi.domain.merge.repository.MergeEpisodeExclusionRepository
import aniyomi.domain.merge.repository.MergeSettingsRepository
import aniyomi.domain.order.model.EpisodeOrderOverride
import aniyomi.domain.order.model.ResolvedEpisodeOrder
import aniyomi.domain.order.repository.EpisodeOrderRepository
import aniyomi.domain.season.model.EntrySeason
import aniyomi.domain.season.repository.EntrySeasonRepository
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.domain.anime.interactor.GetAnime
import tachiyomi.domain.anime.model.Anime
import tachiyomi.domain.episode.model.Episode
import tachiyomi.domain.episode.repository.EpisodeRepository

/**
 * The single place an entry's episode order is decided, for merged and
 * ordinary entries alike. A "playlist" is nothing more than this order; the
 * player and the episode list both consume it as-is rather than re-deriving
 * anything of their own.
 *
 * Order resolves in two layers:
 *
 * 1. The host's DEFAULT order - the union in season/merge order for a merged
 *    entry (see [GetMergedEpisodeList]), or the entry's own episodes for an
 *    ordinary one.
 * 2. The user's sparse overrides from `episode_order`, applied on top.
 *
 * With no overrides the default list is returned untouched and never sorted,
 * so an entry nobody has reordered behaves exactly as it always did.
 *
 * Every episode also resolves into a SEASON: its override's season if it has
 * one, else its owning child's merge season, else the default season. That is
 * what the episode list's season switcher groups by; it is a grouping over one
 * host's order, not separate entries, so the playlist still runs straight
 * across season boundaries.
 *
 * Override keys sit in the same space as the default keys rather than being
 * list indices, which is what lets them stay sparse: [defaultSortKey] is built
 * from values that survive new episodes arriving (an episode's number, and for
 * a merged host the owning child's position in merge order), so an override
 * written today still means the same thing after the next library update.
 *
 * Display concerns stay out of here. The stored order is the ascending watch
 * order; the descending toggle and shuffle are layers callers apply on top.
 */
@Inject
class GetEpisodeOrder(
    private val episodeRepository: EpisodeRepository,
    private val mergeChildRepository: MergeChildRepository,
    private val getMergedEpisodeList: GetMergedEpisodeList,
    private val episodeOrderRepository: EpisodeOrderRepository,
    // AM (NAMED_SEASONS) -->
    private val entrySeasonRepository: EntrySeasonRepository,
    // <-- AM (NAMED_SEASONS)
    // AM (MERGE_SETTINGS) -->
    private val mergeSettingsRepository: MergeSettingsRepository,
    // <-- AM (MERGE_SETTINGS)
    // AM (EPISODE_NAMES) -->
    private val episodeNameRepository: EpisodeNameRepository,
    // <-- AM (EPISODE_NAMES)
    // AM (MERGE_EPISODE_EXCLUSION) -->
    private val mergeEpisodeExclusionRepository: MergeEpisodeExclusionRepository,
    // <-- AM (MERGE_EPISODE_EXCLUSION)
    // AM (PLAYBACK_QUEUE)
    private val getAnime: GetAnime,
) {

    /**
     * Whether [host]'s order is already decided here and must not be
     * re-sorted by a caller.
     *
     * True only while the entry is sorted by source, and then for a merged
     * entry - whose union order IS that by-source order - or for an entry the
     * user has given a custom order. False otherwise, which is the normal
     * case: an entry under any other sort keeps that sort, and nothing about
     * ordering changes for it.
     *
     * AM (CUSTOM_EPISODE_ORDER): the by-source condition is what keeps a custom
     * order, or a merge's union order, from outranking the sort the user picked
     * - see the resolve() note on applyOrderOverrides. A stored order under
     * another sort is dormant, not gone.
     */
    suspend fun isPreordered(host: Anime): Boolean {
        if (host.sorting != Anime.EPISODE_SORTING_SOURCE) return false
        if (host.isMerged()) return true
        return episodeOrderRepository.getByHostAnimeId(host.id).isNotEmpty()
    }

    suspend fun await(host: Anime, applyScanlatorFilter: Boolean = false): List<Episode> {
        return awaitResolved(host, applyScanlatorFilter).episodes
    }

    /**
     * [extraOwnerIds] are entries that contribute episodes to this order
     * without being part of the host: what the playback queue holds when it
     * carries episodes of other entries.
     *
     * They are deliberately NOT added to the order itself - the caller decides
     * where they go, and folding them into [default] would let the host's own
     * sort interleave them. What they do get is every per-episode fact the
     * host's own contributors get: the single-episode naming rule against
     * their own title, their cover, their custom names. That rule is about
     * what a SOURCE offers, so each extra owner contributes its full episode
     * list here even when only one of its episodes is queued.
     */
    suspend fun awaitResolved(
        host: Anime,
        applyScanlatorFilter: Boolean = false,
        // AM (PLAYBACK_QUEUE)
        extraOwnerIds: List<Long> = emptyList(),
    ): ResolvedEpisodeOrder {
        // AM (PLAYBACK_QUEUE)
        val extra = extraContributors(host, extraOwnerIds, applyScanlatorFilter)
        if (!host.isMerged()) {
            val episodes = episodeRepository.getEpisodeByAnimeId(host.id, applyScanlatorFilter)
            return resolve(
                host = host,
                default = episodes,
                overrides = episodeOrderRepository.getByHostAnimeId(host.id),
                childOrdering = emptyList(),
                seasonRows = entrySeasonRepository.getByHostAnimeId(host.id),
                // AM (EPISODE_NAMES) -->
                episodesByChild = mapOf(host.id to episodes) + extra.episodesByOwner,
                // AM (EPISODE_NAMES): its own title, for the single-episode rule
                // below - an ordinary entry is its own only source.
                childTitles = mapOf(host.id to host.title) + extra.titles,
                customNames = episodeNameRepository.getByAnimeIds(listOf(host.id) + extraOwnerIds),
                // <-- AM (EPISODE_NAMES)
                // AM (PLAYBACK_QUEUE) -->
                childThumbnails = extra.thumbnails,
                contributors = mapOf(host.id to host) + extra.anime,
                // <-- AM (PLAYBACK_QUEUE)
            )
        }

        val childOrdering = mergeChildRepository.getChildOrderingByMergeParentId(host.id)
        // AM (SINGLE_EPISODE_THUMBNAIL) -->
        // One read, two maps: titles and covers both come off the children and
        // were two separate calls to the same query otherwise.
        val children = mergeChildRepository.getChildrenByMergeParentId(host.id)
        // <-- AM (SINGLE_EPISODE_THUMBNAIL)
        // AM (EPISODE_NAMES) -->
        // Grouped BEFORE dedupe: the single-episode rule is about what a source
        // actually offers, not what survived dedupe.
        val episodesByChild = episodeRepository
            .getEpisodesByMergeParentId(host.id, applyScanlatorFilter)
            .groupBy { it.animeId }
        // <-- AM (EPISODE_NAMES)
        // AM (MERGE_EPISODE_EXCLUSION) -->
        // Applied to the union, not to episodesByChild: removal is about this
        // merge's order, and the per-source grouping still feeds the
        // single-episode naming rule, which is about what a source offers.
        val removed = mergeEpisodeExclusionRepository.getByHostAnimeId(host.id)
        // <-- AM (MERGE_EPISODE_EXCLUSION)
        return resolve(
            host = host,
            default = getMergedEpisodeList.build(
                childOrdering = childOrdering,
                episodesByChild = episodesByChild,
                dedupeMode = mergeSettingsRepository.get(host.id).dedupeMode,
            ).filterNot { it.id in removed },
            overrides = episodeOrderRepository.getByHostAnimeId(host.id),
            childOrdering = childOrdering,
            seasonRows = entrySeasonRepository.getByHostAnimeId(host.id),
            // AM (EPISODE_NAMES) -->
            episodesByChild = episodesByChild + extra.episodesByOwner,
            childTitles = children.associate { it.id to it.title } + extra.titles,
            customNames = episodeNameRepository.getByAnimeIds(
                childOrdering.map { it.animeId } + extraOwnerIds,
            ),
            // <-- AM (EPISODE_NAMES)
            // AM (SINGLE_EPISODE_THUMBNAIL) -->
            childThumbnails = children.mapNotNull { child ->
                child.thumbnailUrl?.let { child.id to it }
            }.toMap() + extra.thumbnails,
            // <-- AM (SINGLE_EPISODE_THUMBNAIL)
            // AM (PLAYBACK_QUEUE)
            contributors = children.associateBy { it.id } + extra.anime,
        )
    }

    /**
     * Reactive [awaitResolved]. Re-resolves whenever anything that feeds the
     * order changes: the host's own episodes, or for a merged host any
     * child's episodes; the merge's membership or season assignments; and the
     * user's overrides. Membership is followed with flatMapLatest so a child
     * joining or leaving the merge starts watching that child's episodes
     * without the screen having to be reopened.
     *
     * Suspending because EpisodeRepository.getEpisodeByAnimeIdAsFlow is.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun subscribe(host: Anime, applyScanlatorFilter: Boolean = false): Flow<ResolvedEpisodeOrder> {
        val overridesFlow = episodeOrderRepository.getByHostAnimeIdAsFlow(host.id)
        // AM (NAMED_SEASONS) -->
        val seasonRowsFlow = entrySeasonRepository.getByHostAnimeIdAsFlow(host.id)
        // <-- AM (NAMED_SEASONS)

        if (!host.isMerged()) {
            return combine(
                episodeRepository.getEpisodeByAnimeIdAsFlow(host.id, applyScanlatorFilter),
                overridesFlow,
                seasonRowsFlow,
                // AM (EPISODE_NAMES) -->
                episodeNameRepository.getByAnimeIdsAsFlow(listOf(host.id)),
            ) { episodes, overrides, seasonRows, customNames ->
                resolve(
                    host = host,
                    default = episodes,
                    overrides = overrides,
                    childOrdering = emptyList(),
                    seasonRows = seasonRows,
                    episodesByChild = mapOf(host.id to episodes),
                    // AM (EPISODE_NAMES): as above - its own title.
                    childTitles = mapOf(host.id to host.title),
                    customNames = customNames,
                    // AM (PLAYBACK_QUEUE)
                    contributors = mapOf(host.id to host),
                )
                // <-- AM (EPISODE_NAMES)
            }
        }

        // AM (MERGE_EPISODE_EXCLUSION) -->
        // Paired with the overrides rather than passed as a sixth flow: combine's
        // typed overloads stop at five, and the array form would give up the
        // types for every one of them.
        val overridesAndRemovedFlow = combine(
            overridesFlow,
            mergeEpisodeExclusionRepository.getByHostAnimeIdAsFlow(host.id),
        ) { overrides, removed -> overrides to removed }
        // <-- AM (MERGE_EPISODE_EXCLUSION)

        return mergeChildRepository.getChildOrderingByMergeParentIdAsFlow(host.id)
            .flatMapLatest { childOrdering ->
                if (childOrdering.isEmpty()) {
                    return@flatMapLatest flowOf(ResolvedEpisodeOrder.EMPTY.copy(isPreordered = true))
                }
                // AM (MERGED_SOURCES) -->
                // Keep what the flow delivers: the union is built from it below
                // rather than read back out of the database. One subscription
                // on the merge's own union query - this was one per child,
                // combined, so a large merge ran a query per source before its
                // first emission and again for every source on any write to
                // the episodes table.
                val childEpisodes = episodeRepository
                    .getEpisodesByMergeParentIdAsFlow(host.id, applyScanlatorFilter)
                    .map { episodes -> episodes.groupBy { episode -> episode.animeId } }
                // <-- AM (MERGED_SOURCES)
                val settingsFlow = mergeSettingsRepository.getAsFlow(host.id)
                // AM (EPISODE_NAMES) -->
                // Titles are read once per membership change rather than per
                // emission; a source renaming itself on refresh shows up when
                // the screen is next opened.
                val children = mergeChildRepository.getChildrenByMergeParentId(host.id)
                val childTitles = children.associate { it.id to it.title }
                // AM (SINGLE_EPISODE_THUMBNAIL) -->
                val childThumbnails = children.mapNotNull { child ->
                    child.thumbnailUrl?.let { child.id to it }
                }.toMap()
                // <-- AM (SINGLE_EPISODE_THUMBNAIL)
                val namesFlow = episodeNameRepository.getByAnimeIdsAsFlow(childOrdering.map { it.animeId })
                // <-- AM (EPISODE_NAMES)
                combine(
                    childEpisodes,
                    overridesAndRemovedFlow,
                    seasonRowsFlow,
                    settingsFlow,
                    namesFlow,
                ) { episodesByChild, overridesAndRemoved, seasonRows, settings, customNames ->
                    val (overrides, removed) = overridesAndRemoved
                    resolve(
                        host = host,
                        // AM (MERGED_SOURCES) -->
                        // Built from the episodes the flows just delivered -
                        // re-querying every source here made each emission
                        // fetch them twice.
                        default = getMergedEpisodeList.build(
                            childOrdering = childOrdering,
                            episodesByChild = episodesByChild,
                            dedupeMode = settings.dedupeMode,
                        )
                            // AM (MERGE_EPISODE_EXCLUSION) -->
                            .filterNot { it.id in removed },
                        // <-- AM (MERGE_EPISODE_EXCLUSION)
                        // <-- AM (MERGED_SOURCES)
                        overrides = overrides,
                        childOrdering = childOrdering,
                        seasonRows = seasonRows,
                        // AM (EPISODE_NAMES) -->
                        episodesByChild = episodesByChild,
                        childTitles = childTitles,
                        customNames = customNames,
                        // <-- AM (EPISODE_NAMES)
                        // AM (SINGLE_EPISODE_THUMBNAIL) -->
                        childThumbnails = childThumbnails,
                        // <-- AM (SINGLE_EPISODE_THUMBNAIL)
                        // AM (PLAYBACK_QUEUE)
                        contributors = children.associateBy { it.id },
                    )
                }
            }
    }

    // AM (PLAYBACK_QUEUE) -->
    /** What an extra contributing entry adds to a resolve - see [awaitResolved]. */
    private data class ExtraContributors(
        val anime: Map<Long, Anime> = emptyMap(),
        val episodesByOwner: Map<Long, List<Episode>> = emptyMap(),
        val titles: Map<Long, String> = emptyMap(),
        val thumbnails: Map<Long, String> = emptyMap(),
    )

    private suspend fun extraContributors(
        host: Anime,
        ownerIds: List<Long>,
        applyScanlatorFilter: Boolean,
    ): ExtraContributors {
        if (ownerIds.isEmpty()) return ExtraContributors()
        // A queued MERGED entry is recorded by its parent, which owns no
        // episodes of its own - every episode the queue holds for it belongs to
        // a child. Resolving only the parent left those episodes with no
        // contributor at all, so everything per-episode (the source's title,
        // its cover, the single-episode naming rule) fell back to the session's
        // host. The children are what actually contribute, so they are resolved
        // alongside the parent; the parent stays because it is the entry the
        // item was queued AS, which is a different question from which source
        // an episode came from.
        val owners = ownerIds.distinct()
            .filterNot { it == host.id }
            .mapNotNull { getAnime.await(it) }
            .flatMap { owner ->
                if (owner.isMerged()) {
                    listOf(owner) + mergeChildRepository.getChildrenByMergeParentId(owner.id)
                } else {
                    listOf(owner)
                }
            }
            .distinctBy { it.id }
            .filterNot { it.id == host.id }
        if (owners.isEmpty()) return ExtraContributors()
        return ExtraContributors(
            anime = owners.associateBy { it.id },
            episodesByOwner = owners.associate {
                it.id to episodeRepository.getEpisodeByAnimeId(it.id, applyScanlatorFilter)
            },
            titles = owners.associate { it.id to it.title },
            thumbnails = owners.mapNotNull { owner ->
                owner.thumbnailUrl?.let { owner.id to it }
            }.toMap(),
        )
    }
    // <-- AM (PLAYBACK_QUEUE)

    private suspend fun defaultOrder(host: Anime, applyScanlatorFilter: Boolean): List<Episode> {
        return if (host.isMerged()) {
            getMergedEpisodeList.await(host.id, applyScanlatorFilter)
        } else {
            episodeRepository.getEpisodeByAnimeId(host.id, applyScanlatorFilter)
        }
    }

    private fun resolve(
        host: Anime,
        default: List<Episode>,
        overrides: List<EpisodeOrderOverride>,
        childOrdering: List<MergeChildOrdering>,
        // AM (NAMED_SEASONS) -->
        seasonRows: List<EntrySeason>,
        // <-- AM (NAMED_SEASONS)
        // AM (EPISODE_NAMES) -->
        episodesByChild: Map<Long, List<Episode>>,
        childTitles: Map<Long, String>,
        customNames: Map<Long, String>,
        // <-- AM (EPISODE_NAMES)
        // AM (SINGLE_EPISODE_THUMBNAIL) -->
        childThumbnails: Map<Long, String> = emptyMap(),
        // <-- AM (SINGLE_EPISODE_THUMBNAIL)
        // AM (PLAYBACK_QUEUE)
        contributors: Map<Long, Anime> = emptyMap(),
    ): ResolvedEpisodeOrder {
        val overrideById = overrides.associateBy { it.episodeId }
        val orderingByChildId = childOrdering.associateBy { it.animeId }

        val defaultSeasonById = default.associate {
            it.id to (orderingByChildId[it.animeId]?.seasonNumber ?: MERGE_DEFAULT_SEASON_NUMBER)
        }
        val seasonById = default.associate {
            it.id to (overrideById[it.id]?.seasonNumber ?: defaultSeasonById.getValue(it.id))
        }
        // AM (MERGE_SETTINGS): a merged entry's default keys are banded by the
        // source's position in merge order, so its episodes list in per-source
        // blocks. Empty for an ordinary entry, whose keys are bare numbers.
        val blockByChild = childOrdering
            .sortedBy { it.priority }
            .withIndex()
            .associate { (block, child) -> child.animeId to block }
        val defaultSortKeyById = default.associate { it.id to defaultSortKey(it, blockByChild) }
        val priorityById = default.associate { it.id to (orderingByChildId[it.animeId]?.priority ?: 0L) }
        // AM (CUSTOM_EPISODE_ORDER): a custom order IS the by-source order, not
        // a layer that sits on top of whichever sort is selected. Under any
        // other sort the user asked for that sort, so the stored keys are left
        // out of the read rather than beating it. They are never deleted here -
        // switching to by-source brings the order straight back, and only
        // "delete custom ordering" clears it for good. Season overrides are a
        // separate question and still apply, since the season switcher groups
        // by them whatever the sort is.
        //
        // This covers merged entries too. Their union order is the by-source
        // order - season, then merge order, then number - so a merged entry
        // under another sort hands back the union unsorted and lets the
        // caller's sort run, exactly as an ordinary one does. The cost is the
        // one GetMergedEpisodeList warns about: sorting by number interleaves
        // the children. That is what picking "by number" asks for, and leaving
        // a merge permanently preordered was what kept the sort options from
        // doing anything on it at all.
        val applyOrderOverrides = host.sorting == Anime.EPISODE_SORTING_SOURCE
        val sortKeyById = default.associate { episode ->
            val override = overrideById[episode.id]?.sortKey.takeIf { applyOrderOverrides }
            episode.id to (override ?: defaultSortKeyById.getValue(episode.id))
        }

        // AM (NAMED_SEASONS) -->
        val seasons = displaySeasons(seasonRows, seasonById.values)
        val rankByNumber = seasons.withIndex().associate { (i, season) -> season.number to i }

        // An ordinary entry with no overrides keeps its untouched list, which
        // its display sort then orders. A merged entry is always sorted here:
        // its seasons follow their display order, which only this knows. With
        // no season reordering that is the order GetMergedEpisodeList already
        // produced, so the sort changes nothing until the user reorders.
        val ordered = if (!applyOrderOverrides || (overrides.isEmpty() && !host.isMerged())) {
            default
        } else {
            // Ties are only reachable through duplicate episode numbers; the
            // id breaks them the same way GetMergedEpisodeList does, so the
            // order is stable between reads.
            default.sortedWith(
                compareBy<Episode>(
                    { seasonById[it.id]?.let(rankByNumber::get) },
                    { sortKeyById[it.id] },
                    { priorityById[it.id] },
                    { it.id },
                ),
            )
        }
        // <-- AM (NAMED_SEASONS)

        // AM (EPISODE_NAMES) -->
        // A source offering exactly one episode names it after itself: its
        // episode name ("Movie", "1", the show's name again) says nothing the
        // source's title doesn't say better. A custom name always wins.
        //
        // This used to be scoped to merged entries, on the grounds that a
        // standalone one-episode entry would only repeat its own title. That
        // holds on the entry screen, where the title is right above the row, but
        // not in the player's playlist, which shows rows and nothing else - a
        // movie played straight from its source read "Movie" there with no
        // indication of which one. An ordinary entry is its own only source, so
        // the same rule applies to it with its own title.
        val singleEpisodeChildTitles = episodesByChild.filterValues { it.size == 1 }
            .mapNotNull { (childId, episodes) -> childTitles[childId]?.let { episodes.single().id to it } }
            .toMap()
        // AM (PLAYBACK_QUEUE): keyed over every episode this resolve KNOWS
        // about, not just the ones in the order. An extra contributor's
        // episodes are deliberately absent from `ordered` (see awaitResolved's
        // extraOwnerIds - folding them in would let the host's sort interleave
        // them), so keying on `ordered` alone left them with no resolved name
        // at all and callers fell through to the raw episode name. For a
        // merged host episodesByChild already covers `ordered`, so nothing
        // changes there; distinctBy keeps the ordered copy of a shared id.
        val displayNames = (ordered + episodesByChild.values.flatten())
            .distinctBy { it.id }
            .associate {
                it.id to (customNames[it.id] ?: singleEpisodeChildTitles[it.id] ?: it.name)
            }
        // <-- AM (EPISODE_NAMES)

        // AM (SINGLE_EPISODE_THUMBNAIL) -->
        // The image half of the rule above, off the same grouping so the two
        // cannot disagree about which episodes count as single-episode: the
        // source's cover stands in for the source's title.
        //
        // Still merged-only, unlike the title half: a cover says which source an
        // episode came from, which is a question only a merge raises. On an
        // ordinary entry it would repeat the cover at the top of the screen.
        // AM (SINGLE_EPISODE_THUMBNAIL) -->
        // Membership, off the same grouping as the name and cover below, so a
        // source's episode-count rule is computed in exactly one place. Local
        // and torrent sources land here too - a one-file local entry is a
        // single-episode source like any other.
        val singleEpisodeIds = episodesByChild.filterValues { it.size == 1 }
            .flatMap { (_, episodes) -> episodes }
            .mapTo(HashSet()) { it.id }
        // <-- AM (SINGLE_EPISODE_THUMBNAIL)

        val singleEpisodeThumbnails = if (host.isMerged()) {
            episodesByChild.filterValues { it.size == 1 }
                .mapNotNull { (childId, episodes) ->
                    childThumbnails[childId]?.takeIf { it.isNotBlank() }?.let { episodes.single().id to it }
                }
                .toMap()
        } else {
            emptyMap()
        }
        // <-- AM (SINGLE_EPISODE_THUMBNAIL)

        return ResolvedEpisodeOrder(
            episodes = ordered,
            seasonByEpisodeId = seasonById,
            sortKeyByEpisodeId = sortKeyById,
            defaultSortKeyByEpisodeId = defaultSortKeyById,
            defaultSeasonByEpisodeId = defaultSeasonById,
            seasons = seasons,
            priorityByEpisodeId = priorityById,
            displayNameByEpisodeId = displayNames,
            // AM (SINGLE_EPISODE_THUMBNAIL) -->
            thumbnailUrlByEpisodeId = singleEpisodeThumbnails,
            singleEpisodeIds = singleEpisodeIds,
            // <-- AM (SINGLE_EPISODE_THUMBNAIL)
            // AM (PLAYBACK_QUEUE)
            contributors = contributors,
            isPreordered = applyOrderOverrides && (host.isMerged() || overrides.isNotEmpty()),
            hasOverrides = overrides.isNotEmpty(),
        )
    }

    // AM (NAMED_SEASONS) -->
    /**
     * Every season of the entry in display order: stored rows by their sort
     * order, then any season that's referenced but has no row yet, by number.
     * The default season is always included, so there is always somewhere for
     * episodes to fall back to - an entry with no seasons at all shows exactly
     * one.
     */
    private fun displaySeasons(rows: List<EntrySeason>, referenced: Collection<Long>): List<EntrySeason> {
        val stored = rows.sortedWith(compareBy({ it.sortOrder }, { it.number }))
        val storedNumbers = stored.mapTo(HashSet()) { it.number }
        val implicit = (referenced + MERGE_DEFAULT_SEASON_NUMBER)
            .filter { it !in storedNumbers }
            .distinct()
            .sorted()
            .map { EntrySeason(number = it, name = null, sortOrder = null) }
        return stored + implicit
    }
    // <-- AM (NAMED_SEASONS)

    /**
     * Default position of [episode] within its season, in the key space
     * overrides are written against.
     *
     * For an ordinary entry that is simply its episode number. For a merged
     * entry the number sits inside its source's BAND: the source's position in
     * merge order times [BLOCK_SPAN]. So a merge lists its sources in blocks -
     * all of source 1's episodes, then source 2's - and reordering the sources
     * in merge settings relays the episodes with them, with no rows written
     * anywhere. Within a block the key is still the plain episode number, so a
     * newly released episode lands after its source's existing ones rather
     * than shifting anything, and a reset override falls back into its own
     * block.
     *
     * The default order and these keys must agree exactly - the first override
     * flips an entry from its untouched default list to being sorted by these
     * keys, and any disagreement would reshuffle every episode the user never
     * touched. [GetMergedEpisodeList] therefore blocks its output the same
     * way. sourceOrder would not do as the within-block key: sources
     * conventionally give 0 to the NEWEST episode.
     *
     * An unrecognised number is -1, which would otherwise sit just below its
     * own band and trail the block above it, so it is clamped.
     */
    private fun defaultSortKey(episode: Episode, blockByChild: Map<Long, Int>): Double {
        val block = blockByChild[episode.animeId] ?: return episode.episodeNumber
        return block * BLOCK_SPAN + episode.episodeNumber.coerceAtLeast(0.0)
    }

    private fun Anime.isMerged(): Boolean = source == MERGED_SOURCE_ID

    companion object {
        /**
         * Width of one source's band of default keys. Wide enough that no real
         * episode number reaches into the next block, small enough that a whole
         * merge's keys stay far inside a Double's exact-integer range.
         *
         * Shared with GetMergedEpisodeList, which must lay its default list out
         * in the same blocks these keys describe.
         */
        const val BLOCK_SPAN = 1_000_000.0
    }
}
// <-- AM (CUSTOM_EPISODE_ORDER)
