// AM (DEFAULT_CATEGORIES) -->
package tachiyomi.domain.category.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.service.LibraryPreferences

/**
 * The categories an entry is filed under when it is added without being asked.
 *
 * One place answers this for every surface that adds to the library - the entry
 * screen, browse, history, the player and the scroller's heart all used to read
 * the preference and reconstruct the same three-way decision themselves, which
 * is why the scroller's single tap could disagree with the entry screen's.
 *
 * Stored ids are resolved against the categories that actually exist, so one
 * deleted behind the app's back drops out instead of filing nothing. An empty
 * result means there is no default, and the caller asks.
 */
@Inject
class GetDefaultCategories(
    private val getCategories: GetCategories,
    private val libraryPreferences: LibraryPreferences,
) {

    suspend fun await(): List<Category> = resolve(getCategories.await())

    /** [await] against a list the caller has already loaded. */
    fun resolve(categories: List<Category>): List<Category> {
        val ids = storedIds()
        if (ids.isEmpty()) return emptyList()
        return categories.filter { it.id in ids }
    }

    /** The stored ids themselves, for preselecting a category dialog. */
    fun storedIds(): Set<Long> =
        libraryPreferences.defaultCategories.get().mapNotNullTo(mutableSetOf(), String::toLongOrNull)
}
// <-- AM (DEFAULT_CATEGORIES)
