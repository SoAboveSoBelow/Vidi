package eu.kanade.domain.source.service

import aniyomi.domain.source.model.BrowseDisplayMode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.domain.migration.models.MigrationFlag
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.core.common.preference.getLongArray
// AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)
import tachiyomi.domain.source.model.SourceCoverageSequence

@Inject
@SingleIn(AppScope::class)
class SourcePreferences(
    // AM (BROWSE_SCROLLER): held so the per-source display mode override can
    // be looked up by source id at call time.
    private val preferenceStore: PreferenceStore,
) {

    // AM (BROWSE_SCROLLER): type widened from LibraryDisplayMode to
    // BrowseDisplayMode. The key and the stored strings are unchanged, so an
    // existing value still deserializes to the same layout.
    val sourceDisplayMode: Preference<BrowseDisplayMode> = preferenceStore.getObjectFromString(
        "pref_display_mode_catalogue",
        BrowseDisplayMode.default,
        BrowseDisplayMode.Serializer::serialize,
        BrowseDisplayMode.Serializer::deserialize,
    )

    // AM (BROWSE_SCROLLER) -->
    /**
     * Per-source override of [sourceDisplayMode]. Empty means "inherit", which
     * is what every source starts out as, so changing the layout for one
     * source leaves the rest alone.
     */
    fun sourceDisplayModeOverride(sourceId: Long): Preference<String> =
        preferenceStore.getString("pref_display_mode_catalogue_$sourceId", "")
    // <-- AM (BROWSE_SCROLLER)

    // AM (BROWSE_HIDE_VIEWED) -->
    /**
     * Whether a source's browse listing drops entries that have already been
     * viewed - opened in the player or played as a card in the scroller feed,
     * which is not the same as marked seen.
     *
     * Per source, and persisted, so a source that was left with it on opens
     * with its first page already trimmed instead of needing the toggle and a
     * reload. Keyed like [sourceDisplayModeOverride] above.
     */
    fun hideViewedItems(sourceId: Long): Preference<Boolean> =
        preferenceStore.getBoolean("browse_hide_viewed_items_$sourceId", false)
    // <-- AM (BROWSE_HIDE_VIEWED)

    // AM (BROWSE_PAGE_COUNTER) -->
    /**
     * Whether a source's browse listing shows which page the user is on, at
     * the end of its listing row, with a tap on it going to a typed page.
     *
     * Browse-wide rather than per source like [hideViewedItems]: that toggle
     * changes what a listing holds, which is a decision about the source,
     * while this only changes what is drawn over it.
     */
    val browsePageCounter: Preference<Boolean> = preferenceStore.getBoolean("browse_page_counter", false)
    // <-- AM (BROWSE_PAGE_COUNTER)

    // AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS) -->
    /**
     * How much of a covered RUN of a listing must already have been viewed
     * before hide-viewed passes its interior over instead of requesting it.
     *
     * Not per source, unlike the toggle above: it is a statement about how much
     * unviewed content the user is willing to miss in exchange for fewer
     * requests, which is the same willingness on every source. See
     * SourceCoverageSequence.COVERED_FRACTION for the default and for what
     * moving it costs in each direction, and
     * PlayerPreferences.historyThresholdSeconds for the setting it has to be
     * read alongside - a run's viewed fraction is only as high as that
     * threshold lets it get.
     *
     * AM (A_COVERAGE_IS_A_SEQUENCE_NOT_A_PAGE): asked of the run rather than of
     * each page since coverage became a run, which is deliberate. Per page, one
     * weak page inside an otherwise covered region blocked its own skip and
     * came back with its unrecorded cards on it; the region is what the user
     * walked past, so the region is what the threshold is about.
     *
     * At 1.0 a run is skipped only when every entry in it was viewed, which is
     * the conservative end rather than off; the toggle is what turns skipping
     * off, because with the trim off nothing may be skipped at all.
     */
    val browsePageSkipThreshold: Preference<Float> = preferenceStore.getFloat(
        "browse_page_skip_threshold",
        SourceCoverageSequence.COVERED_FRACTION,
    )
    // <-- AM (A_THE_SKIP_THRESHOLD_IS_THE_USERS)

    val enabledLanguages: Preference<Set<String>> = preferenceStore.getStringSet(
        "source_languages",
        LocaleHelper.getDefaultEnabledLanguages(),
    )

    val disabledSources: Preference<Set<String>> = preferenceStore.getStringSet("hidden_catalogues", emptySet())

    val incognitoExtensions: Preference<Set<String>> = preferenceStore.getStringSet("incognito_extensions", emptySet())

    val pinnedSources: Preference<Set<String>> = preferenceStore.getStringSet("pinned_catalogues", emptySet())

    // AM (KOMIKKU_BROWSE) -->
    /** The user's source category names. Keys match Komikku's, so its settings carry over. */
    val sourcesTabCategories: Preference<Set<String>> =
        preferenceStore.getStringSet("sources_tab_categories", emptySet())

    /**
     * Source membership in [sourcesTabCategories], one `"<sourceId>|<category>"` entry per
     * membership. A category name can therefore never contain `|`, which CreateSourceCategory
     * enforces.
     */
    val sourcesTabSourcesInCategories: Preference<Set<String>> =
        preferenceStore.getStringSet("sources_tab_source_categories", emptySet())

    /** Whether a source in a category is listed only there and not also under its language. */
    val sourcesTabCategoriesFilter: Preference<Boolean> =
        preferenceStore.getBoolean("sources_tab_categories_filter", false)

    /**
     * Whether tapping a source opens its feed (Latest, Popular and its feed's saved searches)
     * instead of its Popular listing, which also hides the row's Latest button. On by default,
     * as in Komikku, and under its key.
     */
    val useNewSourceNavigation: Preference<Boolean> =
        preferenceStore.getBoolean("use_new_source_navigation", true)

    /** Komikku's "Hide entries already in library" for feed rows, separate from browse's. */
    val hideInLibraryFeedItems: Preference<Boolean> =
        preferenceStore.getBoolean("feed_hide_in_library_items", false)
    // <-- AM (KOMIKKU_BROWSE)

    val lastUsedSource: Preference<Long> = preferenceStore.getLong(
        Preference.appStateKey("last_catalogue_source"),
        -1,
    )

    val showNsfwSource: Preference<Boolean> = preferenceStore.getBoolean("show_nsfw_source", true)

    val migrationSortingMode: Preference<SetMigrateSorting.Mode> = preferenceStore.getEnum(
        "pref_migration_sorting",
        SetMigrateSorting.Mode.ALPHABETICAL,
    )

    val migrationSortingDirection: Preference<SetMigrateSorting.Direction> = preferenceStore.getEnum(
        "pref_migration_direction",
        SetMigrateSorting.Direction.ASCENDING,
    )

    val hideInLibraryItems: Preference<Boolean> = preferenceStore.getBoolean("browse_hide_in_library_items", false)

    val extensionRepos: Preference<Set<String>> = preferenceStore.getStringSet("extension_repos", emptySet())

    val extensionUpdatesCount: Preference<Int> = preferenceStore.getInt("ext_updates_count", 0)

    val trustedExtensions: Preference<Set<String>> = preferenceStore.getStringSet(
        Preference.appStateKey("trusted_extensions"),
        emptySet(),
    )

    val globalSearchFilterState: Preference<Boolean> = preferenceStore.getBoolean(
        Preference.appStateKey("has_filters_toggle_state"),
        false,
    )

    val migrationSources: Preference<List<Long>> = preferenceStore.getLongArray("migration_sources", emptyList())

    val migrationFlags: Preference<Set<MigrationFlag>> = preferenceStore.getObjectFromInt(
        key = "migration_flags",
        defaultValue = MigrationFlag.entries.toSet(),
        serializer = { MigrationFlag.toBit(it) },
        deserializer = { value: Int -> MigrationFlag.fromBit(value) },
    )

    val migrationDeepSearchMode: Preference<Boolean> = preferenceStore.getBoolean("migration_deep_search", false)

    val migrationPrioritizeByEpisodes: Preference<Boolean> = preferenceStore.getBoolean(
        "migration_prioritize_by_episodes",
        false,
    )

    val migrationHideUnmatched: Preference<Boolean> = preferenceStore.getBoolean("migration_hide_unmatched", false)

    val migrationHideWithoutUpdates: Preference<Boolean> = preferenceStore.getBoolean(
        "migration_hide_without_updates",
        false,
    )
}
