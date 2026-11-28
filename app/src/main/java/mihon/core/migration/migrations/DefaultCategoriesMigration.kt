// AM (DEFAULT_CATEGORIES) -->
package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.library.service.LibraryPreferences

/**
 * Folds the old single default category id into the new set.
 *
 * [Migration.ALWAYS] rather than a version, because the work is a one-way
 * conversion that erases its own trigger: the legacy key is read, written
 * across and deleted, so every launch after the first finds nothing to do and
 * costs one preference lookup. A versioned migration would have been skipped
 * entirely on any build whose versionCode had not moved, which is most of them
 * during development, leaving the setting silently empty instead.
 *
 * Only a real category carries over. The legacy -1 meant "ask", which is what
 * the empty set means, and 0 meant "file it under nothing without asking",
 * which the set cannot express - both land on asking, and 0 is the one
 * behaviour change here.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class DefaultCategoriesMigration(
    private val preferenceStore: PreferenceStore,
    private val libraryPreferences: LibraryPreferences,
) : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        val legacy = preferenceStore.getInt(LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY, -1)
        if (!legacy.isSet()) return@withIOContext false

        val id = legacy.get()
        legacy.delete()
        if (id <= 0) return@withIOContext true

        // Not an overwrite: a restored backup may already have written the new
        // set, and the two should union rather than race.
        val current = libraryPreferences.defaultCategories.get()
        libraryPreferences.defaultCategories.set(current + id.toString())
        return@withIOContext true
    }
}
// <-- AM (DEFAULT_CATEGORIES)
